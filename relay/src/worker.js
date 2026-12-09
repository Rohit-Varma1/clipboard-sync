import { DurableObject } from 'cloudflare:workers';

const MAX_BODY = 65536, MAX_DEVICES = 25, MAX_EVENTS = 2000, MAX_PINS = 500;
const MAX_IMAGE = 8 * 1024 * 1024 + 28, IMAGE_BUDGET = 512 * 1024 * 1024;
const IMAGE_TTL = 7 * 86400_000, ORPHAN_TTL = 3600_000;
// Screen recordings travel in encrypted parts of at most 8 MiB. Each one is kept until every device that
// was paired when it was sent says it saved and checked it, or for three days at most.
const MAX_PART = 8 * 1024 * 1024 + 28, MAX_PARTS = 256, VIDEO_BUDGET = 4 * 1024 * 1024 * 1024;
const VIDEO_TTL = 3 * 86400_000, VIDEO_ORPHAN_TTL = 86400_000;
const UUID = /^[a-f0-9-]{36}$/;
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const json = (value, status = 200) => Response.json(value, {status, headers: {'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
const hash = async value => [...new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(value)))].map(b=>b.toString(16).padStart(2,'0')).join('');
const TICKET_TTL = 60_000;
const validDevice = b => b && UUID.test(b.id) && TOKEN.test(b.token) && typeof b.name === 'string' && b.name.length > 0 && b.name.length <= 60;
function close(ws,code=1000,reason='') {
  if(![1000,1001,1002,1003,1007,1008,1009,1010,1011,1012,1013,1014].includes(code) && !(code>=3000&&code<=4999))code=1000;
  try{ws.close(code,reason);}catch{/* Already closed or transport lost. */}
}
async function readBody(request,limit=MAX_BODY) {
  if (Number(request.headers.get('Content-Length')) > limit) throw new Error('body');
  const reader=request.body?.getReader(); if (!reader) return new Uint8Array();
  let size=0; const chunks=[];
  for (;;) { const {done,value}=await reader.read(); if(done) break; size+=value.length; if(size>limit){await reader.cancel();throw new Error('body');} chunks.push(value); }
  const bytes=new Uint8Array(size);let offset=0;for(const chunk of chunks){bytes.set(chunk,offset);offset+=chunk.length;}
  return bytes;
}
async function body(request) {return JSON.parse(new TextDecoder().decode(await readBody(request)));}
export default {
  async fetch(request,env) {
    const path=new URL(request.url).pathname;
    if(path==='/health' && request.method==='GET') return json({service:'clipboard-relay',protocol:1,images:1,videos:1,order:1,deletes:1,web:1});
    // The website (relay/web) is served from here as static files, so the browser talks to the relay on its own origin.
    if(!path.startsWith('/v1/')) return env.ASSETS&&request.method==='GET'?env.ASSETS.fetch(request):json({error:'not_found'},404);
    // Bound and finish the incoming stream before forwarding to the object. An early auth/body
    // rejection inside the object must not leave a live cross-context request stream behind.
    if(request.body) {
      const image=path.startsWith('/v1/images/')&&request.method==='PUT',video=path.startsWith('/v1/videos/')&&request.method==='PUT';
      let bytes;try{bytes=await readBody(request,image?MAX_IMAGE:video?MAX_PART:MAX_BODY);}catch{return json({error:'invalid_body'},image||video?413:400);}
      request=new Request(request,{body:bytes});
    }
    return env.CLIPBOARD.getByName('private-clipboard').fetch(request);
  }
};

/** A private installation has one clipboard group; creation requires an operator-held secret.
 * Content and keys never enter this service in plaintext. Device names and routing metadata do. */
export class ClipboardRoom extends DurableObject {
  constructor(ctx,env) {
    super(ctx,env); this.sql=ctx.storage.sql;
    this.sql.exec('CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, token TEXT NOT NULL, cursor INTEGER NOT NULL DEFAULT 0)');
    // A browser (the website) is a device too, but it never receives screen recordings: kind 'web'.
    if(!this.row("SELECT name FROM pragma_table_info('devices') WHERE name='kind'"))this.sql.exec("ALTER TABLE devices ADD COLUMN kind TEXT NOT NULL DEFAULT 'app'");
    // Where a device's history stood the first time it asked for deletions (null until then): deletions made before
    // that, which an older version skipped while moving past them, are sent to it once.
    if(!this.row("SELECT name FROM pragma_table_info('devices') WHERE name='deletes_from'"))this.sql.exec('ALTER TABLE devices ADD COLUMN deletes_from INTEGER');
    if(!this.row("SELECT name FROM pragma_table_info('devices') WHERE name='deletes_offered'"))this.sql.exec('ALTER TABLE devices ADD COLUMN deletes_offered INTEGER');
    // Browsers can't send headers when opening a socket: they trade their credentials for a one-use ticket first.
    this.sql.exec('CREATE TABLE IF NOT EXISTS tickets (hash TEXT PRIMARY KEY, device TEXT NOT NULL, expires INTEGER NOT NULL)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS invites (id TEXT PRIMARY KEY, token TEXT NOT NULL, expires INTEGER NOT NULL, used TEXT)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS events (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL, origin TEXT NOT NULL, envelope TEXT NOT NULL, time INTEGER NOT NULL)');
    // A deleted clip's copies stay as rows (so a sender's retry is still recognised as one) but are never sent again.
    if(!this.row("SELECT name FROM pragma_table_info('events') WHERE name='gone'"))this.sql.exec('ALTER TABLE events ADD COLUMN gone INTEGER NOT NULL DEFAULT 0');
    this.sql.exec('CREATE TABLE IF NOT EXISTS pins (clip TEXT PRIMARY KEY, envelope TEXT NOT NULL, clock INTEGER NOT NULL, origin TEXT NOT NULL, active INTEGER NOT NULL, seq INTEGER NOT NULL)');
    // The group's newest pin order: one encrypted list of shared pins, kept apart from the pins themselves so a
    // rearrangement can never undo a newer pin, unpin or rename.
    this.sql.exec('CREATE TABLE IF NOT EXISTS pin_order (id INTEGER PRIMARY KEY CHECK (id=1), envelope TEXT NOT NULL, clock INTEGER NOT NULL, origin TEXT NOT NULL, seq INTEGER NOT NULL)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS images (id TEXT PRIMARY KEY, group_id TEXT NOT NULL, bytes INTEGER NOT NULL, digest TEXT NOT NULL, expires INTEGER NOT NULL, ready INTEGER NOT NULL)');
    this.sql.exec("CREATE TABLE IF NOT EXISTS videos (id TEXT PRIMARY KEY, group_id TEXT NOT NULL, origin TEXT NOT NULL, parts INTEGER NOT NULL, expires INTEGER NOT NULL, ready INTEGER NOT NULL, recipients TEXT NOT NULL DEFAULT '[]', received TEXT NOT NULL DEFAULT '[]')");
    this.sql.exec('CREATE TABLE IF NOT EXISTS video_parts (id TEXT NOT NULL, part INTEGER NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY (id, part))');
    this.imageWork=Promise.resolve();
    this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping','pong'));
  }
  row(query,...args){return this.sql.exec(query,...args).toArray()[0];}
  group(){return this.row('SELECT value FROM meta WHERE key=?','group')?.value;}
  members(){const owner=this.row('SELECT value FROM meta WHERE key=?','owner')?.value;return this.sql.exec('SELECT id,name,cursor,kind FROM devices ORDER BY name').toArray().map(d=>({...d,owner:d.id===owner}));}
  head(){return this.row('SELECT COALESCE(MAX(seq),0) AS seq FROM events').seq;}
  broadcast(message){const text=JSON.stringify(message);for(const ws of this.ctx.getWebSockets()){try{
    // Older clients never receive an envelope they cannot decrypt/interpret.
    if(!ClipboardRoom.readable(message.envelope,ws.deserializeAttachment()))continue;
    ws.send(text);
  }catch{close(ws,1011,'Reconnect');}}}
  /** Text reaches everyone; images only clients that asked for them, recordings only clients that asked for those,
   * pin orders only clients that asked for them (an older client would read an order as an unpin), and deletions only
   * clients that asked for them (an older client can't read one and would stop syncing). */
  static readable(envelope,client){
    if(!envelope)return true;
    return envelope.v===1||envelope.v===2&&!!client?.images||envelope.v===3&&!!client?.videos||envelope.v===4&&!!client?.order||envelope.v===5&&!!client?.deletes;
  }
  videoKey(group,id,part){return `${group}/videos/${id}/${part}`;}
  videoBytes(){return this.row('SELECT COALESCE(SUM(bytes),0) AS n FROM video_parts').n;}
  async deleteVideo(row){
    this.sql.exec('UPDATE videos SET ready=-1 WHERE id=?',row.id);
    for(const part of this.sql.exec('SELECT part FROM video_parts WHERE id=?',row.id).toArray())
      await this.env.IMAGES.delete(this.videoKey(row.group_id,row.id,part.part));
    this.sql.exec('DELETE FROM video_parts WHERE id=?',row.id);
    this.sql.exec('DELETE FROM videos WHERE id=?',row.id);
  }
  /** Deletes recordings that expired, were never finished, or belong to a reset group. */
  async pruneVideos(){
    const group=this.group();
    for(const row of this.sql.exec('SELECT * FROM videos WHERE ready=-1 OR expires<? OR group_id IS NOT ?',Date.now(),group??null).toArray())await this.deleteVideo(row);
  }
  imagePinned(id){return !!this.row("SELECT clip FROM pins WHERE active=1 AND json_extract(envelope,'$.blob')=?",id);}
  imageKey(row){return `${row.group_id}/${row.id}`;}
  imageSerial(action){const result=this.imageWork.then(action);this.imageWork=result.catch(()=>{});return result;}
  async scheduleImages(){if(await this.ctx.storage.getAlarm()===null)await this.ctx.storage.setAlarm(Date.now()+ORPHAN_TTL);}
  async pruneImages(required=0) {
    const rows=this.sql.exec('SELECT * FROM images ORDER BY expires').toArray();
    let total=rows.reduce((n,r)=>n+r.bytes,0),count=rows.length;
    for(const row of rows) {
      const pinned=row.group_id===this.group()&&this.imagePinned(row.id);
      if(pinned)continue;
      if(row.ready!==-1&&row.group_id===this.group()&&row.expires>Date.now()&&total+required<=IMAGE_BUDGET&&count<2000)continue;
      this.sql.exec('UPDATE images SET ready=-1 WHERE id=?',row.id);
      await this.env.IMAGES.delete(this.imageKey(row));
      this.sql.exec('DELETE FROM images WHERE id=? AND ready=-1',row.id);
      total-=row.bytes;count--;
    }
    return total+required<=IMAGE_BUDGET&&count<2000;
  }
  async alarm(){
    try {await this.imageSerial(async()=>{await this.pruneImages();await this.pruneVideos();});}
    finally {if(this.row('SELECT id FROM images')||this.row('SELECT id FROM videos'))await this.ctx.storage.setAlarm(Date.now()+ORPHAN_TTL);}
  }
  async fetch(request) {
    try {return await this.handle(request);} catch {return json({error:'invalid_request'},400);}
  }
  async handle(request) {
    const url=new URL(request.url),path=url.pathname;
    if(path==='/v1/create' && request.method==='POST') {
      if(!this.env.SETUP_SECRET || request.headers.get('Authorization')!==`Bearer ${this.env.SETUP_SECRET}`) return json({error:'setup_required'},403);
      const b=await body(request); if(!validDevice(b)||!UUID.test(b.group)) return json({error:'invalid_device'},400);
      const token=await hash(b.token);
      if(this.group()) {
        const prior=this.row('SELECT token FROM devices WHERE id=?',b.id);
        return prior?.token===token && this.group()===b.group ? json({group:b.group,devices:this.members()}) : json({error:'already_created'},409);
      }
      this.ctx.storage.transactionSync(()=>{
        this.sql.exec('INSERT INTO meta VALUES (?,?)','group',b.group);
        this.sql.exec('INSERT INTO meta VALUES (?,?)','owner',b.id);
        this.sql.exec('INSERT INTO devices(id,name,token) VALUES (?,?,?)',b.id,b.name,token);
      });
      return json({group:b.group,devices:this.members()},201);
    }
    if(path==='/v1/join' && request.method==='POST') {
      const b=await body(request),secret=request.headers.get('Authorization')?.replace(/^Invite /,'');
      if(!validDevice(b)||b.group!==this.group()||!UUID.test(b.invite)||!TOKEN.test(secret||'')) return json({error:'invalid_invite'},403);
      const inviteHash=await hash(secret),token=await hash(b.token);
      if(b.group!==this.group())return json({error:'invalid_invite'},403);
      const invitation=this.row('SELECT * FROM invites WHERE id=?',b.invite);
      if(!invitation || invitation.token!==inviteHash || invitation.expires<Date.now()) return json({error:'invite_expired'},403);
      if(invitation.used) {
        const previous=this.row('SELECT token FROM devices WHERE id=?',b.id);
        return invitation.used===b.id && previous?.token===token ? json({group:b.group,devices:this.members()}) : json({error:'invite_used'},409);
      }
      if(b.kind!==undefined&&b.kind!=='web'&&b.kind!=='app') return json({error:'invalid_device'},400);
      if(this.row('SELECT COUNT(*) AS n FROM devices').n>=MAX_DEVICES) return json({error:'device_limit'},409);
      this.ctx.storage.transactionSync(()=>{
        this.sql.exec('INSERT INTO devices(id,name,token,kind) VALUES (?,?,?,?)',b.id,b.name,token,b.kind==='web'?'web':'app');
        this.sql.exec('UPDATE invites SET used=? WHERE id=?',b.id,b.invite);
      });
      this.broadcast({type:'devices',devices:this.members()});
      return json({group:b.group,devices:this.members()},201);
    }
    if(path==='/v1/socket' && url.searchParams.has('ticket')) {
      // A browser's socket: the ticket it was given a moment ago over authenticated HTTP, used once.
      const ticket=url.searchParams.get('ticket');if(!TOKEN.test(ticket||''))return json({error:'unauthorized'},401);
      const digest=await hash(ticket),row=this.row('SELECT * FROM tickets WHERE hash=?',digest);
      this.sql.exec('DELETE FROM tickets WHERE hash=? OR expires<?',digest,Date.now());
      if(!row||row.expires<Date.now()||!this.row('SELECT id FROM devices WHERE id=?',row.device))return json({error:'unauthorized'},401);
      return this.socket(request,url,row.device);
    }
    const deviceId=request.headers.get('X-Device'),credential=request.headers.get('Authorization')?.replace(/^Bearer /,'');
    if(!UUID.test(deviceId||'')||!TOKEN.test(credential||'')) return json({error:'unauthorized'},401);
    const token=await hash(credential),device=this.row('SELECT * FROM devices WHERE id=?',deviceId);
    if(!device || token!==device.token || request.headers.get('X-Group')!==this.group()) return json({error:'unauthorized'},401);
    const authorized=()=>this.row('SELECT token FROM devices WHERE id=?',deviceId)?.token===token && request.headers.get('X-Group')===this.group();
    if(path.startsWith('/v1/images/')) {
      const id=path.slice('/v1/images/'.length),group=this.group();
      if(!UUID.test(id)||!this.env.IMAGES)return json({error:'invalid_image'},400);
      if(request.method==='GET'||request.method==='HEAD') {
        const row=this.row('SELECT * FROM images WHERE id=? AND group_id=? AND ready=1',id,group);
        if(!row||row.expires<Date.now()&&!this.imagePinned(id))return json({error:'image_expired'},404);
        const object=await this.env.IMAGES[request.method==='HEAD'?'head':'get'](this.imageKey(row));
        if(!authorized())return json({error:'unauthorized'},401);
        if(!object)return json({error:'image_expired'},404);
        return new Response(request.method==='HEAD'?null:object.body,{headers:{'Content-Type':'application/octet-stream','Content-Length':String(row.bytes),'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
      }
      if(request.method!=='PUT')return json({error:'method_not_allowed'},405);
      const bytes=await readBody(request,MAX_IMAGE);
      if(bytes.length<29)return json({error:'invalid_image'},400);
      const digest=[...new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))].map(b=>b.toString(16).padStart(2,'0')).join('');
      return this.imageSerial(async()=>{
        if(!authorized())return json({error:'unauthorized'},401);
        const old=this.row('SELECT * FROM images WHERE id=?',id);
        if(old&&old.group_id!==group)return json({error:'image_conflict'},409);
        if(old?.ready===1&&old.digest===digest)return json({ok:true});
        if(old?.ready===1&&(old.expires>Date.now()||this.imagePinned(id)))return json({error:'image_conflict'},409);
        if(old){this.sql.exec('UPDATE images SET ready=-1 WHERE id=?',id);await this.env.IMAGES.delete(this.imageKey(old));this.sql.exec('DELETE FROM images WHERE id=?',id);}
        if(!await this.pruneImages(bytes.length))return json({error:'image_storage_full'},507);
        if(!authorized())return json({error:'unauthorized'},401);
        this.sql.exec('INSERT INTO images VALUES (?,?,?,?,?,0)',id,group,bytes.length,digest,Date.now()+ORPHAN_TTL);
        await this.scheduleImages();
        await this.env.IMAGES.put(`${group}/${id}`,bytes,{httpMetadata:{contentType:'application/octet-stream',cacheControl:'no-store'}});
        if(!authorized()) {await this.env.IMAGES.delete(`${group}/${id}`);this.sql.exec('DELETE FROM images WHERE id=? AND group_id=?',id,group);return json({error:'unauthorized'},401);}
        this.sql.exec('UPDATE images SET ready=1 WHERE id=? AND group_id=?',id,group);
        return json({ok:true},201);
      });
    }
    if(path.startsWith('/v1/videos/')) return this.video(request,path.slice('/v1/videos/'.length).split('/'),deviceId,authorized);
    if(path==='/v1/reset' && request.method==='POST') {
      if(this.row('SELECT value FROM meta WHERE key=?','owner')?.value!==deviceId)return json({error:'owner_required'},403);
      const b=await body(request);if(!validDevice(b)||b.id!==deviceId||!UUID.test(b.group)||b.group===this.group())return json({error:'invalid_reset'},400);
      const nextToken=await hash(b.token);
      if(!authorized())return json({error:'unauthorized'},401);
      this.ctx.storage.transactionSync(()=>{
        this.sql.exec('DELETE FROM events');this.sql.exec('DELETE FROM pins');this.sql.exec('DELETE FROM pin_order');this.sql.exec('DELETE FROM invites');this.sql.exec('DELETE FROM devices');this.sql.exec('DELETE FROM tickets');
        this.sql.exec('UPDATE meta SET value=? WHERE key=?',b.group,'group');
        this.sql.exec('INSERT INTO devices(id,name,token) VALUES (?,?,?)',b.id,b.name,nextToken);
      });
      for(const ws of this.ctx.getWebSockets())close(ws,4001,'Pairing reset');
      await this.scheduleImages();
      return json({group:b.group,devices:this.members()});
    }
    if(path==='/v1/devices' && request.method==='GET') return json({group:this.group(),devices:this.members()});
    if(path==='/v1/devices/remove' && request.method==='POST') {
      // The phone that created the group removes any other device; any device can remove itself (a browser signing out).
      const b=await body(request),owner=this.row('SELECT value FROM meta WHERE key=?','owner')?.value;
      if(!UUID.test(b.id||''))return json({error:'invalid_device'},400);
      if(!authorized())return json({error:'unauthorized'},401);
      if(b.id===owner)return json({error:'owner_stays'},409);
      if(deviceId!==owner&&deviceId!==b.id)return json({error:'owner_required'},403);
      if(!this.row('SELECT id FROM devices WHERE id=?',b.id))return json({ok:true,devices:this.members()});
      this.ctx.storage.transactionSync(()=>{this.sql.exec('DELETE FROM devices WHERE id=?',b.id);this.sql.exec('DELETE FROM tickets WHERE device=?',b.id);});
      for(const ws of this.ctx.getWebSockets(b.id))close(ws,4003,'Device removed');
      // Recordings stop waiting for it.
      await this.imageSerial(async()=>{for(const video of this.sql.exec('SELECT * FROM videos WHERE ready=1').toArray()) {
        const recipients=JSON.parse(video.recipients).filter(r=>r!==b.id),received=new Set(JSON.parse(video.received));
        this.sql.exec('UPDATE videos SET recipients=? WHERE id=?',JSON.stringify(recipients),video.id);
        if(recipients.every(r=>received.has(r)))await this.deleteVideo(video);
      }});
      this.broadcast({type:'devices',devices:this.members()});
      return json({ok:true,devices:this.members()});
    }
    if(path==='/v1/ticket' && request.method==='POST') {
      const ticket=new Uint8Array(32);crypto.getRandomValues(ticket);
      const text=btoa(String.fromCharCode(...ticket)).replaceAll('+','-').replaceAll('/','_').replace(/=+$/,'');
      const digest=await hash(text);if(!authorized())return json({error:'unauthorized'},401);
      this.sql.exec('DELETE FROM tickets WHERE expires<?',Date.now());
      if(this.row('SELECT COUNT(*) AS n FROM tickets WHERE device=?',deviceId).n>=10)return json({error:'ticket_limit'},429);
      this.sql.exec('INSERT INTO tickets(hash,device,expires) VALUES (?,?,?)',digest,deviceId,Date.now()+TICKET_TTL);
      return json({ticket:text,expires:Date.now()+TICKET_TTL});
    }
    if(path==='/v1/invite' && request.method==='POST') {
      const b=await body(request);if(!UUID.test(b.id)||!TOKEN.test(b.token||'')) return json({error:'invalid_invite'},400);
      const inviteHash=await hash(b.token),expires=Date.now()+10*60*1000;
      if(!authorized())return json({error:'unauthorized'},401);
      this.sql.exec('DELETE FROM invites WHERE expires<?',Date.now());
      if(this.row('SELECT COUNT(*) AS count FROM invites WHERE used IS NULL').count>=6) return json({error:'invite_limit'},429);
      this.sql.exec('INSERT INTO invites(id,token,expires) VALUES (?,?,?)',b.id,inviteHash,expires);
      return json({id:b.id,expires});
    }
    if(path==='/v1/socket' && request.method==='GET') return this.socket(request,url,deviceId);
    if(path==='/v1/events' && request.method==='POST') {
      const b=await body(request),e=b.envelope;
      if(!e || ![1,2,3,4,5].includes(e.v) || (e.v===2||e.v===3)&&!UUID.test(e.blob||'') || (e.v===1||e.v===4||e.v===5)&&e.blob!==undefined || e.v===3&&e.kind!=='copy' || (e.v===4)!==(e.kind==='order') || (e.v===5)!==(e.kind==='delete') || e.group!==this.group() || e.origin!==deviceId || !UUID.test(e.id)||!UUID.test(e.clip)||
        !['copy','pin','unpin','order','delete'].includes(e.kind)||!Number.isSafeInteger(e.clock)||e.clock<1||e.clock>1e12||
        typeof e.data!=='string'||e.data.length>45000||typeof e.nonce!=='string'||!/^[A-Za-z0-9_-]{16}$/.test(e.nonce)) return json({error:'invalid_envelope'},400);
      const encoded=JSON.stringify(e),previous=this.row('SELECT seq,envelope FROM events WHERE id=?',e.id);
      if(previous) return previous.envelope===encoded ? json({seq:previous.seq,duplicate:true}) : json({error:'event_conflict'},409);
      if(!authorized())return json({error:'unauthorized'},401);
      if(e.v===2&&e.kind!=='unpin'&&!this.row('SELECT id FROM images WHERE id=? AND group_id=? AND ready=1',e.blob,e.group))return json({error:'image_missing'},409);
      if(e.v===3) {
        const video=this.row('SELECT * FROM videos WHERE id=? AND group_id=? AND origin=? AND ready>=0',e.blob,e.group,deviceId);
        if(!video||this.row('SELECT COUNT(*) AS n FROM video_parts WHERE id=?',e.blob).n!==video.parts)return json({error:'video_missing'},409);
      }
      // A clip is deleted everywhere only while no device has it pinned for the group: unpin it first.
      if(e.kind==='delete'&&this.row('SELECT clip FROM pins WHERE clip=? AND active=1',e.clip))return json({error:'pinned'},409);
      const pinChange=e.kind==='pin'||e.kind==='unpin';
      if(pinChange && !this.row('SELECT clip FROM pins WHERE clip=?',e.clip) && this.row('SELECT COUNT(*) AS count FROM pins').count>=MAX_PINS) return json({error:'pin_limit'},409);
      let seq;
      this.ctx.storage.transactionSync(()=>{
        this.sql.exec('INSERT INTO events(id,origin,envelope,time) VALUES (?,?,?,?)',e.id,deviceId,encoded,Date.now());
        seq=this.row('SELECT seq FROM events WHERE id=?',e.id).seq;
        if(e.kind==='order') {
          const old=this.row('SELECT clock,origin FROM pin_order WHERE id=1');
          if(!old || e.clock>old.clock || (e.clock===old.clock && e.origin>old.origin))
            this.sql.exec('INSERT OR REPLACE INTO pin_order(id,envelope,clock,origin,seq) VALUES (1,?,?,?,?)',encoded,e.clock,e.origin,seq);
        }
        if(pinChange) {
          const old=this.row('SELECT * FROM pins WHERE clip=?',e.clip),active=e.kind==='pin'?1:0;
          if(!old || e.clock>old.clock || (e.clock===old.clock && (active>old.active || (active===old.active && e.origin>old.origin))))
            this.sql.exec('INSERT OR REPLACE INTO pins(clip,envelope,clock,origin,active,seq) VALUES (?,?,?,?,?,?)',e.clip,encoded,e.clock,e.origin,active,seq);
        }
        // A deleted clip's copies leave the relay's history, so a device paired later never gets it; the deletion stays
        // in history for devices that were offline.
        if(e.kind==='delete')this.sql.exec("UPDATE events SET gone=1 WHERE json_extract(envelope,'$.clip')=? AND json_extract(envelope,'$.kind')='copy'",e.clip);
        this.sql.exec('DELETE FROM events WHERE seq<?',Math.max(0,seq-MAX_EVENTS+1));
        if(e.v===2)this.sql.exec('UPDATE images SET expires=MAX(expires,?) WHERE id=?',Date.now()+IMAGE_TTL,e.blob);
        if(e.v===3) {
          // Browsers never fetch recordings, so a recording never waits for one.
          const recipients=this.members().filter(m=>m.kind!=='web').map(m=>m.id).filter(id=>id!==deviceId);
          this.sql.exec('UPDATE videos SET ready=1, expires=?, recipients=? WHERE id=? AND ready=0',Date.now()+VIDEO_TTL,JSON.stringify(recipients),e.blob);
        }
      });
      this.broadcast({type:'event',seq,time:Date.now(),envelope:e,live:b.live===true,sentAt:Date.now()});
      return json({seq},201);
    }
    if(path==='/v1/ack' && request.method==='POST') {
      const b=await body(request);
      if(!authorized())return json({error:'unauthorized'},401);
      if(!Number.isSafeInteger(b.cursor)||b.cursor<0||b.cursor>this.head())return json({error:'invalid_cursor'},400);
      this.sql.exec('UPDATE devices SET cursor=MAX(cursor,?) WHERE id=?',b.cursor,deviceId);
      this.sql.exec('UPDATE devices SET deletes_from=deletes_offered WHERE id=? AND deletes_from IS NULL AND deletes_offered IS NOT NULL AND ?>=deletes_offered',deviceId,b.cursor);
      return json({ok:true});
    }
    return json({error:'not_found'},404);
  }
  /** Opens a device's live connection: devices, pin snapshot, the saved order, what it missed, then ready. */
  socket(request,url,deviceId) {
      if(request.headers.get('Upgrade')?.toLowerCase()!=='websocket') return json({error:'upgrade_required'},426);
      const after=Number(url.searchParams.get('after')||0);
      if(!Number.isSafeInteger(after)||after<0||after>this.head()) return json({error:'invalid_cursor'},409);
      for(const old of this.ctx.getWebSockets(deviceId)) close(old,4000,'Replaced connection');
      const [client,server]=Object.values(new WebSocketPair());
      const images=url.searchParams.get('images')==='1',videos=images&&url.searchParams.get('videos')==='1'&&this.row('SELECT kind FROM devices WHERE id=?',deviceId)?.kind!=='web',order=url.searchParams.get('order')==='1',deletes=url.searchParams.get('deletes')==='1',reads={images,videos,order,deletes};
      this.ctx.acceptWebSocket(server,[deviceId]);server.serializeAttachment({deviceId,images,videos,order,deletes});
      server.send(JSON.stringify({type:'devices',devices:this.members()}));
      const oldest=this.row('SELECT COALESCE(MIN(seq),0) AS seq FROM events').seq;
      if(after===0 || (oldest>0 && after<oldest-1)) {
        const pins=this.sql.exec('SELECT envelope,seq FROM pins ORDER BY seq').toArray().map(row=>({seq:row.seq,envelope:JSON.parse(row.envelope)})).filter(row=>images||row.envelope.v===1);
        // Pin snapshots are authoritative even if ordinary history retention has elapsed.
        for(let i=0;i<pins.length;i+=50) server.send(JSON.stringify({type:'snapshot',events:pins.slice(i,i+50)}));
      }
      // The saved order goes out on every connection: a device that just updated has a cursor past the order
      // events it was never sent, and one small message is cheaper than a full catch-up.
      const saved=order&&this.row('SELECT envelope,seq FROM pin_order WHERE id=1');
      if(saved) server.send(JSON.stringify({type:'snapshot',events:[{seq:saved.seq,envelope:JSON.parse(saved.envelope)}]}));
      // Deletions this device skipped before it understood them (an older version still moved its cursor past them).
      if(deletes&&after>0&&this.row('SELECT deletes_from FROM devices WHERE id=?',deviceId)?.deletes_from==null) {
        const missed=this.sql.exec("SELECT seq,envelope,time FROM events WHERE seq<=? AND json_extract(envelope,'$.v')=5 ORDER BY seq",after).toArray();
        for(let i=0;i<missed.length;i+=50) server.send(JSON.stringify({type:'snapshot',events:missed.slice(i,i+50).map(row=>({seq:row.seq,time:row.time,envelope:JSON.parse(row.envelope)}))}));
      }
      // Caught up only once the app says it saved them (an ack at or past this head): a connection that drops first
      // gets them again next time. Applying a deletion twice changes nothing.
      if(deletes)this.sql.exec('UPDATE devices SET deletes_offered=? WHERE id=? AND deletes_from IS NULL',this.head(),deviceId);
      const rows=this.sql.exec('SELECT seq,envelope,time FROM events WHERE seq>? AND gone=0 ORDER BY seq',after).toArray().filter(row=>ClipboardRoom.readable(JSON.parse(row.envelope),reads));
      for(let i=0;i<rows.length;i+=50) server.send(JSON.stringify({type:'batch',events:rows.slice(i,i+50).map(row=>({seq:row.seq,time:row.time,envelope:JSON.parse(row.envelope)}))}));
      server.send(JSON.stringify({type:'ready',head:this.head(),serverTime:Date.now(),...(order?{order:1}:{})}));
      return new Response(null,{status:101,webSocket:client});
  }
  /** PUT …/{id}/{part}?parts=N uploads one encrypted part; GET …/{id} reports progress and who has saved it;
   * GET …/{id}/{part} downloads a part of a sent recording; POST …/{id}/received says this device saved and
   * checked it. The relay forgets a recording once every recipient has it. */
  async video(request,segments,deviceId,authorized) {
    const [id,partText,extra]=segments,group=this.group();
    if(!UUID.test(id||'')||extra!==undefined||!this.env.IMAGES)return json({error:'invalid_video'},400);
    const row=()=>this.row('SELECT * FROM videos WHERE id=? AND group_id=? AND ready>=0',id,group);
    if(partText==='received') {
      if(request.method!=='POST')return json({error:'method_not_allowed'},405);
      return this.imageSerial(async()=>{
        const video=row();if(!authorized())return json({error:'unauthorized'},401);
        if(!video||video.ready!==1)return json({error:'video_expired'},404);
        const received=new Set(JSON.parse(video.received));received.add(deviceId);
        this.sql.exec('UPDATE videos SET received=? WHERE id=?',JSON.stringify([...received]),id);
        const everyone=JSON.parse(video.recipients).every(r=>received.has(r));
        if(everyone)await this.deleteVideo(video);
        return json({ok:true,finished:everyone});
      });
    }
    if(partText===undefined) {
      if(request.method!=='GET')return json({error:'method_not_allowed'},405);
      const video=row();if(!video)return json({error:'video_expired'},404);
      const uploaded=this.sql.exec('SELECT part FROM video_parts WHERE id=? ORDER BY part',id).toArray().map(r=>r.part);
      return json({parts:video.parts,uploaded,ready:video.ready===1,recipients:JSON.parse(video.recipients),received:JSON.parse(video.received),expires:video.expires});
    }
    if(!/^\d{1,3}$/.test(partText))return json({error:'invalid_video'},400);
    const part=Number(partText);
    if(request.method==='GET'||request.method==='HEAD') {
      const video=row();
      if(!video||video.ready!==1||video.expires<Date.now()||part>=video.parts)return json({error:'video_expired'},404);
      const object=await this.env.IMAGES[request.method==='HEAD'?'head':'get'](this.videoKey(group,id,part));
      if(!authorized())return json({error:'unauthorized'},401);
      if(!object)return json({error:'video_expired'},404);
      return new Response(request.method==='HEAD'?null:object.body,{headers:{'Content-Type':'application/octet-stream','Content-Length':String(object.size),'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
    }
    if(request.method!=='PUT')return json({error:'method_not_allowed'},405);
    const parts=Number(new URL(request.url).searchParams.get('parts'));
    if(!Number.isSafeInteger(parts)||parts<1||parts>MAX_PARTS||part>=parts)return json({error:'invalid_video'},400);
    const bytes=await readBody(request,MAX_PART);
    if(bytes.length<29)return json({error:'invalid_video'},400);
    return this.imageSerial(async()=>{
      if(!authorized())return json({error:'unauthorized'},401);
      let video=this.row('SELECT * FROM videos WHERE id=?',id);
      if(video&&(video.group_id!==group||video.origin!==deviceId||video.parts!==parts||video.ready<0))return json({error:'video_conflict'},409);
      const old=this.row('SELECT bytes FROM video_parts WHERE id=? AND part=?',id,part);
      if(video?.ready===1)return old?json({ok:true}):json({error:'video_conflict'},409);
      if(this.videoBytes()-(old?.bytes||0)+bytes.length>VIDEO_BUDGET){await this.pruneVideos();if(this.videoBytes()-(old?.bytes||0)+bytes.length>VIDEO_BUDGET)return json({error:'video_storage_full'},507);}
      if(!video)this.sql.exec('INSERT INTO videos(id,group_id,origin,parts,expires,ready) VALUES (?,?,?,?,?,0)',id,group,deviceId,parts,Date.now()+VIDEO_ORPHAN_TTL);
      else this.sql.exec('UPDATE videos SET expires=? WHERE id=?',Date.now()+VIDEO_ORPHAN_TTL,id);
      await this.scheduleImages();
      await this.env.IMAGES.put(this.videoKey(group,id,part),bytes,{httpMetadata:{contentType:'application/octet-stream',cacheControl:'no-store'}});
      if(!authorized()||!this.row('SELECT id FROM videos WHERE id=? AND ready=0',id)){await this.env.IMAGES.delete(this.videoKey(group,id,part));return json({error:'unauthorized'},401);}
      this.sql.exec('INSERT OR REPLACE INTO video_parts(id,part,bytes) VALUES (?,?,?)',id,part,bytes.length);
      return json({ok:true},201);
    });
  }
  webSocketMessage(ws,message){if(message!=='ping')close(ws,1008,'Use authenticated HTTP for changes');}
  webSocketClose(ws,code){close(ws,code);}
  webSocketError(ws){close(ws,1011,'Reconnect');}
}

import {test,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID,randomBytes,createCipheriv} from 'node:crypto';
import {readFile,writeFile,mkdtemp,mkdir,rm} from 'node:fs/promises';
import {resolve} from 'node:path';
import {spawn} from 'node:child_process';
import net from 'node:net';
import WebSocket from 'ws';

let child,base,stateDir,setup,group,key,workerLog='';
const sockets=[];
const device=name=>({id:randomUUID(),token:randomBytes(32).toString('base64url'),name});
const pixel=device('Pixel test'),fold=device('Fold test'),oppo=device('Oppo test');
const headers=d=>({'Content-Type':'application/json','Authorization':'Bearer '+d.token,'X-Device':d.id,'X-Group':group});
async function request(path,method='GET',data,auth=pixel,extra={}) {
 const response=await fetch(base+path,{method,headers:{...headers(auth),...extra},body:data===undefined?undefined:JSON.stringify(data)});
 const raw=await response.text();
 try{return {status:response.status,body:JSON.parse(raw)};}
 catch{throw new Error(`${method} ${path}: HTTP ${response.status}: ${raw.slice(0,500)}\n${workerLog.slice(-4000).replaceAll(setup,'[redacted]')}`);}
}
function envelope(origin,kind='copy',clip=randomUUID(),clock=1,text='synthetic clipboard test') {
 const e={v:1,group,id:randomUUID(),origin:origin.id,clip,kind,clock};
 const aad=[e.v,e.group,e.id,e.origin,e.clip,e.kind,e.clock].join('|');
 const nonce=randomBytes(12),cipher=createCipheriv('aes-256-gcm',key,nonce);cipher.setAAD(Buffer.from(aad));
 const data=Buffer.concat([cipher.update(JSON.stringify({text,name:origin.name})),cipher.final(),cipher.getAuthTag()]);
 return {...e,nonce:nonce.toString('base64url'),data:data.toString('base64url')};
}
async function connect(d,after=0,images=false,videos=false,order=false) {
 const messages=[];const ws=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after='+after+(images?'&images=1':'')+(videos?'&videos=1':'')+(order?'&order=1':''),{headers:headers(d)});sockets.push(ws);
 ws.on('message',data=>messages.push(JSON.parse(data.toString())));
 await new Promise((resolve,reject)=>{ws.once('open',resolve);ws.once('error',reject);});
 await until(()=>messages.some(m=>m.type==='ready'));
 return {ws,messages};
}
async function until(predicate,timeout=10000) {
 const start=Date.now();while(!predicate()){if(Date.now()-start>timeout)throw new Error('Timed out');await new Promise(r=>setTimeout(r,25));}
}
before(async()=>{
 const server=net.createServer();await new Promise(r=>server.listen(0,'127.0.0.1',r));const port=server.address().port;await new Promise(r=>server.close(r));base='http://127.0.0.1:'+port;
 setup=randomBytes(32).toString('base64url');group=randomUUID();key=randomBytes(32);
 await mkdir('.test-state',{recursive:true});
 stateDir=await mkdtemp('.test-state/run-');
 const config=JSON.parse(await readFile('wrangler.jsonc','utf8'));config.main=resolve('src/worker.js');config.assets.directory=resolve('web');
 await writeFile(stateDir+'/wrangler.json',JSON.stringify(config));await writeFile(stateDir+'/.dev.vars','SETUP_SECRET='+setup+'\n',{mode:0o600});
 child=spawn(process.execPath,['node_modules/wrangler/bin/wrangler.js','dev','--config',stateDir+'/wrangler.json','--port',String(port),'--persist-to',stateDir+'/data'],{stdio:['ignore','pipe','pipe'],env:{...process.env,WRANGLER_SEND_METRICS:'false'}});
 child.stdout.on('data',b=>workerLog+=b);child.stderr.on('data',b=>workerLog+=b);
 for(let i=0;i<100;i++){try{if((await fetch(base+'/health')).ok)return;}catch{}await new Promise(r=>setTimeout(r,200));}
 throw new Error('Local Worker did not start: '+workerLog.replaceAll(setup,'[redacted]'));
});
after(async()=>{
 for(const socket of sockets)socket.terminate();
 if(child){child.kill('SIGTERM');await Promise.race([new Promise(r=>child.once('exit',r)),new Promise(r=>setTimeout(r,3000))]);}
 if(stateDir)await rm(stateDir,{recursive:true,force:true});
});

test('private encrypted relay',async t=>{
 await t.test('creation is protected and retry is idempotent',async()=>{
  assert.equal((await request('/v1/create','POST',{...pixel,group})).status,403);
  const auth={Authorization:'Bearer '+setup};
  assert.equal((await request('/v1/create','POST',{...pixel,group},pixel,auth)).status,201);
  assert.equal((await request('/v1/create','POST',{...pixel,group},pixel,auth)).status,200);
  assert.equal((await request('/v1/create','POST',{...fold,group},fold,auth)).status,409);
  assert.equal((await request('/v1/devices','GET',undefined,fold)).status,401);
 });
 await t.test('one-use invitation pairs the intended device and retries safely',async()=>{
  const id=randomUUID(),secret=randomBytes(32).toString('base64url');
  assert.equal((await request('/v1/invite','POST',{id,token:secret})).status,200);
  const body={...fold,group,invite:id},auth={Authorization:'Invite '+secret};
  assert.equal((await request('/v1/join','POST',body,fold,auth)).status,201);
  assert.equal((await request('/v1/join','POST',body,fold,auth)).status,200);
  assert.equal((await request('/v1/join','POST',{...oppo,group,invite:id},oppo,auth)).status,409);
  assert.equal((await request('/v1/devices','GET',undefined,fold)).body.devices.length,2);
 });
 let sent;
 await t.test('live delivery keeps content encrypted and rejects origin spoofing',async()=>{
  const receiver=await connect(fold);sent=envelope(pixel);
  assert.equal((await request('/v1/events','POST',{envelope:sent,live:true})).status,201);
  await until(()=>receiver.messages.some(m=>m.type==='event'));
  const received=receiver.messages.find(m=>m.type==='event');
  assert.equal(received.live,true);assert.deepEqual(received.envelope,sent);
  assert(!JSON.stringify(received).includes('synthetic clipboard test'));
  assert.equal((await request('/v1/events','POST',{envelope:sent,live:true},fold)).status,400);
  receiver.ws.close();
 });
 await t.test('retry does not create another operation; conflicting replay is rejected',async()=>{
  const result=await request('/v1/events','POST',{envelope:sent,live:true});assert.equal(result.status,200);assert.equal(result.body.duplicate,true);
  assert.equal((await request('/v1/events','POST',{envelope:{...sent,data:'changed'}})).status,409);
 });
 await t.test('offline catch-up is a non-live batch with durable pin state',async()=>{
  const pin=envelope(pixel,'pin',sent.clip,2);await request('/v1/events','POST',{envelope:pin,live:true});
  const receiver=await connect(fold);
  assert(receiver.messages.some(m=>m.type==='snapshot'&&m.events.some(row=>row.envelope.kind==='pin')));
  assert(receiver.messages.some(m=>m.type==='batch'&&m.events.some(row=>row.envelope.id===sent.id)));
  assert(receiver.messages.filter(m=>m.type==='batch').every(m=>!m.live));receiver.ws.close();
 });
 await t.test('a delayed old pin cannot undo a newer unpin',async()=>{
  await request('/v1/events','POST',{envelope:envelope(fold,'unpin',sent.clip,5)},fold);
  await request('/v1/events','POST',{envelope:envelope(pixel,'pin',sent.clip,3)});
  const receiver=await connect(fold);const snapshot=receiver.messages.filter(m=>m.type==='snapshot').flatMap(m=>m.events);
  assert.equal(snapshot.find(row=>row.envelope.clip===sent.clip).envelope.kind,'unpin');receiver.ws.close();
 });
 await t.test('wrong group and oversized requests are rejected',async()=>{
  assert.equal((await request('/v1/devices','GET',undefined,pixel,{'X-Group':randomUUID()})).status,401);
  assert.equal((await request('/v1/events','POST',{padding:'x'.repeat(70000)})).status,400);
 });
 let imageId;
 await t.test('private image upload is bounded, authenticated and immutable',async()=>{
  imageId=randomUUID();const bytes=randomBytes(103+28),url=base+'/v1/images/'+imageId;
  const imageHeaders={...headers(pixel),'Content-Type':'application/octet-stream'};
  assert.equal((await fetch(url,{method:'PUT',body:bytes})).status,401);
  assert.equal((await fetch(url,{method:'HEAD',headers:imageHeaders})).status,404);
  assert.equal((await fetch(url,{method:'PUT',headers:imageHeaders,body:bytes})).status,201);
  assert.equal((await fetch(url,{method:'PUT',headers:imageHeaders,body:bytes})).status,200);
  assert.equal((await fetch(url,{method:'PUT',headers:imageHeaders,body:randomBytes(bytes.length)})).status,409);
  const get=await fetch(url,{headers:headers(fold)});
  assert.equal(get.status,200);assert.equal(get.headers.get('cache-control'),'no-store');assert.deepEqual(Buffer.from(await get.arrayBuffer()),bytes);
  const head=await fetch(url,{method:'HEAD',headers:imageHeaders});assert.equal(head.status,200);assert.equal(Number(head.headers.get('content-length')),bytes.length);assert.equal((await head.arrayBuffer()).byteLength,0);
  assert.equal((await fetch(url,{headers:{...imageHeaders,'X-Group':randomUUID()}})).status,401);
  assert.equal((await fetch(base+'/v1/images/'+randomUUID(),{method:'PUT',headers:imageHeaders,body:Buffer.alloc(8*1024*1024+29)})).status,413);
 });
 await t.test('image events reach capable clients while old clients continue text sync',async()=>{
  const legacy=await connect(fold),modern=await connect(pixel,0,true);
  const image={...envelope(pixel),v:2,blob:imageId};
  assert.equal((await request('/v1/events','POST',{envelope:{...image,blob:randomUUID()},live:true})).body.error,'image_missing');
  assert.equal((await request('/v1/events','POST',{envelope:{...image,blob:'../../unsafe'}})).status,400);
  assert.equal((await request('/v1/events','POST',{envelope:image,live:true})).status,201);
  await until(()=>modern.messages.some(m=>m.envelope?.id===image.id));
  const pin={...image,id:randomUUID(),kind:'pin',clock:20};
  assert.equal((await request('/v1/events','POST',{envelope:pin})).status,201);
  const text=envelope(pixel,'copy',randomUUID(),21);await request('/v1/events','POST',{envelope:text});
  await until(()=>legacy.messages.some(m=>m.envelope?.id===text.id));
  assert(!legacy.messages.some(m=>m.envelope?.v===2));
  legacy.ws.close();modern.ws.close();
  const offline=await connect(pixel,0,true);
  assert(offline.messages.some(m=>m.type==='snapshot'&&m.events.some(row=>row.envelope.id===pin.id)));
  assert(offline.messages.some(m=>m.type==='batch'&&m.events.some(row=>row.envelope.id===image.id)));offline.ws.close();
  const old=await connect(fold);assert(!old.messages.some(m=>m.events?.some(row=>row.envelope.v===2)));old.ws.close();
 });
 await t.test('recordings go up in parts, reach only capable clients and leave once every device has them',async()=>{
  const invite=randomUUID(),secret=randomBytes(32).toString('base64url');
  assert.equal((await request('/v1/invite','POST',{id:invite,token:secret})).status,200);
  assert.equal((await request('/v1/join','POST',{...oppo,group,invite},oppo,{Authorization:'Invite '+secret})).status,201);
  const id=randomUUID(),url=part=>base+'/v1/videos/'+id+'/'+part+'?parts=2';
  const put=(part,body,who=pixel)=>fetch(url(part),{method:'PUT',headers:{...headers(who),'Content-Type':'application/octet-stream'},body});
  const parts=[randomBytes(8*1024*1024+28),randomBytes(500)];
  assert.equal((await fetch(url(0),{method:'PUT',body:parts[0]})).status,401);
  assert.equal((await put(0,parts[0])).status,201);
  assert.equal((await put(0,parts[0])).status,201,'a retried part replaces itself');
  assert.equal((await put(1,parts[1],fold)).status,409,'only the sender adds parts');
  assert.equal((await fetch(base+'/v1/videos/'+id+'/1?parts=3',{method:'PUT',headers:headers(pixel),body:parts[1]})).status,409,'part count is fixed');
  assert.equal((await fetch(base+'/v1/videos/'+randomUUID()+'/0?parts=1',{method:'PUT',headers:headers(pixel),body:Buffer.alloc(8*1024*1024+29)})).status,413);
  const video={...envelope(pixel),v:3,blob:id};
  assert.equal((await request('/v1/events','POST',{envelope:video})).body.error,'video_missing','not announced before every part is up');
  assert.equal((await fetch(base+'/v1/videos/'+id+'/0',{headers:headers(fold)})).status,404,'not readable before it is announced');
  assert.equal((await put(1,parts[1])).status,201);
  assert.deepEqual((await request('/v1/videos/'+id)).body.uploaded,[0,1]);
  assert.equal((await request('/v1/events','POST',{envelope:{...video,id:randomUUID(),kind:'pin'}})).status,400,'recordings are never shared pins');
  const legacy=await connect(fold,0,true),capable=await connect(oppo,0,true,true);
  assert.equal((await request('/v1/events','POST',{envelope:video,live:true})).status,201);
  await until(()=>capable.messages.some(m=>m.envelope?.id===video.id));
  const text=envelope(pixel,'copy',randomUUID(),40);await request('/v1/events','POST',{envelope:text});
  await until(()=>legacy.messages.some(m=>m.envelope?.id===text.id));
  assert(!legacy.messages.some(m=>m.envelope?.v===3),'an image-only client never sees a recording');
  legacy.ws.close();capable.ws.close();
  const old=await connect(fold,0,true);assert(!old.messages.some(m=>m.events?.some(row=>row.envelope.v===3)));old.ws.close();
  const catchUp=await connect(fold,0,true,true);assert(catchUp.messages.some(m=>m.events?.some(row=>row.envelope.id===video.id)));catchUp.ws.close();
  for(const [i,bytes] of parts.entries()) {
   const got=await fetch(base+'/v1/videos/'+id+'/'+i,{headers:headers(fold)});
   assert.equal(got.status,200);assert.deepEqual(Buffer.from(await got.arrayBuffer()),bytes);
  }
  assert.equal((await fetch(base+'/v1/videos/'+id+'/0',{headers:{...headers(fold),'X-Group':randomUUID()}})).status,401);
  assert.equal((await put(0,parts[0])).status,200,'a finished recording keeps its parts');
  let status=(await request('/v1/videos/'+id)).body;
  assert.deepEqual(new Set(status.recipients),new Set([fold.id,oppo.id]));assert.deepEqual(status.received,[]);
  assert.equal((await request('/v1/videos/'+id+'/received','POST',{},fold)).body.finished,false);
  assert.equal((await fetch(base+'/v1/videos/'+id+'/1',{headers:headers(oppo)})).status,200,'still there for the device that has not saved it');
  assert.equal((await request('/v1/videos/'+id+'/received','POST',{},oppo)).body.finished,true);
  assert.equal((await request('/v1/videos/'+id)).status,404,'gone once every device has it');
  assert.equal((await fetch(base+'/v1/videos/'+id+'/0',{headers:headers(fold)})).status,404);
 });
 await t.test('pin order reaches only clients that ask for it, the newest wins and it arrives on every connection',async()=>{
  const order=(who,clock)=>({...envelope(who,'order',group,clock),v:4});
  const legacy=await connect(fold,0,true,true),modern=await connect(oppo,0,true,true,true);
  assert.equal(modern.messages.find(m=>m.type==='ready').order,1,'the relay says it keeps orders');
  assert.equal(legacy.messages.find(m=>m.type==='ready').order,undefined);
  assert.equal((await request('/v1/events','POST',{envelope:{...order(pixel,50),kind:'pin'}})).status,400,'version 4 is only an order');
  assert.equal((await request('/v1/events','POST',{envelope:envelope(pixel,'order',group,50)})).status,400,'an order is only version 4');
  assert.equal((await request('/v1/events','POST',{envelope:{...order(pixel,50),blob:randomUUID()}})).status,400,'an order has no blob');
  const first=order(pixel,50);
  assert.equal((await request('/v1/events','POST',{envelope:first,live:true})).status,201);
  await until(()=>modern.messages.some(m=>m.envelope?.id===first.id));
  const text=envelope(pixel,'copy',randomUUID(),51);await request('/v1/events','POST',{envelope:text});
  await until(()=>legacy.messages.some(m=>m.envelope?.id===text.id));
  assert(!legacy.messages.some(m=>m.envelope?.v===4),'an older client never sees an order');
  const late=order(fold,49);assert.equal((await request('/v1/events','POST',{envelope:late},fold)).status,201,'a late older order is accepted but not kept');
  legacy.ws.close();modern.ws.close();
  const probe=await connect(oppo,0,true,true,true);const head=probe.messages.find(m=>m.type==='ready').head;probe.ws.close();
  const saved=c=>c.messages.filter(m=>m.type==='snapshot').flatMap(m=>m.events).filter(row=>row.envelope.v===4);
  const current=await connect(oppo,head,true,true,true);
  assert.deepEqual(saved(current).map(row=>row.envelope.id),[first.id],'a device whose cursor is past the order still gets the newest one');
  assert(!current.messages.some(m=>m.type==='batch'),'nothing else is replayed');current.ws.close();
  const tie=order(fold,50);await request('/v1/events','POST',{envelope:tie},fold);
  const newer=order(fold,60);await request('/v1/events','POST',{envelope:newer},fold);
  const again=await connect(oppo,head,true,true,true);
  assert.deepEqual(saved(again).map(row=>row.envelope.id),[newer.id]);
  assert(again.messages.some(m=>m.type==='batch'&&m.events.some(row=>row.envelope.id===newer.id)),'and the events it missed');again.ws.close();
  const old=await connect(fold,0,true,true);assert(!old.messages.some(m=>m.events?.some(row=>row.envelope.v===4)),'not even in a full catch-up');old.ws.close();
 });
 const join=async(who,kind)=>{
  const invite=randomUUID(),secret=randomBytes(32).toString('base64url');
  assert.equal((await request('/v1/invite','POST',{id:invite,token:secret})).status,200);
  return request('/v1/join','POST',{...who,group,invite,...(kind?{kind}:{})},who,{Authorization:'Invite '+secret});
 };
 const web=device('Chrome test');
 const ticketSocket=async(ticket,query='&after=0&images=1&videos=1&order=1&deletes=1')=>{
  const messages=[];const ws=new WebSocket(base.replace('http:','ws:')+'/v1/socket?ticket='+ticket+query);ws.on('error',()=>{});sockets.push(ws);
  ws.on('message',data=>messages.push(JSON.parse(data.toString())));
  const status=await new Promise(resolve=>{ws.once('open',()=>resolve(101));ws.once('unexpected-response',(req,res)=>resolve(res.statusCode));ws.once('error',()=>resolve(0));});
  if(status===101)await until(()=>messages.some(m=>m.type==='ready'));
  return {ws,messages,status};
 };
 await t.test('a browser pairs as a web device and opens its socket with a one-use ticket',async()=>{
  assert.equal((await join(device('Bad kind'),'watch')).status,400);
  assert.equal((await join(web,'web')).status,201);
  const listed=(await request('/v1/devices')).body.devices;
  assert.equal(listed.find(d=>d.id===web.id).kind,'web');assert.equal(listed.find(d=>d.id===pixel.id).kind,'app');
  assert.equal(listed.find(d=>d.id===pixel.id).owner,true);assert.equal(listed.find(d=>d.id===web.id).owner,false);
  const issued=await request('/v1/ticket','POST',{},web);assert.equal(issued.status,200);
  assert.equal((await fetch(base+'/v1/ticket',{method:'POST'})).status,401,'only a paired device gets a ticket');
  const open=await ticketSocket(issued.body.ticket);assert.equal(open.status,101);
  assert(open.messages.some(m=>m.type==='devices'));
  assert.equal((await ticketSocket(issued.body.ticket)).status,401,'a ticket works once');
  assert.equal((await ticketSocket(randomBytes(32).toString('base64url'))).status,401,'an unknown ticket is refused');
  const bare=await new Promise(resolve=>{const ws=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after=0');ws.on('error',()=>{});sockets.push(ws);ws.once('unexpected-response',(q,r)=>resolve(r.statusCode));ws.once('open',()=>resolve(101));});
  assert.equal(bare,401,'no ticket and no headers: refused');
  // Live events reach the browser's socket.
  const text=envelope(pixel,'copy',randomUUID(),70);await request('/v1/events','POST',{envelope:text,live:true});
  await until(()=>open.messages.some(m=>m.envelope?.id===text.id));
  assert(typeof open.messages.find(m=>m.envelope?.id===text.id).time==='number','events carry the time the relay got them');
  open.ws.close();
 });
 await t.test('a recording never waits for a browser, and a browser never gets one',async()=>{
  const id=randomUUID(),bytes=randomBytes(300);
  assert.equal((await fetch(base+'/v1/videos/'+id+'/0?parts=1',{method:'PUT',headers:{...headers(pixel),'Content-Type':'application/octet-stream'},body:bytes})).status,201);
  const browser=await ticketSocket((await request('/v1/ticket','POST',{},web)).body.ticket);
  const video={...envelope(pixel,'copy',randomUUID(),71),v:3,blob:id};
  assert.equal((await request('/v1/events','POST',{envelope:video,live:true})).status,201);
  const text=envelope(pixel,'copy',randomUUID(),72);await request('/v1/events','POST',{envelope:text,live:true});
  await until(()=>browser.messages.some(m=>m.envelope?.id===text.id));
  assert(!browser.messages.some(m=>m.envelope?.v===3),'a browser asking for recordings still gets none');browser.ws.close();
  const status=(await request('/v1/videos/'+id)).body;
  assert(!status.recipients.includes(web.id),'the browser is not a recipient');
  assert.deepEqual(new Set(status.recipients),new Set([fold.id,oppo.id]));
  assert.equal((await request('/v1/videos/'+id+'/received','POST',{},fold)).body.finished,false);
  // Removing the last device that hasn't saved it finishes the recording.
  assert.equal((await request('/v1/devices/remove','POST',{id:oppo.id})).status,200);
  assert.equal((await request('/v1/videos/'+id)).status,404,'gone once every remaining device has it');
  assert.equal((await request('/v1/devices','GET',undefined,oppo)).status,401,'the removed device is no longer authorized');
  assert.equal((await join(oppo)).status,201,'it can be paired again');
 });
 await t.test('deleting a clip reaches only clients that understand it and clears its copies from history',async()=>{
  const del=(who,clip,clock)=>({...envelope(who,'delete',clip,clock,''),v:5});
  const clip=randomUUID(),copy=envelope(pixel,'copy',clip,80,'delete me');
  await request('/v1/events','POST',{envelope:copy});
  const legacy=await connect(fold,0,true,true,true);
  const messages=[];const capable=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after=0&images=1&order=1&deletes=1',{headers:headers(oppo)});sockets.push(capable);
  capable.on('message',d=>messages.push(JSON.parse(d.toString())));await until(()=>messages.some(m=>m.type==='ready'));
  assert(messages.some(m=>m.events?.some(row=>row.envelope.id===copy.id)),'before: the copy is in history');
  assert.equal((await request('/v1/events','POST',{envelope:{...del(web,clip,81),kind:'copy'}},web)).status,400,'version 5 is only a deletion');
  assert.equal((await request('/v1/events','POST',{envelope:envelope(web,'delete',clip,81)},web)).status,400,'a deletion is only version 5');
  assert.equal((await request('/v1/events','POST',{envelope:{...del(web,clip,81),blob:randomUUID()}},web)).status,400);
  const gone=del(web,clip,81);
  assert.equal((await request('/v1/events','POST',{envelope:gone,live:true},web)).status,201);
  await until(()=>messages.some(m=>m.envelope?.id===gone.id));
  const after=envelope(pixel,'copy',randomUUID(),82);await request('/v1/events','POST',{envelope:after});
  await until(()=>legacy.messages.some(m=>m.envelope?.id===after.id));
  assert(!legacy.messages.some(m=>m.envelope?.v===5),'an older client never sees a deletion');
  legacy.ws.close();capable.close();
  const fresh=await connect(fold,0,true,true,true);
  assert(!fresh.messages.some(m=>m.events?.some(row=>row.envelope.id===copy.id)),'the copy is gone from history');fresh.ws.close();
  const m2=[];const later=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after=0&images=1&order=1&deletes=1',{headers:headers(oppo)});sockets.push(later);
  later.on('message',d=>m2.push(JSON.parse(d.toString())));await until(()=>m2.some(m=>m.type==='ready'));
  assert(m2.some(m=>m.events?.some(row=>row.envelope.id===gone.id)),'the deletion stays for devices that were offline');later.close();
  const retried=await request('/v1/events','POST',{envelope:copy});
  assert.equal(retried.status,200,'a sender retrying the deleted copy gets "duplicate", not a new copy');assert.equal(retried.body.duplicate,true);
  const m3=[];const third=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after=0&images=1&order=1&deletes=1',{headers:headers(fold)});sockets.push(third);
  third.on('message',d=>m3.push(JSON.parse(d.toString())));await until(()=>m3.some(m=>m.type==='ready'));
  assert(!m3.some(m=>m.events?.some(row=>row.envelope.id===copy.id)),'and the deleted copy still never replays');third.close();
  const pinned=randomUUID();await request('/v1/events','POST',{envelope:envelope(pixel,'copy',pinned,83)});
  await request('/v1/events','POST',{envelope:envelope(pixel,'pin',pinned,84)});
  assert.equal((await request('/v1/events','POST',{envelope:del(web,pinned,85)},web)).body.error,'pinned','a shared pin must be unpinned first');
  await request('/v1/events','POST',{envelope:envelope(web,'unpin',pinned,86)},web);
  assert.equal((await request('/v1/events','POST',{envelope:del(web,pinned,87)},web)).status,201);
 });
 await t.test('a device that skipped deletions while it was an older version gets them once, the first time it asks',async()=>{
  const old=device('Old phone');assert.equal((await join(old)).status,201);
  const legacy=await connect(old,0,true,true,true);const head0=legacy.messages.find(m=>m.type==='ready').head;legacy.ws.close();
  const clip=randomUUID();await request('/v1/events','POST',{envelope:envelope(pixel,'copy',clip,120,'old phone kept this')});
  const gone={...envelope(web,'delete',clip,121,'old phone kept this'),v:5};await request('/v1/events','POST',{envelope:gone},web);
  const skipped=await connect(old,head0,true,true,true);const head1=skipped.messages.find(m=>m.type==='ready').head;
  assert(!skipped.messages.some(m=>m.events?.some(row=>row.envelope.v===5)),'the older version skips it and moves past it');skipped.ws.close();
  const ask=async after=>{const m=[];const ws=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after='+after+'&images=1&order=1&deletes=1',{headers:headers(old)});sockets.push(ws);ws.on('message',d=>m.push(JSON.parse(d.toString())));await until(()=>m.some(x=>x.type==='ready'));ws.close();return m;};
  const first=await ask(head1);
  const sent=first.filter(m=>m.type==='snapshot').flatMap(m=>m.events).find(row=>row.envelope.id===gone.id);
  assert(sent,'updated, it gets the deletion it skipped');assert(typeof sent.time==='number','with the time it was made');
  const again=await ask(head1);
  assert(again.some(m=>m.events?.some(row=>row.envelope.id===gone.id)),'a connection that dropped before saying it saved them gets them again');
  const behind=await request('/v1/ack','POST',{cursor:head1-1},old);assert.equal(behind.status,200);
  assert((await ask(head1)).some(m=>m.events?.some(row=>row.envelope.id===gone.id)),'an ack short of the head it was offered at is not enough');
  const head2=again.find(m=>m.type==='ready').head;assert.equal((await request('/v1/ack','POST',{cursor:head2},old)).status,200);
  const second=await ask(head2);
  assert(!second.some(m=>m.events?.some(row=>row.envelope.id===gone.id)),'once saved, never again');
  await request('/v1/devices/remove','POST',{id:old.id});
 });
 await t.test('25 devices at most: the last slot goes to one of two at once, and removing a device frees one',async()=>{
  let count=(await request('/v1/devices')).body.devices.length;
  const extras=[];
  while(count<24){const d=device('Extra '+count);assert.equal((await join(d)).status,201);extras.push(d);count++;}
  const prepared=[];
  for(const d of [device('Race A'),device('Race B')]){const invite=randomUUID(),secret=randomBytes(32).toString('base64url');await request('/v1/invite','POST',{id:invite,token:secret});prepared.push({d,invite,secret});}
  const results=await Promise.all(prepared.map(p=>request('/v1/join','POST',{...p.d,group,invite:p.invite},p.d,{Authorization:'Invite '+p.secret})));
  assert.deepEqual(results.map(r=>r.status).sort(),[201,409]);assert.equal(results.find(r=>r.status===409).body.error,'device_limit');
  assert.equal((await request('/v1/devices')).body.devices.length,25);
  assert.equal((await join(device('Twenty-sixth'))).body.error,'device_limit');
  assert.equal((await request('/v1/devices/remove','POST',{id:extras[1].id},extras[0])).status,403,'only the creating phone removes another device');
  assert.equal((await request('/v1/devices/remove','POST',{id:pixel.id})).status,409,'the creating phone stays');
  const live=await connect(extras[2]);const closed=new Promise(r=>live.ws.once('close',code=>r(code)));
  assert.equal((await request('/v1/devices/remove','POST',{id:extras[2].id})).status,200);
  assert.equal(await closed,4003,'its connection is closed');
  assert.equal((await request('/v1/devices/remove','POST',{id:extras[3].id},extras[3])).status,200,'a device can remove itself');
  assert.equal((await request('/v1/devices/remove','POST',{id:extras[3].id})).status,200,'removing twice is harmless');
  assert.equal((await request('/v1/devices')).body.devices.length,23);
  assert.equal((await join(device('Back in'))).status,201);
  const issued=(await request('/v1/ticket','POST',{},extras[4])).body.ticket;
  await request('/v1/devices/remove','POST',{id:extras[4].id});
  assert.equal((await ticketSocket(issued)).status,401,'a removed device\'s ticket no longer opens a socket');
  for(const d of extras.slice(5))await request('/v1/devices/remove','POST',{id:d.id});
 });
 await t.test('the website is served from the relay with its security headers',async()=>{
  const page=await fetch(base+'/');assert.equal(page.status,200);
  assert.match(page.headers.get('content-type'),/text\/html/);
  assert.match(page.headers.get('content-security-policy')||'',/default-src 'self'/);
  assert.equal(page.headers.get('x-frame-options'),'DENY');
  assert.equal((await fetch(base+'/v1/nothing',{headers:headers(pixel)})).status,404);
 });
 await t.test('owner reset invalidates former devices and invitations',async()=>{
  assert.equal((await request('/v1/reset','POST',{...fold,group:randomUUID()},fold)).status,403);
  const next={...pixel,group:randomUUID(),token:randomBytes(32).toString('base64url')};
  assert.equal((await request('/v1/reset','POST',next)).status,200);
  assert.equal((await request('/v1/devices','GET',undefined,fold)).status,401);
  assert.equal((await request('/v1/devices')).status,401);
  group=next.group;pixel.token=next.token;
  assert.equal((await request('/v1/devices')).body.devices.length,1);
  assert.equal((await fetch(base+'/v1/images/'+imageId,{headers:headers(pixel)})).status,404);
  const fresh=await connect(pixel,0,true,true,true);assert(!fresh.messages.some(m=>m.events?.some(row=>row.envelope.v===4)),'the reset group starts without an order');fresh.ws.close();
 });
});

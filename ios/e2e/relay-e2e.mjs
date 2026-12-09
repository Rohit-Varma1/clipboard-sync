// Live end-to-end check of the iPhone app in a simulator against a local relay. This script plays the Pixel and the
// Oppo; the app (a Debug build) joins and reports what it holds. The simulator must be a fresh one without the app.
// node ios/e2e/relay-e2e.mjs <simulator-udid> <Clipboard.app> [--keep] : --keep leaves the relay up for UI checks.
import {createRequire} from 'node:module';
import {randomUUID,randomBytes,createCipheriv,createDecipheriv,createHash} from 'node:crypto';
import {readFile,writeFile,mkdtemp,rm} from 'node:fs/promises';
import {resolve,dirname,join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawn,spawnSync} from 'node:child_process';
import {tmpdir} from 'node:os';
import net from 'node:net';

const root=resolve(dirname(fileURLToPath(import.meta.url)),'../..');
const relayDir=join(root,'relay');
const require=createRequire(join(relayDir,'package.json'));
const WebSocket=require('ws');
const wranglerBin=join(relayDir,'node_modules/wrangler/bin/wrangler.js');

let child,base,stateDir,setup,group,key,workerLog='',failed=0;
const sockets=[];
const device=name=>({id:randomUUID(),token:randomBytes(32).toString('base64url'),name});
const pixel=device('Pixel'),mac=device('Mac');
const headers=d=>({'Content-Type':'application/json','Authorization':'Bearer '+d.token,'X-Device':d.id,'X-Group':group});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const result=(ok,step,detail='')=>{if(!ok)failed++;console.log(`${ok?'PASS':'FAIL'} ${step}${detail?' — '+detail:''}`);return ok;};

async function request(path,method='GET',data,auth=pixel,extra={}) {
 const response=await fetch(base+path,{method,headers:{...headers(auth),...extra},body:data===undefined?undefined:(data instanceof Uint8Array?data:JSON.stringify(data))});
 const raw=await response.text();
 let body;try{body=JSON.parse(raw);}catch{body=raw;}
 return {status:response.status,body};
}
function seal(plain,aad){
 const nonce=randomBytes(12),cipher=createCipheriv('aes-256-gcm',key,nonce);cipher.setAAD(Buffer.from(aad));
 return {nonce,data:Buffer.concat([cipher.update(plain),cipher.final(),cipher.getAuthTag()])};
}
function envelope(origin,{kind='copy',clip=randomUUID(),clock=1,text='',label,image}={}) {
 const e={v:image?2:1,group,id:randomUUID(),origin:origin.id,clip,kind,clock};
 if(image)e.blob=image.blob;
 const aad=[e.v,e.group,e.id,e.origin,e.clip,e.kind,e.clock].join('|')+(e.v===2?'|'+e.blob:'');
 const payload={text,name:origin.name};if(image)payload.image=image;if(label!==undefined)payload.label=label;
 const {nonce,data}=seal(JSON.stringify(payload),aad);
 return {...e,nonce:nonce.toString('base64url'),data:data.toString('base64url')};
}
/** The group's pin order (version 4): shared pins top first, by clip id. */
function orderEnvelope(origin,list,clock) {
 const e={v:4,group,id:randomUUID(),origin:origin.id,clip:group,kind:'order',clock};
 const {nonce,data}=seal(JSON.stringify({text:'',name:origin.name,order:list}),[e.v,e.group,e.id,e.origin,e.clip,e.kind,e.clock].join('|'));
 return {...e,nonce:nonce.toString('base64url'),data:data.toString('base64url')};
}
async function post(origin,e,live=true){const r=await request('/v1/events','POST',{envelope:e,live},origin);if(r.status!==201)throw new Error('event rejected: '+r.status+' '+JSON.stringify(r.body));return r.body.seq;}
async function invite(auth){
 const id=randomUUID(),secret=randomBytes(32).toString('base64url');
 const r=await request('/v1/invite','POST',{id,token:secret},auth);if(r.status!==200)throw new Error('invite '+r.status);
 const inv={v:1,url:base,group,key:key.toString('base64url'),invite:id,secret,expires:r.body.expires};
 return {inv,code:'clipboard://pair#'+Buffer.from(JSON.stringify(inv)).toString('base64url')};
}
async function until(predicate,timeout=10000){const start=Date.now();while(!predicate()){if(Date.now()-start>timeout)return false;await sleep(25);}return true;}

const [udid,appPath]=process.argv.slice(2),keep=process.argv.includes('--keep');
const APP='com.rohitvarma.clipboard',oppo=device('Oppo'),report='/tmp/clipios-report.txt';
const simctl=(args,env={})=>spawnSync('xcrun',['simctl',...args],{encoding:'utf8',env:{...process.env,...env}});
const launch=(extra={})=>{const env={SIMCTL_CHILD_CLIP_REPORT:report};for(const k in extra)env['SIMCTL_CHILD_'+k]=extra[k];simctl(['launch','--terminate-running-process',udid,APP],env);};
const quit=()=>simctl(['terminate',udid,APP]);
let state={};
// The relay runs in child processes (workerd): pausing only the outer one would leave it answering.
const family=pid=>[pid,...(spawnSync('pgrep',['-P',String(pid)],{encoding:'utf8'}).stdout.split('\n').filter(Boolean).flatMap(p=>family(Number(p))))];
const pause=on=>{for(const pid of family(child.pid))try{process.kill(pid,on?'SIGSTOP':'SIGCONT');}catch{}};
async function look(){let raw='';try{raw=await readFile(report,'utf8');}catch{}state={pins:[],clips:[]};for(const l of raw.split('\n')){const i=l.indexOf('=');const k=l.slice(0,i),v=l.slice(i+1);if(k==='pin')state.pins.push(v);else if(k==='clip')state.clips.push(v);else state[k]=v;}return state;}
async function sees(test,timeout=15000){const s=Date.now();for(;;){if(test(await look()))return Date.now()-s;if(Date.now()-s>timeout)return -1;await sleep(100);}}
async function cleanup(){
 for(const s of sockets)s.terminate();
 if(child){pause(false);child.kill('SIGTERM');await Promise.race([new Promise(r=>child.once('exit',r)),sleep(3000)]);}
 if(stateDir)await rm(stateDir,{recursive:true,force:true,maxRetries:10,retryDelay:300}).catch(()=>{});
}
async function image(origin,clock,kind='copy',label){
 const fixture=JSON.parse(await readFile(join(root,'test-fixtures/image-wire.json'),'utf8')),png=Buffer.from(fixture.png,'base64url');
 const info={blob:randomUUID(),mime:'image/png',size:png.length,sha256:createHash('sha256').update(png).digest('hex'),width:fixture.image.width,height:fixture.image.height};
 const sealed=seal(png,`clipboard-image-v1|${group}|${info.blob}`);
 await request('/v1/images/'+info.blob,'PUT',new Uint8Array(Buffer.concat([sealed.nonce,sealed.data])),origin,{'Content-Type':'application/octet-stream'});
 await post(origin,envelope(origin,{kind,clock,image:info,label}));return info;
}
const dec=e=>{const d=Buffer.from(e.data,'base64url'),c=createDecipheriv('aes-256-gcm',key,Buffer.from(e.nonce,'base64url'));c.setAAD(Buffer.from([e.v,e.group,e.id,e.origin,e.clip,e.kind,e.clock].join('|')+(e.v===2||e.v===3?'|'+e.blob:'')));c.setAuthTag(d.subarray(-16));return JSON.parse(Buffer.concat([c.update(d.subarray(0,-16)),c.final()]));};
try {
 // Start a private local relay.
 const server=net.createServer();await new Promise(r=>server.listen(0,'127.0.0.1',r));const port=server.address().port;await new Promise(r=>server.close(r));base='http://127.0.0.1:'+port;
 setup=randomBytes(32).toString('base64url');group=randomUUID();key=randomBytes(32);
 stateDir=await mkdtemp(join(tmpdir(),'clipwin-relay-'));
 const config=JSON.parse(await readFile(join(relayDir,'wrangler.jsonc'),'utf8'));config.main=join(relayDir,'src/worker.js');if(config.assets)config.assets.directory=join(relayDir,'web');
 await writeFile(stateDir+'/wrangler.json',JSON.stringify(config));await writeFile(stateDir+'/.dev.vars','SETUP_SECRET='+setup+'\n',{mode:0o600});
 child=spawn(process.execPath,[wranglerBin,'dev','--config',stateDir+'/wrangler.json','--port',String(port),'--persist-to',stateDir+'/data'],{cwd:relayDir,stdio:['ignore','pipe','pipe'],env:{...process.env,WRANGLER_SEND_METRICS:'false'}});
 child.stdout.on('data',b=>workerLog+=b);child.stderr.on('data',b=>workerLog+=b);
 let up=false;for(let i=0;i<150&&!up;i++){try{up=(await fetch(base+'/health')).ok;}catch{}if(!up)await sleep(200);}
 if(!up)throw new Error('local relay did not start: '+workerLog.replaceAll(setup,'[redacted]').slice(-2000));


 const created=await request('/v1/create','POST',{...pixel,group},pixel,{Authorization:'Bearer '+setup});
 const {inv:oi}=await invite(pixel);await request('/v1/join','POST',{...oppo,group,invite:oi.invite},oppo,{Authorization:'Invite '+oi.secret});
 const seen=[];const ws=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after=0&images=1&order=1',{headers:headers(pixel)});sockets.push(ws);
 ws.on('message',d=>{const m=JSON.parse(d.toString());if(m.type==='event')seen.push({...m.envelope,live:m.live,body:dec(m.envelope)});});
 await new Promise((r,j)=>{ws.once('open',r);ws.once('error',j);});
 // The group before the iPhone: 21 named pins in an order of their own, and one picture pin.
 let clock=0;const ids=[];
 for(let i=1;i<=21;i++){const id=randomUUID();ids.push(id);await post(pixel,envelope(pixel,{kind:'pin',clip:id,clock:++clock,text:i===3?'https://developer.apple.com/documentation/uikit/uipasteboard':i===4?'#7c5cff':i===5?'git log --oneline -5':`pinned text ${i}`,label:i%2?`Name ${i}`:undefined}));}
 const pic=await image(pixel,++clock,'pin','Passport photo');
 const order=[ids[20],...ids.slice(0,20)];await post(pixel,orderEnvelope(pixel,order,++clock));

 // Scenario 1: the first opening shows every pin, names, order, picture.
 const put=simctl(['install',udid,appPath]);if(put.status!==0)throw new Error('install '+put.stderr);
 await rm(report,{force:true});const {code}=await invite(pixel);launch({CLIP_PAIR:code});
 let ms=await sees(s=>s.connected==='true'&&s.pins.length===22,40000);
 result(ms>=0&&state.pins[0]==='Passport photo|'&&state.pins[1]==='Name 21|pinned text 21'&&state.pins[2]==='Name 1|pinned text 1'&&state.pins[21]==='|pinned text 20','S1 first opening: all 22 pins, names, shared order',`${state.pins.length} pins, ${ms} ms, group ${state.group}, first "${state.pins[0]}", second "${state.pins[1]}"`);
 // Arriving while open.
 await post(pixel,envelope(pixel,{text:'while open',clock:++clock}));
 ms=await sees(s=>s.clips.includes('Pixel|while open|'));result(ms>=0,'arrives while the app is open',ms+' ms');

 // Scenario 2: pinned on the Pixel while the iPhone is closed, seen on opening, on top.
 quit();await sleep(500);const newPin=randomUUID();await post(pixel,envelope(pixel,{kind:'pin',clip:newPin,clock:++clock,text:'pinned at 10:06',label:'New one'}));await post(pixel,orderEnvelope(pixel,[newPin,...order],++clock));
 await rm(report,{force:true});const t=Date.now();launch();ms=await sees(s=>s.pins.includes('New one|pinned at 10:06'));
 result(ms>=0&&state.pins.indexOf('New one|pinned at 10:06')<=1,'S2 pinned while closed, there on opening',`${Date.now()-t} ms after launch, place ${state.pins.indexOf('New one|pinned at 10:06')+1} (the picture pin is not named in the order, so it leads)`);

 // Scenario 3: pinned on the iPhone, seen by the Pixel.
 quit();await sleep(300);launch({CLIP_PIN:'pinned on the iPhone'});
 const got=await until(()=>seen.some(e=>e.kind==='pin'&&e.body.text==='pinned on the iPhone'),20000);
 result(got,'S3 pinned on the iPhone reaches the Pixel');
 await sleep(1500);const orderEvent=seen.filter(e=>e.kind==='order').at(-1),pinEvent=seen.find(e=>e.kind==='pin'&&e.body.text==='pinned on the iPhone');
 result(orderEvent&&pinEvent&&orderEvent.body.order[0]===pinEvent.clip,'S3 the new pin is on top of the shared order');
 result(seen.some(e=>e.kind==='copy'&&e.body.text==='pinned on the iPhone'&&e.live===true),'a fresh iPhone copy goes out live (ready to paste on Android)');

 // Scenario 4: ten copies on two phones while closed, then opened later.
 quit();await sleep(300);clock+=50;const ten=[];for(let i=1;i<=10;i++){const d=i%2?pixel:oppo;ten.push(`${d.name}|monday ${i}|`);await post(d,envelope(d,{text:`monday ${i}`,clock:++clock}));}
 const monday=await image(oppo,++clock);
 await sleep(3000);await rm(report,{force:true});launch();
 ms=await sees(s=>ten.every(x=>s.clips.includes(x)));
 const firstTen=state.clips.filter(c=>c.includes('monday'));
 result(ms>=0&&firstTen.length===10,'S4 ten copies while closed, each once',`${firstTen.length} of 10 in ${ms} ms`);
 ms=await sees(s=>s.clips.some(c=>c.startsWith('Oppo||')));result(ms>=0,'S4 and a picture copied while closed',state.clips.find(c=>c.startsWith('Oppo||'))??'missing');
 // Opened again: nothing doubles.
 quit();await sleep(300);await rm(report,{force:true});launch();await sees(s=>s.connected==='true');await sleep(1000);await look();
 result(state.clips.filter(c=>c.includes('monday')).length===10&&new Set(state.pins).size===state.pins.length,'opened again: no duplicates');
 // Deleted on every device (from the website) while the iPhone was closed: gone on opening, still gone after a restart;
 // the rest of history and the pins stay (review 2026-12-09).
 quit();await sleep(300);
 const doomed=ten.find(x=>x.startsWith('Pixel|monday 1|')),doomedClip=seen.find(e=>e.kind==='copy'&&e.body.text==='monday 1')?.clip;
 const dz={v:5,group,id:randomUUID(),origin:mac.id,clip:doomedClip,kind:'delete',clock:++clock};
 const dzs=seal(JSON.stringify({text:'monday 1',name:'Chrome'}),[dz.v,dz.group,dz.id,dz.origin,dz.clip,dz.kind,dz.clock].join('|'));
 const {inv:mi}=await invite(pixel);const mj=await request('/v1/join','POST',{...mac,group,invite:mi.invite},mac,{Authorization:'Invite '+mi.secret});
 await post(mac,{...dz,nonce:dzs.nonce.toString('base64url'),data:dzs.data.toString('base64url')},true);
 await rm(report,{force:true});launch();
 ms=await sees(s=>s.connected==='true'&&!s.clips.includes(doomed));
 result(mj.status===201&&!!doomedClip&&ms>=0&&state.clips.filter(c=>c.includes('monday')).length===9&&state.pins.length>=21,'a clip deleted from the website while closed is gone on opening, the rest stays',`${ms} ms, ${state.clips.filter(c=>c.includes('monday')).length} mondays`);
 quit();await sleep(300);await rm(report,{force:true});launch();await sees(s=>s.connected==='true');await sleep(1000);await look();
 result(!state.clips.includes(doomed)&&state.clips.filter(c=>c.includes('monday')).length===9,'and still gone after a restart');

 // Offline: pinned with the relay really unreachable, app killed, sent once on the next opening. Three times over.
 for(let n=1;n<=3;n++){
  const text='pinned offline'+(n>1?' '+n:'');
  quit();await sleep(300);pause(true);await rm(report,{force:true});launch({CLIP_PIN:text});
  ms=await sees(s=>s.pins.some(p=>p==='|'+text)&&Number(s.outbox)>=2);const queued=state.outbox;
  const early=seen.some(e=>e.body.text===text);quit();await sleep(300);pause(false);await sleep(1500);
  launch();const later=await until(()=>seen.some(e=>e.kind==='pin'&&e.body.text===text),40000);await sleep(2500);
  result(ms>=0&&!early&&later&&seen.filter(e=>e.kind==='pin'&&e.body.text===text).length===1,`offline pin survives a kill and goes out exactly once (${n} of 3)`,`${queued} queued`);
 }
 // The relay away and back while open.
 const s0=await sees(s=>s.connected==='true',30000);pause(true);await sleep(1500);pause(false);clock+=50;await post(pixel,envelope(pixel,{text:'after a pause',clock:++clock}));
 ms=await sees(s=>s.clips.includes('Pixel|after a pause|'),60000);result(s0>=0&&ms>=0,'connection stalls and recovers while open',ms+' ms');
 // Unpin and rename from the Pixel.
 await post(pixel,envelope(pixel,{kind:'unpin',clip:newPin,clock:++clock,text:'pinned at 10:06'}));await post(pixel,envelope(pixel,{kind:'pin',clip:ids[0],clock:++clock,text:'pinned text 1',label:'Renamed'}));
 ms=await sees(s=>!s.pins.some(p=>p.endsWith('pinned at 10:06'))&&s.pins.includes('Renamed|pinned text 1'));result(ms>=0,'unpin and rename on the Pixel show on the iPhone',ms+' ms');
 const reuse=await request('/v1/join','POST',{...device('x'),group,invite:oi.invite},pixel,{Authorization:'Invite '+oi.secret});result(reuse.status===409,'a used code is refused by the relay',String(reuse.body.error));
 if(keep){console.log('RELAY '+base);await writeFile('/tmp/clipios-relay.json',JSON.stringify({base,group,key:key.toString('base64url'),pixel}),{mode:0o600});await new Promise(r=>{process.on('SIGTERM',r);process.on('SIGINT',r);setTimeout(r,45*60_000);});await rm('/tmp/clipios-relay.json',{force:true});}
} catch(e) {failed++;console.error(e.stack);} finally {await cleanup();}
console.log(failed?`${failed} FAILED`:'ALL PASSED');process.exit(failed?1:0);

// Live end-to-end check of the Windows core against a local relay. This script plays the phone
// (and a Mac); the .NET test harness joins as "Windows test" and reports what it sees.
// Run from the repo root: node windows/e2e/relay-e2e.mjs
import {createRequire} from 'node:module';
import {randomUUID,randomBytes,createCipheriv,createHash} from 'node:crypto';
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

let child,win,base,stateDir,setup,group,key,workerLog='',failed=0;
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

let latest=null;const lines=[];
async function cleanup(){
 for(const s of sockets)s.terminate();
 if(win&&win.exitCode===null){try{win.stdin.write('quit\n');}catch{}await Promise.race([new Promise(r=>win.once('exit',r)),sleep(3000)]);if(win.exitCode===null)win.kill();}
 if(child){child.kill('SIGTERM');await Promise.race([new Promise(r=>child.once('exit',r)),sleep(3000)]);}
 // On Windows the relay's child processes can hold its files for a moment after it exits: retry,
 // and never let cleanup turn a passing run into a failure (the folder holds no secret once .dev.vars is gone).
 if(stateDir){
  try{await rm(stateDir+'/.dev.vars',{force:true,maxRetries:10,retryDelay:300});}catch(e){console.log('WARN could not remove the setup file: '+e.code);}
  try{await rm(stateDir,{recursive:true,force:true,maxRetries:10,retryDelay:300});}catch(e){console.log('WARN temporary relay folder left behind: '+e.code);}
 }
}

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

 // 1. Pixel creates the group and copies something before Windows joins.
 const created=await request('/v1/create','POST',{...pixel,group},pixel,{Authorization:'Bearer '+setup});
 const historyText='copied before Windows joined';
 const historySeq=await post(pixel,envelope(pixel,{text:historyText,clock:1}),true);
 result(created.status===201&&historySeq>0,'1 group created and a history copy posted');

 // Pixel listens to everything the relay broadcasts.
 const seen=[];const ws=new WebSocket(base.replace('http:','ws:')+'/v1/socket?after=0&images=1',{headers:headers(pixel)});sockets.push(ws);
 ws.on('message',d=>{const m=JSON.parse(d.toString());if(m.type==='event')seen.push(m.envelope);if(m.type==='batch')for(const r of m.events)seen.push(r.envelope);});
 await new Promise((r,j)=>{ws.once('open',r);ws.once('error',j);});

 // 2. Invitation for Windows, in a private file.
 const {code}=await invite(pixel);
 const inviteFile=join(stateDir,'invite.txt');await writeFile(inviteFile,code,{mode:0o600});
 result(true,'2 invitation written to a private file');

 // 3. Windows joins.
 const build=spawnSync('dotnet',['build',join(root,'windows/Clipboard.Windows.Tests'),'-c','Release','-v','q','-nologo'],{encoding:'utf8'});
 if(build.status!==0)throw new Error('dotnet build failed:\n'+build.stdout.slice(-3000)+build.stderr.slice(-2000));
 win=spawn('dotnet',[join(root,'windows/Clipboard.Windows.Tests/bin/Release/net8.0/Clipboard.Windows.Tests.dll'),'e2e',base,inviteFile],{stdio:['pipe','pipe','pipe'],env:{...process.env,DOTNET_ROLL_FORWARD:'Major'}});
 let buf='',errLog='';
 win.stdout.on('data',d=>{buf+=d;let i;while((i=buf.indexOf('\n'))>=0){const line=buf.slice(0,i).trim();buf=buf.slice(i+1);if(!line)continue;try{latest=JSON.parse(line);lines.push(latest);}catch{errLog+=line+'\n';}}});
 win.stderr.on('data',d=>errLog+=d);
 const joined=await until(()=>latest?.connected===true,30000);
 const winId=latest?.id;
 result(joined&&!!winId,'3 Windows joined and connected',joined?`status "${latest.status}"`:`last status "${latest?.status}", notice "${latest?.notice}" ${errLog.slice(-500)}`);
 const hist=latest?.clips?.find(c=>c.Text===historyText);
 result(!!hist&&latest.clipboardText!==historyText&&latest.writes===0,'3b history copy saved but not put on the clipboard',`in history: ${!!hist}, clipboard "${latest?.clipboardText}", writes ${latest?.writes}`);

 // 4. Live text copy. Pairing starts the same 1.5 s guard a local copy does (as on the Mac), so the
 // phone copies a moment later, as a person would.
 await sleep(2000);
 const liveText='live from Pixel '+randomBytes(3).toString('hex');
 const liveClip=randomUUID();
 await post(pixel,envelope(pixel,{text:liveText,clock:2,clip:liveClip}),true);
 const gotText=await until(()=>latest?.clipboardText===liveText,8000);
 const textClip=latest?.clips?.find(c=>c.Text===liveText);
 result(gotText&&textClip?.Source==='Pixel'&&textClip.Local===false,'4 live text copy landed on the Windows clipboard',`clipboard "${latest?.clipboardText}", source ${textClip?.Source}`);

 // 5. Live image copy.
 const fixture=JSON.parse(await readFile(join(root,'test-fixtures/image-wire.json'),'utf8'));
 const png=Buffer.from(fixture.png,'base64url');
 const image={blob:randomUUID(),mime:'image/png',size:png.length,sha256:createHash('sha256').update(png).digest('hex'),width:fixture.image.width,height:fixture.image.height};
 const sealed=seal(png,`clipboard-image-v1|${group}|${image.blob}`);
 const put=await request('/v1/images/'+image.blob,'PUT',new Uint8Array(Buffer.concat([sealed.nonce,sealed.data])),pixel,{'Content-Type':'application/octet-stream'});
 await post(pixel,envelope(pixel,{clock:3,image}),true);
 const gotImage=await until(()=>latest?.clipboardImage===image.sha256,10000);
 const imageClip=latest?.clips?.find(c=>c.image===image.sha256);
 result(put.status===201&&gotImage&&imageClip?.file===true,'5 live image copy landed on the Windows clipboard',`upload ${put.status}, clipboard image ${latest?.clipboardImage===image.sha256}, file ${imageClip?.file}`);

 // 6. A named pin from a second device, then its name removed.
 const {inv:macInv}=await invite(pixel);
 const macJoin=await request('/v1/join','POST',{...mac,group,invite:macInv.invite},mac,{Authorization:'Invite '+macInv.secret});
 const pinClip=randomUUID(),pinText='./gradlew :app:assembleDebug';
 await post(mac,envelope(mac,{kind:'pin',clip:pinClip,clock:4,text:pinText,label:'Standup'}),false);
 const pinned=await until(()=>latest?.clips?.some(c=>c.Text===pinText&&c.Pinned&&c.SharedPinned&&c.Label==='Standup'),8000);
 result(macJoin.status===201&&pinned,'6 named pin from Mac arrived pinned as "Standup"');
 await post(mac,envelope(mac,{kind:'pin',clip:pinClip,clock:5,text:pinText,label:''}),false);
 const renamed=await until(()=>latest?.clips?.some(c=>c.Text===pinText&&c.SharedPinned&&c.Label===null),8000);
 result(renamed,'6b newer pin with an empty name removed the name');

 // 6c. The group's pin order arrives and arranges the PINNED list (new pins first sit on top, newest first).
 const p1=randomUUID(),p2=randomUUID();
 await post(pixel,envelope(pixel,{kind:'pin',clip:p1,clock:6,text:'order one'}),false);
 await post(pixel,envelope(pixel,{kind:'pin',clip:p2,clock:7,text:'order two'}),false);
 await until(()=>latest?.pinOrder?.length===3,8000);
 const before=latest?.pinOrder?.join(' | ');
 await post(pixel,orderEnvelope(pixel,[p1,pinClip,p2],8),true);
 const ordered=await until(()=>latest?.pinOrder?.join(' | ')===['order one',pinText,'order two'].join(' | '),8000);
 result(before===['order two','order one',pinText].join(' | ')&&ordered,"6c the group's pin order arranges the PINNED list",`before: ${before}; after: ${latest?.pinOrder?.join(' | ')}`);

 // 7. A copy made on Windows never leaves it.
 win.stdin.write('local office secret\n');
 await sleep(4000);
 const local=latest?.clips?.find(c=>c.Text==='office secret');
 const fromWindows=seen.filter(e=>e.origin===winId);
 result(!!local&&local.Local===true,'7a local copy kept in Windows history, marked local');
 result(fromWindows.length===0,'7b relay broadcast nothing from the Windows device',`${fromWindows.length} events from Windows, ${seen.length} seen in total`);
 const allowed=[/^POST \/v1\/join$/,/^GET \/v1\/devices$/,/^SOCKET \/v1\/socket$/,/^GET \/v1\/images\/[0-9a-f-]{36}$/,/^POST \/v1\/ack$/];
 const requests=latest?.requests??[];
 const bad=requests.filter(r=>!allowed.some(p=>p.test(r)));
 result(requests.length>0&&bad.length===0,'7c Windows made only receive requests',bad.length?'unexpected: '+bad.join(', '):[...new Set(requests)].join(', '));
 const devices=await request('/v1/devices','GET',undefined,pixel);
 const winRow=devices.body.devices?.find(d=>d.id===winId);
 result(!!winRow&&winRow.cursor>0,'7d relay shows the Windows device acknowledging',`cursor ${winRow?.cursor}, name "${winRow?.name}"`);

 // 7e. A clip deleted on every device (from the website, version 5) leaves Windows history too; its own copies stay.
 const d={v:5,group,id:randomUUID(),origin:mac.id,clip:liveClip,kind:'delete',clock:30};
 const sealedDel=seal(JSON.stringify({text:liveText,name:'Chrome'}),[d.v,d.group,d.id,d.origin,d.clip,d.kind,d.clock].join('|'));
 await post(mac,{...d,nonce:sealedDel.nonce.toString("base64url"),data:sealedDel.data.toString("base64url")},true);
 const deleted=await until(()=>latest?.clips&&!latest.clips.some(c=>c.Text===liveText),8000);
 result(deleted&&latest.clips.some(c=>c.Text==='office secret'),'7e a website deletion leaves Windows history, other clips stay',`still there: ${latest?.clips?.some(c=>c.Text===liveText)}`);

 // 8. Quit.
 win.stdin.write('quit\n');
 const exited=await Promise.race([new Promise(r=>win.once('exit',c=>r(c))),sleep(5000).then(()=>'timeout')]);
 result(exited===0,'8 Windows harness quit cleanly',`exit ${exited}`);
} catch(error) {
 result(false,'run',String(error.message??error).replaceAll(setup??'\0','[redacted]'));
} finally {
 await cleanup();
}
console.log(failed?`${failed} step(s) failed`:'All steps passed');
process.exit(failed?1:0);

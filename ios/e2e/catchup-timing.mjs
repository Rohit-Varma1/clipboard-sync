// Times the iPhone app catching up after days closed, in a simulator against a local relay behind a proxy that adds
// real-world delay (a round trip on every request and a download speed for pictures).
// node ios/e2e/catchup-timing.mjs <fresh-simulator-udid> <Debug Clipboard.app> <folder of JPEGs> [texts] [pictures]
// Prints: time from launch to the newest copy being in history, to every text, and to every picture saved.
import {createRequire} from 'node:module';
import {randomUUID,randomBytes,createCipheriv,createHash} from 'node:crypto';
import {readFile,writeFile,mkdtemp,rm,readdir} from 'node:fs/promises';
import {resolve,dirname,join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawn,spawnSync} from 'node:child_process';
import {tmpdir} from 'node:os';
import net from 'node:net';
import http from 'node:http';

const root=resolve(dirname(fileURLToPath(import.meta.url)),'../..');
const relayDir=join(root,'relay');
const require=createRequire(join(relayDir,'package.json'));
const wranglerBin=join(relayDir,'node_modules/wrangler/bin/wrangler.js');
const [udid,appPath,imageDir]=process.argv.slice(2);
const TEXTS=Number(process.argv[5]||300),PICTURES=Number(process.argv[6]||30),OLD=450;
const RTT=Number(process.env.RTT||80),BYTES_PER_MS=Number(process.env.SPEED||3000); // 80 ms, about 24 Mbit/s
const APP='com.rohitvarma.clipboard',report='/tmp/clipios-timing.txt';
let child,relay,base,stateDir,setup,group,key,proxy,resets=0;
const device=name=>({id:randomUUID(),token:randomBytes(32).toString('base64url'),name});
const pixel=device('Pixel'),oppo=device('Oppo');
const headers=d=>({'Content-Type':'application/json','Authorization':'Bearer '+d.token,'X-Device':d.id,'X-Group':group});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
async function request(path,method='GET',data,auth=pixel,extra={}) {
 // The local relay sometimes resets a reused connection; a repeated event is recognised by the relay, not doubled.
 let response;for(let tries=1;;tries++){try{response=await fetch(relay+path,{method,headers:{...headers(auth),...extra},body:data===undefined?undefined:(data instanceof Uint8Array?data:JSON.stringify(data))});break;}catch(e){if(tries>=4)throw e;resets++;await sleep(300*tries);}}
 const raw=await response.text();let body;try{body=JSON.parse(raw);}catch{body=raw;}return {status:response.status,body};
}
function seal(plain,aad){const nonce=randomBytes(12),c=createCipheriv('aes-256-gcm',key,nonce);c.setAAD(Buffer.from(aad));return {nonce,data:Buffer.concat([c.update(plain),c.final(),c.getAuthTag()])};}
function envelope(origin,{kind='copy',clip=randomUUID(),clock=1,text='',label,image}={}) {
 const e={v:image?2:1,group,id:randomUUID(),origin:origin.id,clip,kind,clock};if(image)e.blob=image.blob;
 const aad=[e.v,e.group,e.id,e.origin,e.clip,e.kind,e.clock].join('|')+(e.v===2?'|'+e.blob:'');
 const payload={text,name:origin.name};if(image)payload.image=image;if(label!==undefined)payload.label=label;
 const {nonce,data}=seal(JSON.stringify(payload),aad);return {...e,nonce:nonce.toString('base64url'),data:data.toString('base64url')};
}
async function post(origin,e){const r=await request('/v1/events','POST',{envelope:e,live:false},origin);if(r.status!==201)throw new Error('event '+r.status+' '+JSON.stringify(r.body));}
async function picture(origin,clock,file){
 const bytes=await readFile(file),size=spawnSync('sips',['-g','pixelWidth','-g','pixelHeight',file],{encoding:'utf8'}).stdout;
 const info={blob:randomUUID(),mime:'image/jpeg',size:bytes.length,sha256:createHash('sha256').update(bytes).digest('hex'),width:Number(/pixelWidth: (\d+)/.exec(size)[1]),height:Number(/pixelHeight: (\d+)/.exec(size)[1])};
 const s=seal(bytes,`clipboard-image-v1|${group}|${info.blob}`);
 const r=await request('/v1/images/'+info.blob,'PUT',new Uint8Array(Buffer.concat([s.nonce,s.data])),origin,{'Content-Type':'application/octet-stream'});
 if(r.status>=300)throw new Error('image '+r.status);
 await post(origin,envelope(origin,{clock,image:info}));
}
const simctl=args=>spawnSync('xcrun',['simctl',...args],{encoding:'utf8',env:{...process.env,SIMCTL_CHILD_CLIP_REPORT:report,...(args.env||{})}});
const launch=(extra={})=>{const env={SIMCTL_CHILD_CLIP_REPORT:report};for(const k in extra)env['SIMCTL_CHILD_'+k]=extra[k];spawnSync('xcrun',['simctl','launch','--terminate-running-process',udid,APP],{env:{...process.env,...env}});};
let state={};
async function look(){let raw='';try{raw=await readFile(report,'utf8');}catch{}state={clips:[],pins:[]};for(const l of raw.split('\n')){const i=l.indexOf('=');const k=l.slice(0,i),v=l.slice(i+1);if(k==='clip')state.clips.push(v);else if(k==='pin')state.pins.push(v);else state[k]=v;}return state;}
async function sees(test,start,timeout=240000){for(;;){await look();if(test(state))return Date.now()-start;if(Date.now()-start>timeout)return -1;await sleep(50);}}
// The proxy: every request waits one round trip; picture downloads also stream at BYTES_PER_MS. Sockets pass through.
function startProxy(target){
 const t=new URL(target);let line=0; // One shared line: parallel downloads split its speed.
 const server=http.createServer((req,res)=>{
  setTimeout(()=>{
   const up=http.request({host:t.hostname,port:t.port,path:req.url,method:req.method,headers:req.headers},r=>{
    if(process.env.PROXYLOG&&req.url.startsWith('/v1/images/'))console.log('proxy',Date.now()%1000000,req.method,req.url.slice(11,19),r.statusCode);res.writeHead(r.statusCode,r.headers);
    if(!(req.method==='GET'&&req.url.startsWith('/v1/images/'))){r.pipe(res);return;}
    r.on('data',chunk=>{r.pause();const now=Date.now();line=Math.max(line,now)+chunk.length/BYTES_PER_MS;setTimeout(()=>{res.write(chunk);r.resume();},line-now);});r.on('end',()=>setTimeout(()=>{res.end();if(process.env.PROXYLOG)console.log('proxy end',Date.now()%1000000,req.url.slice(11,19));},Math.max(0,line-Date.now())));res.on('close',()=>{if(process.env.PROXYLOG&&!res.writableFinished)console.log('proxy aborted',Date.now()%1000000,req.url.slice(11,19));});
   });up.on('error',e=>{if(process.env.PROXYLOG)console.log('proxy error',req.method,req.url,e.message);res.destroy();});req.pipe(up);
  },RTT);
 });
 server.on('upgrade',(req,socket,head)=>{
  setTimeout(()=>{const up=net.connect(Number(t.port),t.hostname,()=>{
   up.write(`${req.method} ${req.url} HTTP/1.1\r\n`+Object.entries(req.headers).map(([k,v])=>`${k}: ${v}`).join('\r\n')+'\r\n\r\n');up.write(head);
   up.pipe(socket);socket.pipe(up);});up.on('error',()=>socket.destroy());socket.on('error',()=>up.destroy());},RTT);
 });
 return server;
}
async function freePort(){const s=net.createServer();await new Promise(r=>s.listen(0,'127.0.0.1',r));const p=s.address().port;await new Promise(r=>s.close(r));return p;}
try {
 const port=await freePort();relay='http://127.0.0.1:'+port;
 setup=randomBytes(32).toString('base64url');group=randomUUID();key=randomBytes(32);
 stateDir=await mkdtemp(join(tmpdir(),'cliptiming-relay-'));
 const config=JSON.parse(await readFile(join(relayDir,'wrangler.jsonc'),'utf8'));config.main=join(relayDir,'src/worker.js');if(config.assets)config.assets.directory=join(relayDir,'web');
 await writeFile(stateDir+'/wrangler.json',JSON.stringify(config));await writeFile(stateDir+'/.dev.vars','SETUP_SECRET='+setup+'\n',{mode:0o600});
 child=spawn(process.execPath,[wranglerBin,'dev','--config',stateDir+'/wrangler.json','--port',String(port),'--persist-to',stateDir+'/data'],{cwd:relayDir,stdio:'ignore',env:{...process.env,WRANGLER_SEND_METRICS:'false'}});
 let up=false;for(let i=0;i<150&&!up;i++){try{up=(await fetch(relay+'/health')).ok;}catch{}if(!up)await sleep(200);}
 if(!up)throw new Error('relay did not start');
 const pport=await freePort();proxy=startProxy(relay);await new Promise(r=>proxy.listen(pport,'127.0.0.1',r));base='http://127.0.0.1:'+pport;
 await request('/v1/create','POST',{...pixel,group},pixel,{Authorization:'Bearer '+setup});
 const inv=async()=>{const id=randomUUID(),secret=randomBytes(32).toString('base64url');const r=await request('/v1/invite','POST',{id,token:secret});return {id,secret,expires:r.body.expires};};
 const oi=await inv();await request('/v1/join','POST',{...oppo,group,invite:oi.id},oppo,{Authorization:'Invite '+oi.secret});
 let clock=0;
 for(let i=1;i<=15;i++)await post(pixel,envelope(pixel,{kind:'pin',clock:++clock,text:`pinned ${i}`,label:i%3?undefined:`Pin ${i}`}));
 // Weeks of use before: the iPhone already holds a full history.
 for(let i=1;i<=OLD;i++)await post(i%4?pixel:oppo,envelope(i%4?pixel:oppo,{clock:++clock,text:`older copy ${i} `+'lorem ipsum '.repeat(i%7)}));
 spawnSync('xcrun',['simctl','uninstall',udid,APP]);spawnSync('xcrun',['simctl','keychain',udid,'reset']);if(simctl(['install',udid,appPath]).status!==0)throw new Error('install');
 const pi=await inv(),code='clipboard://pair#'+Buffer.from(JSON.stringify({v:1,url:base,group,key:key.toString('base64url'),invite:pi.id,secret:pi.secret,expires:pi.expires})).toString('base64url');
 await rm(report,{force:true});launch({CLIP_PAIR:code});
 const paired=await sees(s=>s.connected==='true'&&s.clips.length>=OLD,Date.now(),120000);
 if(paired<0)throw new Error('pairing failed: '+state.status);
 console.log(`paired, ${state.clips.length} clips and ${state.pins.length} pins in ${paired} ms`);
 await sleep(2000);spawnSync('xcrun',['simctl','terminate',udid,APP]);await sleep(800);
 // Four days closed: copies on two phones, pictures among them, the one Rohit wants last.
 const files=(await readdir(imageDir)).filter(f=>f.endsWith('.jpg')).slice(0,PICTURES);
 const every=Math.max(1,Math.floor(TEXTS/Math.max(1,files.length)));let p=0;
 for(let i=1;i<=TEXTS;i++){
  const d=i%5?pixel:oppo;await post(d,envelope(d,{clock:++clock,text:`day ${1+Math.floor(i*4/TEXTS)} copy ${i} `+'some words '.repeat(i%9)}));
  if(i%every===0&&p<files.length)await picture(i%2?pixel:oppo,++clock,join(imageDir,files[p++]));
 }
 while(p<files.length)await picture(pixel,++clock,join(imageDir,files[p++]));
 await post(pixel,envelope(pixel,{clock:++clock,text:'NEWEST from the Pixel'}));
 await sleep(1000);await rm(report,{force:true});
 const start=Date.now();launch();
 const newest=await sees(s=>s.clips.some(c=>c.startsWith('Pixel|NEWEST from the Pixel|')),start);
 const texts=await sees(s=>s.clips.filter(c=>c.includes('|day ')).length===TEXTS,start);
 const pics=await sees(s=>s.pictures===`${files.length}/${files.length}`,start);
 await look();
 const doubles=state.clips.length-new Set(state.clips).size;
 console.log(`RESULT texts=${TEXTS} pictures=${files.length} rtt=${RTT}ms speed=${BYTES_PER_MS}B/ms | newest ${newest} ms | all texts ${texts} ms | all pictures ${pics} ms | in history ${state.clips.length} | doubles ${doubles} | pictures ${state.pictures} gone ${state.gone} | status ${state.status} | relay resets retried ${resets}`);
} catch(e){console.error(e.stack,e.cause);process.exitCode=1;}
finally{spawnSync('xcrun',['simctl','terminate',udid,APP]);proxy?.close();if(child){child.kill('SIGTERM');await sleep(1500);}if(stateDir)await rm(stateDir,{recursive:true,force:true}).catch(()=>{});}

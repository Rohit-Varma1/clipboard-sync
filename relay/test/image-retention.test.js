import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {DatabaseSync} from 'node:sqlite';
import {randomUUID} from 'node:crypto';

// Run the actual retention methods against SQLite and an in-memory bucket. The HTTP suite
// separately exercises workerd/R2; this harness can move expiry and quota without waiting days.
const source=(await readFile(new URL('../src/worker.js',import.meta.url),'utf8'))
 .replace("import { DurableObject } from 'cloudflare:workers';",'class DurableObject { constructor(ctx,env){this.ctx=ctx;this.env=env;} }\nclass WebSocketRequestResponsePair {}');
const {ClipboardRoom}=await import('data:text/javascript;base64,'+Buffer.from(source).toString('base64'));
function fixture(){
 const db=new DatabaseSync(':memory:'),objects=new Map(),deleted=[],group=randomUUID();let alarm=null;
 const sql={exec(query,...args){const rows=db.prepare(query).all(...args);return {toArray:()=>rows};}};
 const ctx={storage:{sql,getAlarm:async()=>alarm,setAlarm:async value=>{alarm=value;},transactionSync:fn=>fn()},setWebSocketAutoResponse(){},getWebSockets:()=>[]};
 const env={IMAGES:{delete:async key=>{objects.delete(key);deleted.push(key);}}};
 const room=new ClipboardRoom(ctx,env);sql.exec('INSERT INTO meta VALUES (?,?)','group',group);
 function image({bytes=100,expires=Date.now()-1,ready=1,owner=group}={}){
  const id=randomUUID();sql.exec('INSERT INTO images VALUES (?,?,?,?,?,?)',id,owner,bytes,'digest',expires,ready);objects.set(owner+'/'+id,true);return id;
 }
 function pin(id,active=1){sql.exec('INSERT INTO pins VALUES (?,?,?,?,?,?)',id,JSON.stringify({blob:id}),1,'device',active,1);}
 return {db,room,sql,objects,deleted,group,image,pin,get alarm(){return alarm;}};
}
test('expired/orphaned ciphertext is deleted while shared image pins survive',async()=>{
 const f=fixture();try{
  const expired=f.image(),orphan=f.image({ready:0}),pinned=f.image(),fresh=f.image({expires:Date.now()+3600000});f.pin(pinned);
  await f.room.alarm();
  assert(!f.objects.has(f.group+'/'+expired));assert(!f.objects.has(f.group+'/'+orphan));
  assert(f.objects.has(f.group+'/'+pinned));assert(f.objects.has(f.group+'/'+fresh));assert(f.alarm>Date.now());
  f.sql.exec('UPDATE pins SET active=0 WHERE clip=?',pinned);await f.room.alarm();assert(!f.objects.has(f.group+'/'+pinned));
 }finally{f.db.close();}
});
test('storage budget evicts oldest unpinned bytes and never evicts shared pins',async()=>{
 const f=fixture();try{
  const pinned=f.image({bytes:512*1024*1024,expires:Date.now()+3600000});f.pin(pinned);
  assert.equal(await f.room.pruneImages(100),false);assert.equal(f.deleted.length,0);
  f.sql.exec('UPDATE pins SET active=0 WHERE clip=?',pinned);
  assert.equal(await f.room.pruneImages(100),true);assert.equal(f.deleted.length,1);
 }finally{f.db.close();}
});
test('reset cleanup removes the old group and interrupted deletion retries safely',async()=>{
 const f=fixture();try{
  const oldGroup=randomUUID(),old=f.image({owner:oldGroup,expires:Date.now()+3600000}),interrupted=f.image({ready:-1,expires:Date.now()+3600000});
  await f.room.alarm();assert(!f.objects.has(oldGroup+'/'+old));assert(!f.objects.has(f.group+'/'+interrupted));
  assert.equal(f.room.row('SELECT COUNT(*) AS count FROM images').count,0);
 }finally{f.db.close();}
});
test('recordings leave after three days, unfinished uploads after a day, and a reset group at once',async()=>{
 const f=fixture();try{
  const video=({expires,ready=1,owner=f.group,parts=2})=>{
   const id=randomUUID();f.sql.exec('INSERT INTO videos(id,group_id,origin,parts,expires,ready) VALUES (?,?,?,?,?,?)',id,owner,'device',parts,expires,ready);
   for(let p=0;p<parts;p++){f.sql.exec('INSERT INTO video_parts VALUES (?,?,?)',id,p,10);f.objects.set(`${owner}/videos/${id}/${p}`,true);}
   return id;
  };
  const expired=video({expires:Date.now()-1}),unfinished=video({expires:Date.now()-1,ready:0}),fresh=video({expires:Date.now()+3600000});
  const oldGroup=randomUUID(),reset=video({expires:Date.now()+3600000,owner:oldGroup});
  await f.room.alarm();
  for(const id of [expired,unfinished])for(let p=0;p<2;p++)assert(!f.objects.has(`${f.group}/videos/${id}/${p}`));
  assert(!f.objects.has(`${oldGroup}/videos/${reset}/0`));
  assert(f.objects.has(`${f.group}/videos/${fresh}/0`)&&f.objects.has(`${f.group}/videos/${fresh}/1`));
  assert.equal(f.room.row('SELECT COUNT(*) AS n FROM video_parts').n,2);assert(f.alarm>Date.now(),'cleanup stays scheduled while a recording waits');
 }finally{f.db.close();}
});

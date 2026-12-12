// Run against an isolated demo stack. Creates a dedicated room, a booking, an application and a work order.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {randomUUID} from 'node:crypto';
import {testSchedule} from './test-slots.mjs';

const env = Object.fromEntries(fs.readFileSync('.env','utf8').trim().split(/\r?\n/).map(line => {
  const i = line.indexOf('=');
  return [line.slice(0,i), line.slice(i+1)];
}));
const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
if (!/^http:\/\/(localhost|127\.0\.0\.1):\d+$/.test(base)) throw Error('Use a local demo stack');
const key = randomUUID().slice(0,8);
const {at} = testSchedule();
let checks = 0;
async function api(token,path,method='GET',body,status=200) {
  const res = await fetch(base+'/api/v1'+path,{
    method, headers:{'Content-Type':'application/json','Idempotency-Key':randomUUID(),
      ...(token ? {Authorization:'Bearer '+token} : {})},
    body:body===undefined ? undefined : JSON.stringify(body), signal:AbortSignal.timeout(16000)
  });
  const reply = await res.json();
  assert.equal(res.status,status,method+' '+path+' '+(reply.code??''));
  assert.ok(reply.requestId);
  checks++;
  return reply.data;
}
async function wait(read, ready, message) {
  for (let i=0; i<45; i++) {
    const value = await read();
    if (ready(value)) return value;
    await new Promise(resolve=>setTimeout(resolve,1000));
  }
  throw Error(message);
}
const login = username=>api(null,'/auth/login','POST',{username,password:env.DEMO_PASSWORD});
const manager = await login('manager');
const student = await login('student');
const tech = await login('technician');
const admin = (path,...args)=>api(manager.token,path,...args);
const user = (path,...args)=>api(student.token,path,...args);
const adminPath='/auth/admin';
const stats='/admin/reservation-statistics';
const roles=adminPath+'/roles';
await user(roles,'GET',undefined,403);
await user(stats,'GET',undefined,403);
assert.ok((await admin(adminPath+'/permissions')).includes('reservations:stats'));
const directory=await admin(adminPath+'/users');
assert.ok(directory.some(u=>u.id===student.user.id));
assert.doesNotMatch(JSON.stringify(directory),/email|password|token/i);
await admin(roles,'POST',{name:key,permissions:['identity:manage']},400);
const definition={name:'统计回归-'+key,permissions:['reservations:stats']};
const role=await admin(roles,'POST',definition);
const membership=adminPath+'/users/'+student.user.id+'/roles/'+role.id;
const resource=roles+'/'+role.id;
try {
  await admin(membership,'PUT');
  await admin(membership,'PUT');
  await admin(resource+'?version=1','DELETE',undefined,409);
  assert.ok((await user('/auth/me')).permissions.includes('reservations:stats'));
  await user(stats);
  await user('/admin/rooms','GET',undefined,403);
  const changed=await admin(resource,'PUT',{...definition,permissions:['workorders:repair'],version:1});
  assert.equal(changed.version,2);
  await admin(resource,'PUT',{...definition,version:1},409);
  await user(stats,'GET',undefined,403);
  assert.ok((await admin('/directory/maintenance-workers')).some(r=>r.id===student.user.id));
  await admin(resource,'PUT',{...definition,version:2});
  await user(stats);
} finally {
  await admin(membership,'DELETE');
  await admin(membership,'DELETE');
  const current=(await admin(roles)).find(r=>r.id===role.id);
  await admin(resource+'?version='+current.version,'DELETE');
}
await user(stats,'GET',undefined,403);
assert.ok(!(await admin('/directory/maintenance-workers')).some(r=>r.id===student.user.id));
assert.equal((await admin(adminPath+'/role-audit')).filter(e=>e.roleId===role.id).length,6);

const input={name:'公共层-'+key,building:'回归楼',departmentCode:'',openTime:'07:00:00',closeTime:'23:00:00',active:true};
const room=await admin('/admin/rooms','POST',input);
const seat=await admin('/admin/seats','POST',{roomId:room.id,code:'D-'+key,powerType:'RAIL',active:true});
await user('/rooms/'+room.id+'/check-in-code','GET',undefined,403);
await admin('/rooms/'+room.id+'/check-in-code');
const version=(await user('/rooms/'+room.id+'/availability')).availabilityVersion;
const app=await user('/room-applications','POST',{roomId:room.id,roomName:room.name,startAt:at(1),endAt:at(3),
  attendeeCount:12,purpose:'公共层联调',expectedAvailabilityVersion:version});
const application='/room-applications/'+app.id;
for (let i=0;i<2;i++) await admin(application+'/review','POST',{decision:'APPROVE',comment:'测试通过'});
await wait(()=>user(application),v=>v.state==='APPROVED','Approval failed');
const book=(s,e,status=200)=>user('/reservations','POST',{seatId:seat.id,startAt:at(s),endAt:at(e),purpose:'自习'},status);
await book(1,2,409);
const booking=await book(4,5);
const order=await user('/work-orders','POST',{roomId:room.id,title:'联调-'+key,description:'验证来源追溯'});
const work='/work-orders/'+order.id;
await admin(work+'/assign','POST',{repairerId:tech.user.id,repairerName:tech.user.displayName,repairerEmail:tech.user.email});
await api(tech.token,work+'/start','POST',{});
await wait(()=>user(work),v=>v.state==='REPAIRING','Work order not started');
await wait(()=>user(application),v=>v.state==='CANCELLED_MAINTENANCE','Application not cancelled');
assert.equal((await user('/reservations/'+booking.id)).status,'CANCELLED_MAINTENANCE');
const audit='/admin/audit-trails/';
const trail=audit+'WORK_ORDER/'+order.id;
await user(trail,'GET',undefined,403);
await user('/admin/notifications/failed','GET',undefined,403);
await admin('/admin/notifications/failed');
const result=await wait(()=>admin(trail),r=>r.events.filter(e=>e.action==='MAIL_SENT').length===2,
  'Missing notification delivery in timeline');
assert.deepEqual(result.sources,{M1:'OK',M2:'OK',M3:'OK'});
assert.deepEqual(result.missingIds,[]);
assert.equal(result.truncated,false);
assert.doesNotMatch(JSON.stringify(result),/email|password|token|@|用户姓名|消息正文/i);
assert.ok(result.events.every((e,i,a)=>!i||Date.parse(a[i-1].at)<=Date.parse(e.at)));
const callback=result.events.filter(e=>e.kind==='CALLBACK');
assert.equal(callback.length,2);
assert.equal(callback[0].reference,callback[1].reference);
assert.ok(result.events.some(e=>e.entityId===booking.id&&e.action==='MAINTENANCE_CANCELLED'));
assert.ok(result.events.some(e=>e.entityId===app.id&&e.action==='MAINTENANCE_CANCELLED'));
for (const path of ['RESERVATION/'+booking.id,'APPLICATION/'+app.id]) {
  const trace=await admin(audit+path);
  assert.ok(trace.events.some(e=>e.entityId===order.id&&e.action==='START'));
}
const unknown=await admin(audit+'WORK_ORDER/'+randomUUID());
assert.equal(unknown.sources.M3,'NO_RECORD');
const notice=result.events.find(e=>e.action==='INBOX_STORED');
const read='/notifications/'+notice.entityId+'/read';
await admin(read,'PUT',undefined,404);
await user(read,'PUT');
await user(read,'PUT');
assert.ok((await user('/notifications')).some(n=>n.id===notice.entityId&&n.isRead));
await admin('/admin/notifications/'+notice.entityId+'/retry','POST',{},409);
await api(tech.token,work+'/complete','POST',{});
await admin(work+'/accept','POST',{});
await wait(()=>user(work),v=>v.state==='CLOSED','Work order not closed');
assert.equal((await user(application)).state,'CANCELLED_MAINTENANCE');
assert.equal((await user('/rooms/'+room.id+'/availability')).effects.length,0);
await admin('/admin/rooms/'+room.id,'PUT',{...input,active:false});
assert.equal((await fetch(base+'/internal/v1/audit/applications',{method:'POST'})).status,404);
for (const actor of [student,tech,manager]) await api(actor.token,'/auth/logout','POST');
console.log('PASS: '+checks+' HTTP checks, role changes, room conflict, maintenance, inbox, audit correlations and redaction.');

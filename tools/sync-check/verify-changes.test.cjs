const {test} = require('node:test');
const assert = require('node:assert/strict');
const {tables,plan,verify,fields} = require('./verify-changes.cjs');
const snapshot = () => ({project:'demo',uid:'owner',rows:Object.fromEntries(tables.map(t => [t,{}]))});

test('zero reads for identical records, including 450 historical events',async () => {
  const before = snapshot();
  for(let n=0;n<450;n++) before.rows.audit_events['a'+n]={id:'a'+n};
  const changes=plan({before,after:structuredClone(before)});
  assert.equal((await verify(changes,assert.fail)).checked,0);
});
test('checks additions, edits and explicit deletions once each',async () => {
  const before=snapshot(),after=snapshot();
  before.rows.transactions.x={id:'x',amount:1};
  after.rows.transactions.x={id:'x',amount:2};
  before.rows.investments.old={id:'old'};
  after.rows.accounts.y={id:'y',balance:3};
  const changes=plan({before,after});
  const seen=new Set();
  const result=await verify(changes,async(t,id)=>{seen.add(t+'/'+id);return after.rows[t][id]});
  assert.equal(result.differences,0);
  assert.equal(seen.size,3);
  assert.equal((await verify(changes,async(t,id)=>before.rows[t][id])).differences,3);
});
test('quota failures stop immediately, even on a deletion',async () => {
  let reads=0;
  await assert.rejects(verify([{},{}],async()=>{reads++;throw Object.assign(Error(),{status:429})}));
  assert.equal(reads,1);
});
test('reject mixed ownership, missing input, unsafe values and excessive reads',async () => {
  const before=snapshot(),after=snapshot();
  assert.throws(()=>plan({before,after:{...after,uid:'other'}}));
  delete after.rows.debts;
  assert.throws(()=>plan({before,after}));
  assert.throws(()=>fields({x:{integerValue:'9223372036854775807'}}));
  await assert.rejects(verify(Array(51).fill({}),assert.fail),/limit/);
});

test('Room booleans compare by value without weakening amount checks', async () => {
  const changes = [{t:'debts',id:'a',next:{stopInterestAfterDue:0,amount:10}}];
  assert.equal((await verify(changes,async()=>({stopInterestAfterDue:false,amount:10}))).differences,0);
  assert.equal((await verify(changes,async()=>({stopInterestAfterDue:false,amount:11}))).differences,1);
});

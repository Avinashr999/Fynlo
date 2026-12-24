// Read-only audit helper. Never enumerate a collection or write the input to disk.
const { isDeepStrictEqual } = require('node:util');
const tables = ('accounts transactions borrowers payments debts debt_payments investments ' +
  'investment_valuations projects people audit_events monthly_closes recurring_transactions ' +
  'budgets goals net_worth_snapshots proof_attachments').split(' ');
const valid = x => typeof x === 'string' && /^[a-zA-Z0-9_.-]+$/.test(x) && x !== '.' && x !== '..';
const object = x => x && typeof x === 'object' && !Array.isArray(x);

function plan({before, after}) {
  if (!before || !after || !valid(before.uid) || before.uid !== after.uid ||
      !valid(before.project) || before.project !== after.project) throw Error('scope');
  const changes = [];
  for (const t of tables) {
    const a = before.rows[t], b = after.rows[t];
    if (!object(a) || !object(b)) throw Error('collection');
    for (const id of new Set([...Object.keys(a), ...Object.keys(b)])) {
      const prev = Object.hasOwn(a,id) ? a[id] : undefined;
      const next = Object.hasOwn(b,id) ? b[id] : undefined;
      if (!id || id === '.' || id === '..' || id.includes('/')) throw Error('id');
      for (const row of [prev,next]) {
        if (row !== undefined && (!object(row) || (row.id ?? row.date ?? row.category) !== id)) throw Error('row');
      }
      if (!isDeepStrictEqual(prev, next)) changes.push({t,id,next});
    }
  }
  return changes;
}

function decode(v) {
  if ('integerValue' in v) {
    const n = Number(v.integerValue);
    if (!Number.isSafeInteger(n)) throw Error('integer precision');
    return n;
  }
  if ('nullValue' in v) return null;
  for (const key of ['booleanValue','stringValue','doubleValue']) if (key in v) return v[key];
  if ('arrayValue' in v) return (v.arrayValue.values || []).map(decode);
  if ('mapValue' in v) return fields(v.mapValue.fields || {});
  throw Error('unsupported field');
}
const fields = data => Object.fromEntries(Object.entries(data).map(([k,v]) => [k,decode(v)]));

async function verify(changes, read) {
  if (changes.length > 50) throw Error('limit');
  let differences = 0;
  for (const {t,id,next} of changes) {
    const remote = await read(t,id);
    if (remote?.correctionCommit === id && t === 'audit_events') delete remote.correctionCommit;
    // Room represents Kotlin booleans as 0/1. Only normalize the known boolean columns.
    const flag = t === 'recurring_transactions' ? 'isActive' :
      ['borrowers','debts'].includes(t) ? 'stopInterestAfterDue' : null;
    if (flag && typeof remote?.[flag] === 'boolean' && [0,1].includes(next?.[flag])) {
      remote[flag] = Number(remote[flag]);
    }
    if (!isDeepStrictEqual(next,remote)) differences++;
  }
  return {scope:'locally changed records only', checked:changes.length, differences};
}

async function main(input) {
  const changes = plan(input);
  if (process.argv[2] !== '--online' || !changes.length) {
    console.log(JSON.stringify({planned:changes.length, onlineReads:0}));
    return;
  }
  if (changes.length > 50) throw Error('limit');
  const {project,uid} = input.after;
  if (project !== require('../../app/google-services.json').project_info.project_id) throw Error('scope');
  const auth = require('firebase-tools/lib/auth');
  const { Client } = require('firebase-tools/lib/apiv2');
  const opts = { project, nonInteractive:true };
  auth.setActiveAccount(opts,auth.getGlobalDefaultAccount());
  await require('firebase-tools/lib/requireAuth').requireAuth(opts);
  const api = new Client({urlPrefix:'https://firestore.googleapis.com',apiVersion:'v1'});
  const readTime = new Date(Date.now()-2000).toISOString();
  const result = await verify(changes,async (t,id) => {
    const path = '/projects/'+project+'/databases/(default)/documents/users/'+uid+'/'+t+'/'+encodeURIComponent(id);
    try {
      const {body} = await api.get(path,{queryParams:{readTime},skipLog:{body:true,queryParams:true}});
      return fields(body.fields || {});
    } catch(e) {
      if (e.status === 404 && e.context?.body?.error?.status === 'NOT_FOUND') return undefined;
      throw e;
    }
  });
  console.log(JSON.stringify({...result,readTime}));
  if (result.differences) process.exitCode = 1;
}

module.exports = {plan, verify, tables, fields};
if (require.main === module) {
  Promise.resolve().then(() => main(JSON.parse(require('node:fs').readFileSync(0,'utf8')))).catch(e => {
    console.error(e.status === 429 ? 'Quota exceeded. Verification stopped.' :
      e.message === 'limit' ? 'Over 50 changes. Review the scope before a larger audit.' :
      'Verification incomplete. Check input and access.');
    process.exitCode = 2;
  });
}

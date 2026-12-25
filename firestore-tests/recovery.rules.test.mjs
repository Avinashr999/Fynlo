// Exercise the app's existing rules in a local demo project only.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { initializeTestEnvironment, assertFails } from '@firebase/rules-unit-testing';
import { disableNetwork, enableNetwork, waitForPendingWrites, getDocFromCache, doc, setDoc, getDocFromServer, runTransaction, deleteDoc, getDocsFromServer, collection } from 'firebase/firestore';

assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? '', /^(127\.0\.0\.1|localhost):\d+$/);
const env = await initializeTestEnvironment({
  projectId: 'demo-fynlo',
  firestore: { rules: readFileSync(new URL('../firestore.rules', import.meta.url), 'utf8') },
});
try {
  const owner = env.authenticatedContext('history-owner').firestore();
  const other = env.authenticatedContext('second-owner').firestore();
  const guest = env.unauthenticatedContext().firestore();
  const path = 'users/history-owner/net_worth_snapshots';
  const date = '2026-07-01';
  const p = doc(owner, path, date);
  const w = doc(owner, path, date+'_'+Buffer.from('work').toString('base64url'));
  const legacy = { date, netWorth: 1700.25, totalAssets: 1800.25, totalLiabilities: 100, projectId: 'personal', createdAt: 1 };
  const work = { ...legacy, projectId: 'work', netWorth: 900.01, totalAssets: 1000.01, createdAt: 2 };
  await setDoc(p, legacy);
  for (let i=0; i<2; i++) {
    await runTransaction(owner, async tx => {
      assert.deepEqual((await tx.get(p)).data(), legacy);
      const existing = await tx.get(w);
      if (existing.exists()) assert.deepEqual(existing.data(), work);
      else tx.set(w, work);
    });
  }
  assert.equal((await getDocsFromServer(collection(owner,path))).size, 2);
  await assertFails(setDoc(w,{...work, netWorth:'wrong type'}));
  for (const viewer of [other, guest]) {
    await assertFails(getDocFromServer(doc(viewer,p.path)));
    await assertFails(setDoc(doc(viewer,w.path),legacy));
    await assertFails(deleteDoc(doc(viewer,w.path)));
  }
  assert.deepEqual((await getDocFromServer(p)).data(), legacy);
  assert.deepEqual((await getDocFromServer(w)).data(), work);
  console.log('PASS   Separate ledgers on the same date, preserved original, retry, type check and owner isolation');
  const base = 'users/history-owner/';
  const tx = (id, client=owner) => doc(client, base+'transactions/'+id);
  const bill = { date, type:'Expense', amount:50000.20, category:'Food', projectId:'personal' };
  await setDoc(tx('original-bill'),bill);
  await disableNetwork(owner);
  const revised = {...bill, notes:'Verified in build 287'};
  const updated = {...bill,amount:234.56};
  const payment = {date,amount:0.01,projectId:'personal',interest:0.01};
  const repayment = {date, amount:300,projectId:'personal'};
  const writes = [
    setDoc(tx('original-bill'),revised),
    setDoc(tx('new-food'),{...bill,amount:123.45}),
    setDoc(tx('new-food'),updated),
    setDoc(tx('temp'),{...bill,amount:17.71}),
    deleteDoc(tx('temp')),
    setDoc(doc(owner,base+'payments/new-receipt'),payment),
    setDoc(doc(owner,base+'debt_payments/new-repayment'),repayment),
  ];
  assert.equal((await getDocFromCache(tx('new-food'))).metadata.hasPendingWrites,true);
  await enableNetwork(owner);
  await Promise.all(writes);
  await waitForPendingWrites(owner);
  const restarted = env.authenticatedContext('history-owner').firestore();
  await setDoc(doc(restarted,base+'payments/new-receipt'),payment);
  assert.equal((await getDocsFromServer(collection(restarted,base+'payments'))).size,1);
  assert.deepEqual((await getDocFromServer(doc(restarted,base+'payments/new-receipt'))).data(),payment);
  assert.deepEqual((await getDocFromServer(doc(restarted,base+'debt_payments/new-repayment'))).data(),repayment);
  assert.deepEqual((await getDocFromServer(tx('original-bill',restarted))).data(),revised);
  assert.deepEqual((await getDocFromServer(tx('new-food',restarted))).data(),updated);
  assert.equal((await getDocFromServer(tx('temp',restarted))).exists(),false);
  assert.equal((await getDocsFromServer(collection(restarted,base+'transactions'))).size,2);
  assert.deepEqual((await getDocFromServer(doc(restarted,p.path))).data(),legacy);
  assert.deepEqual((await getDocFromServer(doc(restarted,w.path))).data(),work);
  await assertFails(getDocFromServer(tx('original-bill',other)));
  console.log('PASS   Fresh owner client retains older data, modifications, deletion, one-paisa retry, debt payment and both histories');
} finally { await env.cleanup(); }

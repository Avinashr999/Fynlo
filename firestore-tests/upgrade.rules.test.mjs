// Exercise the app's existing rules in a local demo project only.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { initializeTestEnvironment, assertFails } from '@firebase/rules-unit-testing';
import { doc, setDoc, getDocFromServer, runTransaction, deleteDoc, getDocsFromServer, collection } from 'firebase/firestore';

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
} finally { await env.cleanup(); }

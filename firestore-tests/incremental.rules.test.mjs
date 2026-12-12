// Run only against an isolated demo project with firebase emulators:exec.
import { readFileSync } from "node:fs";
import assert from "node:assert/strict";
import { initializeTestEnvironment, assertFails } from "@firebase/rules-unit-testing";
import {
  collection, disableNetwork, doc, enableNetwork, getDocsFromServer,
  getDocFromCache, getDocFromServer, runTransaction, setDoc, waitForPendingWrites,
} from "firebase/firestore";

assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
const env = await initializeTestEnvironment({
  projectId: "demo-fynlo",
  firestore: { rules: readFileSync(new URL("../firestore.rules", import.meta.url), "utf8") },
});
try {
  const owner = env.authenticatedContext("demo-owner").firestore();
  const other = env.authenticatedContext("demo-other").firestore();
  const account = doc(owner, "users/demo-owner/accounts/cash");
  const receipt = doc(owner, "users/demo-owner/payments/receipt");
  const payment = { date: "2026-01-02", amount: 120, updatedAt: 2 };
  await runTransaction(owner, async tx => {
    assert.equal((await tx.get(account)).exists(), false);
    tx.set(account, { name: "Test", type: "Cash", balance: 120, updatedAt: 2 });
  });
  await disableNetwork(owner);
  const saved = setDoc(receipt, payment);
  assert.equal((await getDocFromCache(receipt)).metadata.hasPendingWrites, true);
  await enableNetwork(owner);
  await saved;
  await waitForPendingWrites(owner);
  assert.deepEqual((await getDocFromServer(receipt)).data(), payment);
  await setDoc(receipt, payment);
  assert.equal((await getDocsFromServer(collection(owner, "users/demo-owner/payments"))).size, 1);
  assert.equal((await getDocFromServer(account)).data().balance, 120);
  await assertFails(getDocFromServer(doc(other, account.path)));
  await assertFails(setDoc(doc(other, receipt.path), payment));
  console.log("PASS: owner transaction, offline receipt, reconnect, stable IDs and account isolation");
} finally {
  await env.cleanup();
}

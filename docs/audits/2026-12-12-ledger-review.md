# Fynlo personal ledger review | 2026-12-12 | 3.3.26 (266)

Initial source review against 04d600c5, both debug variants, local Room tests and the demo Firestore emulator. No live change was made during the initial review. A separately authorized deployment and phone verification followed.

## Deployment and phone follow-up

- Firestore-only deployment succeeded. Before deployment the live rules matched 04d600c5. After deployment the active source matched firestore.rules. No other Firebase services were deployed.
- Saved private pre-install SQLite snapshots outside Git and checked database integrity. Updated both personal debug flavors from 265 to 266 in place. Immediately after installation the compared ledger tables matched the originals.
- Production: checked dashboard, loans given and owed, portfolio, current history, sync status and cold restart. The difference from the earlier same-day history matched one expense already present before installation. Startup filled one missing receipt account ID. No amount, waiver, payment, date or cash balance changed. No new transaction or open conflict was found.
- Production displayed syncing then synced. Compared 764 phone records across 16 corresponding cloud collections with Firestore read-only, normalizing boolean representations and absent defaults. No missing records or differing values found. The repaired account ID was present in Firestore. Restart preserved the totals. No fatal or permission errors found in the checked process logs.
- After the cold restart a temporary DNS failure interrupted an audit upload in the background. Foreground resume recovered automatically. Confirmed Synced, zero pending writes and unchanged dashboard totals.
- Developer: local-only guest home, empty transaction history, loan hub and simple/reducing EMI calculations checked. No personal account linked. No destructive reset, simulated connectivity loss, or two-device conflict testing performed.

## Immediate issues addressed

| Area | Failure found | Safeguard |
| --- | --- | --- |
| Transfers and edits | Missing, ambiguous, stale or identical accounts could leave a one-sided movement. | Resolve accounts by ID and ledger, validate both ends and fail the Room transaction on a missing balance write. |
| Account reconciliation | A matching historical name could override a different account ID or refer to a separate ledger. | Take a consistent snapshot, prefer IDs, scope name fallbacks to the ledger and skip ambiguous accounts. |
| Loan and debt receipts | An invalid parent, a payment in the wrong ledger or two equal receipts on the same date could lead to wrong links. | Check the parent and project, protect funding rows and refuse ambiguous reversals. |
| Debt reversal and undo | An interest journal could move cash again during deletion. Undo could replay an already removed record. | Keep journal entries non-cash, guard undo, restore deletion markers and recalculate from surviving payments. |
| Write-off and retries | Repeated actions could create extra entries. | Guard repeated write-offs and repeated submissions. |
| Scheduled entries | Posting the transaction, balances and last run separately allowed partial or duplicate posting. | Stable occurrence ID and atomic posting. Zero-value prompts do not move cash. |
| Investment withdrawals | Repeat withdrawals could use the original cost twice, accept a stale value or create a receipt without an account. | Allocate remaining cost, validate against the stored holding and available value, and commit holding, account and receipt together. |
| Investment performance | Returns could drop after withdrawals. Old valuations could overwrite more recent values. | Use current value plus withdrawals less cost for lifetime gain. Preserve old valuations without replacing newer balances. |
| Investment deletion | Name-only matches could refund another purchase. Combined deletion could remove a repaid or shared debt. A failed request could still hide a holding. | Limit refunds to referenced funding, refuse unsafe linked debt deletion and let saved data drive the screen. |
| Profit and loss | Financing principal could distort reported profit and interest could be counted inconsistently. | Use operating transactions, payment interest and realized gains. Show unrealized gain separately. |
| Daily summary | Summary omitted parts of net worth. | Use the shared calculator with cash, holdings, loans, debts and payments in one read transaction. |
| Backup and restore | Exports omitted valuation and audit history. Stale schedules could survive restore. An empty file could replace data. | Format 4 stores timestamps explicitly and covers the new history in the checksum. Reject empty restores and warn for older backups. No Room schema migration. |
| Guest mode | Local users could wait for cloud readiness. The Google-link prompt could miss data outside the main account tables. | Account for local readiness and include secondary records such as budgets before linking. |
| Sync and conflicts | An unrelated success could hide a pending or failed operation. A truncated or obsolete conflict could be marked solved or trigger a global balance repair. | Track per-collection status and outstanding writes. Validate preserved conflict snapshots and their current record. Refuse conflicting money changes requiring a direct correction. |
| Startup and sign-out | Upload could race initial server reads. Previous listeners could remain active after sign-out. | Wait for server reads in the background before bulk upload, reject older writes in additional listeners and detach the previous session. |
| Cloud replacement and reset | A replacement wiped remote data before upload. Server read errors could be ignored during reset. | Upload before pruning, preserve dated backups and recheck changes before pruning. Preflight server reads before explicit deletion and propagate failures. |
| Firestore rules | Monthly closes and proof metadata lacked matching owner rules. | Add owner-only rules with validation and negative access tests. Deployment is separate. |

## Verification and remaining risks

- Regression coverage: MoneyActionIdempotencyDataIntegrityTest and LedgerRegressionTest added 21 tests. Each debug variant passed 628 tests across 61 suites with no skips. All 18 rules checks passed against demo-fynlo only.
- Production debug lint found zero errors, 39 SDK/dependency notices and four Compose style warnings. Style fixes were made after that report. Dependency and platform upgrades require separate compatibility testing.
- Live rules were verified in the follow-up. Both monthly close and proof collections were empty on the phone. Write permissions for these paths were tested in the emulator.
- Test with a disposable account first: offline edits, reconnect, sign out/in, slow first read, conflict resolution, restart, and an interrupted replacement. Verify all records and sync status. Multi-batch cloud writes are not globally atomic. No cross-device concurrency or on-device instrumentation was run.
- Use a separate ledger to exercise transfers, interest-only receipts, debt deletion/undo, two partial investment withdrawals, a dated valuation, and encrypted backup/restore. Verify cash, principal and net worth before and after. Proof references do not include the file bytes. A daily cloud summary is not a full backup.
- No historical reclassification or automatic corrections applied. Review original records before any repair. Intentional waivers and recovered history remain as recorded. No Play release work.

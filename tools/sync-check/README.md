# Checking local changes against Firestore

Use this read-only helper for a small correction after a verified baseline. The tool checks only IDs added, edited or removed between two local snapshots. It cannot detect an unrelated edit made on another device, certify full parity, or replace a backup.

Supply JSON on standard input with two keys, `before` and `after`. Each snapshot contains the same authenticated Firebase user ID in `uid`, Firebase project ID in `project`, and `rows` keyed by the 17 collection names exported as `tables` from the script. Each collection is a dictionary of ID to all fields in the Room record. Use the date for net worth snapshots and the category for budgets. Include empty collections as empty objects. Keep the input in memory, outside source control and logs.

- Run `node tools/sync-check/verify-changes.cjs` to count planned reads offline. This is the default.
- After the app has synced, use the same input with `--online` for a targeted check. It uses the existing Firebase CLI login, resolves firebase-tools through Node's module search path, and checks the project against app/google-services.json. Allow at least two seconds after the last confirmed upload for the common server read time.
- An unchanged pair reports zero reads. An online run checks at most 50 changed IDs and stops on a failed read. A missing document matches only a local removal. No automatic fallback to a collection scan occurs.
- Exit 1 means differences. Exit 2 means incomplete verification. Keep the previous verified baseline until a successful check. If the quota is exhausted, wait for service recovery.
- Run `node --test tools/sync-check/verify-changes.test.cjs` for the offline tests.

## Android behavior

The app independently tracks ordinary changes per signed-in session. It uses server-confirmed listener data first. A refresh probes outstanding document IDs or a single connection document if there are no outstanding edits. Duplicate refreshes share a cooldown and identical overlapping writes share a result. Corrections still use guarded atomic commits. Normal startup reconciliation and full backups remain separate.

On a quota error the app saves a per-user deadline, detaches the listeners, and backs off for 15, 30, 60 and then 120 minutes between probes. The process needs to be running to probe. After restart the app resumes from the saved deadline. A successful probe starts a fresh reconciliation before reporting sync success. The device database remains available. This does not guarantee an upload during an outage.

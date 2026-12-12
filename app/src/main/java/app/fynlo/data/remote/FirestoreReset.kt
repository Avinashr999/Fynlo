package app.fynlo.data.remote

import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await

/**
 * Every subcollection under `users/{uid}` that makes up a user's Firestore
 * document tree. Kept in one place so Reset All Data and its instrumented test
 * stay in sync — when a new synced collection is added, add it here too.
 */
val USER_FIRESTORE_COLLECTIONS = listOf(
    "accounts", "transactions", "borrowers", "investments", "debts",
    "people", "payments", "debt_payments", "budgets", "goals",
    "projects", "recurring_transactions", "backup_meta", "backups",
    "net_worth_snapshots", "investment_valuations", "audit_events", "monthly_closes", "proof_attachments"
)

/**
 * Subcollections that legacy `backups/{date}` docs may contain. Older builds
 * snapshotted accounts + borrowers under each daily backup; current builds write
 * only the summary doc. The Firestore client SDK cannot enumerate subcollections,
 * so these legacy ones are deleted by name during a reset to avoid orphans.
 */
val LEGACY_BACKUP_SUBCOLLECTIONS = listOf("accounts", "borrowers")

/**
 * Deletes the entire `users/{uid}` Firestore tree: every document in each known
 * subcollection (plus the legacy nested snapshots under each `backups` doc),
 * then the user root document. Propagate failures so the caller keeps the local ledger. The caller must still be authenticated as
 * [uid] for the deletes to be permitted by the production rules.
 */
suspend fun deleteFirestoreUserTree(fs: FirebaseFirestore, uid: String) {
    if (uid.isBlank()) return
    val userDoc = fs.collection("users").document(uid)
    // Verify read access to the complete tree before deleting anything.
    val refs = mutableListOf<com.google.firebase.firestore.DocumentReference>()
    val server = com.google.firebase.firestore.Source.SERVER
    for (name in USER_FIRESTORE_COLLECTIONS) {
        for (doc in userDoc.collection(name).get(server).await().documents) {
            if (name == "backups") {
                for (nested in LEGACY_BACKUP_SUBCOLLECTIONS) {
                    doc.reference.collection(nested).get(server).await().documents.mapTo(refs) { it.reference }
                }
            }
            refs += doc.reference
        }
    }
    refs += userDoc
    for (chunk in refs.chunked(450)) {
        val batch = fs.batch()
        chunk.forEach { batch.delete(it) }
        batch.commit().await()
    }
}

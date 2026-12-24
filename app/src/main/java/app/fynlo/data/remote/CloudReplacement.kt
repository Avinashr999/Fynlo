package app.fynlo.data.remote

import app.fynlo.data.model.BackupData
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/** Only collections actually re-uploaded by pushAllLocalToFirestore. Never prune dated backups. */
internal fun BackupData.liveDocumentIds(): Map<String, Set<String>> = mapOf(
    "accounts" to accounts.map { it.id }.toSet(),
    "transactions" to transactions.map { it.id }.toSet(),
    "borrowers" to borrowers.map { it.id }.toSet(),
    "investments" to investments.map { it.id }.toSet(),
    "debts" to debts.map { it.id }.toSet(),
    "people" to people.map { it.id }.toSet(),
    "payments" to payments.map { it.id }.toSet(),
    "debt_payments" to debtPayments.map { it.id }.toSet(),
    "budgets" to budgets.map { it.category }.toSet(),
    "goals" to goals.map { it.id }.toSet(),
    "projects" to projects.map { it.id }.toSet(),
    "recurring_transactions" to recurringTransactions.map { it.id }.toSet(),
    "investment_valuations" to valuations.map { it.id }.toSet(),
    "audit_events" to auditEvents.map { it.id }.toSet(),
    "monthly_closes" to monthlyCloses.map { it.id }.toSet(),
    "proof_attachments" to proofAttachments.map { it.id }.toSet(),
)

internal suspend fun replaceLiveCloudRecords(
    uid: String,
    snapshot: suspend () -> BackupData,
    upload: suspend () -> Unit,
    sameSession: () -> Boolean,
) {
    val local = snapshot()
    require(local.accounts.isNotEmpty() || local.transactions.isNotEmpty() || local.borrowers.isNotEmpty() ||
        local.debts.isNotEmpty() || local.investments.isNotEmpty()) { "Check your local records first." }
    val db = FirebaseFirestore.getInstance()
    val user = db.collection("users").document(uid)
    val obsolete = mutableListOf<DocumentSnapshot>()
    for ((name, ids) in local.liveDocumentIds()) {
        check(sameSession())
        val docs = user.collection(name).get(Source.SERVER).await()
        docs.documents.filterTo(obsolete) { it.id !in ids }
    }
    check(sameSession())
    upload()
    // Abort pruning if the phone changed while network operations were in flight.
    val latest = snapshot()
    check(local.copy(exportedAt = "", contentHash = "") == latest.copy(exportedAt = "", contentHash = ""))
    for (group in obsolete.chunked(100)) {
        db.runTransaction { txn ->
            check(sameSession())
            for (old in group) check(txn.get(old.reference).data == old.data)
            txn.mark(group.map { it.reference to true })
            group.forEach { txn.delete(it.reference) }
            Unit
        }.await()
    }
}

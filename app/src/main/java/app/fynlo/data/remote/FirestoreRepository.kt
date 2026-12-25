package app.fynlo.data.remote

import app.fynlo.data.model.*
import app.fynlo.data.CorrectionPlan
import app.fynlo.data.cloudRows
import app.fynlo.data.pendingWrites
import app.fynlo.data.local.FynloDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/**
 * Mirrors every Room write to Firestore.
 * Structure: users/{uid}/{collection}/{docId}
 *
 * All models are @Serializable, so we convert them via kotlinx.serialization
 * to Map<String, Any> which Firestore accepts natively.
 */
class FirestoreRepository(
    private val userId: String,
    private val firebaseApp: FirebaseApp = FirebaseApp.getInstance(),
) {

    private val db = FirebaseFirestore.getInstance(firebaseApp)
    internal val checks = ChangedRecords()
    private val inFlight = InFlightWrites(checks)

    // Retry only this document, never an entire multi-record user action. A later
    // save/undo of the same ID supersedes a delayed retry.
    private suspend fun write(ref: com.google.firebase.firestore.DocumentReference, fields: Map<String, Any?>?) {
        inFlight.submit(ref.parent.id, ref.id, fields) { current ->
            retryCloudWrite {
                currentCoroutineContext().ensureActive()
                check(com.google.firebase.auth.FirebaseAuth.getInstance(firebaseApp).currentUser?.uid == userId)
                if (current()) {
                    val batch = db.batch()
                    if (fields == null) batch.delete(ref) else batch.set(ref, fields)
                    markers(listOf(ref to (fields == null))).forEach { (key, data) ->
                        batch.set(key, data, com.google.firebase.firestore.SetOptions.merge())
                    }
                    batch.commit().await()
                }
            }
        }
    }

    // ── Collection references ─────────────────────────────────────────────────

    private fun col(name: String) =
        db.collection("users").document(userId).collection(name)

    // ── Generic helpers ───────────────────────────────────────────────────────

    // encodeDefaults = true so fields equal to their Kotlin default (e.g.
    // RecurringTransaction.type = "Expense", amount = 0.0) are still written.
    // Without this, default-valued fields are omitted and security rules that
    // require them via hasFields([...]) reject the write (PERMISSION_DENIED),
    // and down-sync receives incomplete documents.
    private val fsJson = Json { encodeDefaults = true }

    /** Converts any @Serializable object to a Map Firestore can store. */
    private inline fun <reified T> T.toFirestoreMap(): Map<String, Any?> {
        val json  = fsJson.encodeToString(this)
        val elem  = fsJson.parseToJsonElement(json).jsonObject
        return elem.mapValues { (_, v) -> v.toAny() }
    }

    private fun JsonElement.toAny(): Any?= when (this) {
        is JsonNull       -> null
        is JsonPrimitive  -> when {
            isString      -> content
            booleanOrNull != null -> boolean
            longOrNull    != null -> long
            else          -> double
        }
        is JsonArray      -> map { it.toAny() }
        is JsonObject     -> mapValues { it.value.toAny() }
    }

    // Read every affected document before writing any of them. The audit marker
    // commits atomically with the group, including deletes, even if the reply is lost.
    internal suspend fun commitCorrection(plan: CorrectionPlan, active: () -> Boolean) {
        check(plan.before.userId == userId && userId.isNotBlank())
        val rows = plan.cloudRows()
        check(rows.any { it.collection == "audit_events" && it.id == plan.id })
        fun verifySession() = check(active() && com.google.firebase.auth.FirebaseAuth.getInstance(firebaseApp).currentUser?.uid == userId)
        val marker = col("audit_events").document(plan.id)
        retryCloudWrite {
            verifySession()
            db.runTransaction { tx ->
                verifySession()
                fun read(doc: com.google.firebase.firestore.DocumentSnapshot) = doc.data?.let { fields ->
                    JsonObject(fields.mapValues { (_, v) ->
                        when (v) {
                            is Boolean -> JsonPrimitive(v)
                            is Number -> JsonPrimitive(v)
                            null -> JsonNull
                            else -> JsonPrimitive(v.toString())
                        }
                    })
                }
                val receipt = read(tx.get(marker))
                val pending = rows.pendingWrites(plan.id, receipt) {
                    if (it.collection == "audit_events" && it.id == plan.id) receipt
                    else read(tx.get(col(it.collection).document(it.id)))
                }
                verifySession()
                tx.mark(pending.map { col(it.collection).document(it.id) to (it.after == null) })
                for (row in pending) {
                    val ref = col(row.collection).document(row.id)
                    if (row.after == null) tx.delete(ref)
                    else {
                        val fields = row.after.mapValues { it.value.toAny() }
                        tx.set(ref, if (ref == marker) fields + ("correctionCommit" to plan.id) else fields)
                    }
                }
                Unit
            }.await()
        }
    }

    // Room remains the durable source for interrupted uploads. Only serialize changed rows.
    internal suspend fun pendingDocuments(
        dao: FynloDao,
        server: Map<String, Map<String, CloudRevision>>,
    ): List<PendingDocument> {
        val changes = mutableListOf<PendingDocument>()
        val deleted = dao.deletionMarkers().map { it.collection to it.id }.toSet()
        fun candidate(name: String, id: String, modified: Long, project: String?, fields: () -> Map<String, Any?>) {
            val previous = server.getValue(name)[id]
            if ((name to id) !in deleted && needsUpload(CloudRevision(modified, project), previous)) {
                changes.add(PendingDocument(name, id, previous, fields()))
            }
        }
        dao.getAllAccountsList().forEach {
            candidate("accounts", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllTransactionsList().forEach {
            candidate("transactions", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getSnapshotBorrowers().forEach {
            candidate("borrowers", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getSnapshotDebts().forEach {
            candidate("debts", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getSnapshotPayments().forEach {
            candidate("payments", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getSnapshotDebtPayments().forEach {
            candidate("debt_payments", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getSnapshotInvestments().forEach {
            candidate("investments", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllPeople().first().forEach {
            candidate("people", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllBudgets().first().forEach {
            candidate("budgets", it.category, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllGoals().first().forEach {
            candidate("goals", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllProjects().first().forEach {
            candidate("projects", it.id, it.updatedAt, null) { it.toFirestoreMap() }
        }
        dao.getAllRecurringTransactionsOnce().forEach {
            candidate("recurring_transactions", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllValuationsOnce().forEach {
            candidate("investment_valuations", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllAuditEventsOnce().forEach {
            candidate("audit_events", it.id, it.timestamp, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllMonthlyCloses().first().forEach {
            candidate("monthly_closes", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        dao.getAllProofAttachments().first().forEach {
            candidate("proof_attachments", it.id, it.updatedAt, it.projectId) { it.toFirestoreMap() }
        }
        return changes
    }

    internal suspend fun uploadChanges(
        dao: FynloDao,
        server: Map<String, Map<String, CloudRevision>>,
        sameSession: () -> Boolean,
    ) {
        val pending = pendingDocuments(dao, server)
        if (app.fynlo.BuildConfig.DEBUG) {
            android.util.Log.d("FynloSync", "Startup comparison: ${pending.size} pending documents")
        }
        for (group in pending.chunked(40)) {
            retryCloudWrite {
                val job = currentCoroutineContext()
                job.ensureActive()
                check(sameSession())
                // Re-check changed documents in a transaction. Do not overwrite a concurrent
                // edit, recreate a newly deleted document, or replay a completed chunk.
                db.runTransaction { tx ->
                    job.ensureActive()
                    check(sameSession())
                    val docs = group.map { row -> row to tx.get(col(row.collection).document(row.id)) }
                    val changed = mutableListOf<Pair<com.google.firebase.firestore.DocumentReference, Boolean>>()
                    for ((row, doc) in docs) {
                        val current = doc.data?.revision(row.collection)
                        if (current == row.expected) {
                            changed.add(doc.reference to false)
                            if (current != null && current.modified == row.fields.revision(row.collection).modified) {
                                tx.update(doc.reference, "projectId", checkNotNull(row.fields["projectId"]))
                            } else {
                                tx.set(doc.reference, row.fields)
                            }
                        } else if (needsUpload(row.fields.revision(row.collection), current)) {
                            error("Cloud record changed during sync")
                        }
                    }
                    tx.mark(changed)
                    Unit
                }.await()
            }
        }
    }


    // ── Borrowers ─────────────────────────────────────────────────────────────

    suspend fun setBorrower(b: Borrower)   { write(col("borrowers").document(b.id), b.toFirestoreMap()) }
    suspend fun deleteBorrower(id: String) { write(col("borrowers").document(id), null) }
    suspend fun deletePayment(id: String)  { write(col("payments").document(id), null) }
    suspend fun deleteDebtPayment(id: String) { write(col("debt_payments").document(id), null) }

    // ── Payments ──────────────────────────────────────────────────────────────

    suspend fun setPayment(p: Payment)     { write(col("payments").document(p.id), p.toFirestoreMap()) }

    // ── Debt Payments ─────────────────────────────────────────────────────────

    suspend fun setDebtPayment(p: DebtPayment) { write(col("debt_payments").document(p.id), p.toFirestoreMap()) }

    // ── Accounts ─────────────────────────────────────────────────────────────

    suspend fun setAccount(a: Account)         { write(col("accounts").document(a.id), a.toFirestoreMap()) }
    suspend fun deleteAccount(id: String)      { write(col("accounts").document(id), null) }

    // ── Transactions ─────────────────────────────────────────────────────────

    suspend fun setTransaction(t: Transaction)     { write(col("transactions").document(t.id), t.toFirestoreMap()) }
    suspend fun deleteTransaction(id: String)      { write(col("transactions").document(id), null) }

    // ── Investments ───────────────────────────────────────────────────────────

    suspend fun setInvestment(i: Investment)       { write(col("investments").document(i.id), i.toFirestoreMap()) }
    suspend fun deleteInvestment(id: String)       { write(col("investments").document(id), null) }

    // ── Investment Valuations ────────────────────────────────────────────────

    internal suspend fun publishHistory(rows: List<NetWorthSnapshot>) {
        for (batch in rows.chunked(40)) {
            retryCloudWrite {
                val job = currentCoroutineContext()
                db.runTransaction { tx ->
                    job.ensureActive()
                    check(com.google.firebase.auth.FirebaseAuth.getInstance(firebaseApp).currentUser?.uid == userId)
                    // Read both possible IDs inside the transaction, before any writes.
                    // A second device may have claimed the date since our last listener event.
                    val collection = col(HISTORY)
                    val stored = mutableMapOf<String, NetWorthSnapshot>()
                    for (id in batch.flatMap { listOf(it.date, it.scopedHistoryKey()) }.distinct()) {
                        tx.get(collection.document(id)).data?.let { stored[id] = historyDocument(id, it) }
                    }
                    val changed = mutableListOf<Pair<com.google.firebase.firestore.DocumentReference, Boolean>>()
                    for ((id, winner) in historyWrites(stored, batch)) {
                        val ref = collection.document(id)
                        changed.add(ref to false)
                        tx.set(ref, winner.toFirestoreMap())
                    }
                    tx.mark(changed)
                    Unit
                }.await()
            }
        }
    }

    suspend fun setValuation(v: InvestmentValuation) { write(col("investment_valuations").document(v.id), v.toFirestoreMap()) }

    // ── Debts ─────────────────────────────────────────────────────────────────

    suspend fun setDebt(d: Debt)           { write(col("debts").document(d.id), d.toFirestoreMap()) }
    suspend fun deleteDebt(id: String)     { write(col("debts").document(id), null) }

    // ── People ────────────────────────────────────────────────────────────────

    suspend fun setPerson(p: Person)       { write(col("people").document(p.id), p.toFirestoreMap()) }
    suspend fun deletePerson(id: String)   { write(col("people").document(id), null) }

    // ── Budgets ───────────────────────────────────────────────────────────────

    suspend fun setBudget(b: Budget)       { write(col("budgets").document(b.category), b.toFirestoreMap()) }
    suspend fun deleteBudget(cat: String)  { write(col("budgets").document(cat), null) }

    // ── Goals ─────────────────────────────────────────────────────────────────

    suspend fun setGoal(g: Goal)           { write(col("goals").document(g.id), g.toFirestoreMap()) }
    suspend fun deleteGoal(id: String)     { write(col("goals").document(id), null) }

    // ── Projects ──────────────────────────────────────────────────────────────

    suspend fun setProject(p: Project)     { write(col("projects").document(p.id), p.toFirestoreMap()) }
    suspend fun deleteProject(id: String)  { write(col("projects").document(id), null) }

    // ── Recurring transactions ─────────────────────────────────────────────────

    suspend fun setRecurring(r: app.fynlo.data.model.RecurringTransaction) {
        write(col("recurring_transactions").document(r.id), r.toFirestoreMap())
    }
    suspend fun deleteRecurring(id: String) {
        write(col("recurring_transactions").document(id), null)
    }

    // ── Audit trail ───────────────────────────────────────────────────────────

    suspend fun setAuditEvent(event: AuditEvent) {
        write(col("audit_events").document(event.id), event.toFirestoreMap())
    }

    // ── Book controls ────────────────────────────────────────────────────────

    suspend fun setMonthlyClose(close: MonthlyClose) {
        write(col("monthly_closes").document(close.id), close.toFirestoreMap())
    }

    suspend fun deleteMonthlyClose(id: String) {
        write(col("monthly_closes").document(id), null)
    }

    suspend fun setProofAttachment(attachment: ProofAttachment) {
        write(col("proof_attachments").document(attachment.id), attachment.toFirestoreMap())
    }

    suspend fun deleteProofAttachment(id: String) {
        write(col("proof_attachments").document(id), null)
    }
}

package app.fynlo.data

import app.fynlo.data.local.FynloDao
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.*
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import app.fynlo.data.remote.deleteFirestoreUserTree
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.isGeneratedJournalEntry
import app.fynlo.logic.isLinkedFunding
import app.fynlo.logic.isLinkedRepayment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import androidx.room.withTransaction
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class FinanceRepository(
    val dao: FynloDao,
    private val db: FynloDatabase,
    private var firestore: FirestoreRepository,
    @Volatile var syncManager: SyncManager
) {
    @kotlinx.serialization.Serializable
    private data class LoanUndoBundle(
        val borrower: Borrower,
        val transactions: List<Transaction> = emptyList(),
        val payments: List<Payment> = emptyList(),
    )

    @kotlinx.serialization.Serializable
    private data class DebtUndoBundle(
        val debt: Debt,
        val transactions: List<Transaction> = emptyList(),
        val payments: List<DebtPayment> = emptyList(),
    )

    @kotlinx.serialization.Serializable
    private data class PaymentUndoBundle(
        val payment: Payment,
        val transactions: List<Transaction> = emptyList(),
        val borrowerBefore: Borrower?= null,
    )

    @kotlinx.serialization.Serializable
    private data class DebtPaymentUndoBundle(
        val payment: DebtPayment,
        val transactions: List<Transaction> = emptyList(),
        val debtBefore: Debt?= null,
    )

    @kotlinx.serialization.Serializable
    private data class InvestmentUndoBundle(
        val investment: Investment,
        val transactions: List<Transaction> = emptyList(),
        val linkedDebt: Debt?= null,
        val replayBalancesOnRestore: Boolean = true,
    )

    @kotlinx.serialization.Serializable
    private data class InvestmentEditUndoBundle(
        val before: Investment,
        val createdTransactions: List<Transaction> = emptyList(),
    )

    private val session = kotlinx.coroutines.flow.MutableStateFlow(syncManager)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val reminderSession = session.map { it.reminders }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val syncStatus: StateFlow<SyncStatus> by lazy {
        session.flatMapLatest { it.status }.stateIn(ioScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, syncManager.status.value)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val pendingCorrections = session.flatMapLatest { it.pendingCorrections }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val cloudProgress = session.flatMapLatest { manager ->
        kotlinx.coroutines.flow.combine(manager.lastSuccessfulSync, manager.syncTakingLonger) { last, slow ->
            app.fynlo.data.remote.CloudProgress(manager.userId, last, slow)
        }
    }

    private val ledgerDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** Called after anonymous auth completes — swaps in the real instances. */
    @Synchronized
    fun updateRemote(newFirestore: FirestoreRepository, newSync: SyncManager) {
        firestore   = newFirestore
        syncManager = newSync
        session.value = newSync
    }
    val allBorrowers: Flow<List<Borrower>>       = dao.getAllBorrowers()
    val allTransactions: Flow<List<Transaction>> = dao.getAllTransactions()
    val allAccounts: Flow<List<Account>>         = dao.getAllAccounts()
    val allInvestments: Flow<List<Investment>>   = dao.getAllInvestments()
    val allDebts: Flow<List<Debt>>               = dao.getAllDebts()
    val allPayments: Flow<List<Payment>>         = dao.getAllPayments()
    val allDebtPayments: Flow<List<DebtPayment>> = dao.getAllDebtPayments()
    val allPeople: Flow<List<Person>>            = dao.getAllPeople()
    val allBudgets: Flow<List<Budget>>           = dao.getAllBudgets()
    val allGoals: Flow<List<Goal>>               = dao.getAllGoals()
    val allProjects: Flow<List<Project>>         = dao.getAllProjects()
    val allValuations: Flow<List<InvestmentValuation>> = dao.getAllValuations()
    val allAuditEvents: Flow<List<AuditEvent>>   = dao.getAllAuditEvents()
    val allMonthlyCloses: Flow<List<MonthlyClose>> = dao.getAllMonthlyCloses()
    val allProofAttachments: Flow<List<ProofAttachment>> = dao.getAllProofAttachments()
    val openSyncConflicts: Flow<List<SyncConflict>> = dao.getOpenSyncConflicts()
    private val ioScope = CoroutineScope(Dispatchers.IO)
    private val undoJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    internal val correctionDatabase get() = db
    private var simulation = false
    internal fun previewRepository() = FinanceRepository(dao, db, firestore, syncManager).also {
        it.simulation = true
    }

    @Synchronized
    internal fun syncForSession(expected: SyncManager, block: suspend FirestoreRepository.() -> Unit) {
        if (syncManager === expected) sync(block)
    }

    @Synchronized
    fun sync(block: suspend FirestoreRepository.() -> Unit) {
        if (simulation) return
        val session = syncManager
        if (session.userId.isBlank()) return
        val target = firestore
        ioScope.launch {
            if (session !== syncManager) return@launch
            runCatching { session.trackUpload { target.block() } }
                .onFailure { android.util.Log.e("FynloSync", "Cloud write failed", it) }
        }
    }

    private suspend fun syncAccountByName(name: String, project: String? = null, id: String = "") {
        val session = syncManager
        if ((name.isBlank() && id.isBlank()) || session.userId.isBlank()) return
        val account = if (id.isNotBlank()) dao.getAccountById(id) else dao.getAllAccountsList().singleOrNull {
            it.name == name && (project == null || ProjectScope.belongsToSelectedProject(it.projectId, project))
        }
        if (account != null && session === syncManager) sync { setAccount(account) }
    }

    suspend fun insertProject(project: Project) {
        val p = project.copy(updatedAt = System.currentTimeMillis())
        dao.insertProject(p); sync { setProject(p) }
    }
    suspend fun deleteProject(project: Project) {
        dao.deleteProject(project); sync { deleteProject(project.id) }
    }
    private suspend fun applyAccountDelta(idOrEmpty: String, nameFallback: String, delta: Double) {
        if (idOrEmpty.isBlank() && nameFallback.isBlank()) return
        val id = idOrEmpty.ifBlank {
            requireNotNull(dao.getAllAccountsList().singleOrNull { it.name == nameFallback }) {
                "The original account is missing or ambiguous. Check the account first."
            }.id
        }
        require(delta.isFinite() && dao.updateAccountBalanceById(id, delta) == 1) {
            "The account could not be updated. Reopen this entry and check the account."
        }
    }

    private suspend fun applyTransactionBalance(txn: Transaction) {
        if (txn.tags.contains("journal_only", ignoreCase = true)) return
        when (txn.type.lowercase()) {
            "expense" -> applyAccountDelta(txn.fromAcctId, txn.fromAcct, -txn.amount)
            "income" -> applyAccountDelta(txn.toAcctId, txn.toAcct, txn.amount)
            "transfer" -> {
                applyAccountDelta(txn.fromAcctId, txn.fromAcct, -txn.amount)
                applyAccountDelta(txn.toAcctId, txn.toAcct, txn.amount)
            }
        }
    }

    private suspend fun reverseTransactionBalance(txn: Transaction) {
        if (txn.tags.contains("journal_only", ignoreCase = true)) return
        when (txn.type.lowercase()) {
            "expense" -> applyAccountDelta(txn.fromAcctId, txn.fromAcct, txn.amount)
            "income" -> applyAccountDelta(txn.toAcctId, txn.toAcct, -txn.amount)
            "transfer" -> {
                applyAccountDelta(txn.fromAcctId, txn.fromAcct, txn.amount)
                applyAccountDelta(txn.toAcctId, txn.toAcct, -txn.amount)
            }
        }
    }

    private suspend fun syncTouchedAccounts(transactions: List<Transaction>) {
        transactions.flatMap { listOf(Triple(it.fromAcct, it.projectId, it.fromAcctId),
            Triple(it.toAcct, it.projectId, it.toAcctId)) }.distinct()
            .forEach { (name, project, id) -> syncAccountByName(name, project, id) }
    }

    private suspend fun tombstoneRemoteDoc(collection: String, id: String) {
        if (id.isNotBlank()) {
            dao.insertDeletedRemoteDoc(DeletedRemoteDoc(collection, id))
        }
    }

    class ClosedPeriodException(month: String) : IllegalStateException(
        "This period is closed ($month). Reopen the month before changing past entries."
    )

    private fun monthKey(date: String): String = date.take(7)

    private fun requirePositivePrincipal(amount: Double) {
        require(amount.isFinite() && amount > 0.0) { "Enter a valid positive amount." }
    }

    private fun requireInvestmentValue(value: Double) {
        require(value.isFinite() && value >= 0.0) { "Enter a valid investment value." }
    }

    private fun validateInvestment(investment: Investment) {
        requirePositivePrincipal(investment.invested)
        requireInvestmentValue(investment.currentVal)
    }

    internal suspend fun requireOpenPreview(date: String, project: String) {
        check(simulation) { "Preview and approve this change first." }
        require(java.time.LocalDate.parse(date) <= java.time.LocalDate.now()) { "Choose today or earlier." }
        requireOpenDate(date, project)
    }

    private suspend fun requireOpenDate(date: String, projectId: String) {
        val month = monthKey(date)
        if (month.length == 7 && dao.getClosedMonth(projectId.ifBlank { "personal" }, month) != null) {
            throw ClosedPeriodException(month)
        }
    }

    /** v3.3.0 — thrown when a payment is dated before the loan/debt start date. */
    class PaymentDateException(message: String) : IllegalArgumentException(message)

    private fun requireValidPaymentDate(startDate: String, paymentDate: String) {
        app.fynlo.logic.InterestPolicy.paymentDateError(startDate, paymentDate)?.let { throw PaymentDateException(it) }
    }

    // Fill missing splits only. Existing financial classifications are immutable
    // during replay; changing one requires an explicit correction and audit entry.
    private suspend fun resplitBorrowerPaymentsInDb(loanId: String) {
        val borrower = dao.getBorrowerById(loanId) ?: return
        if (!app.fynlo.logic.InterestPolicy.usesPaiseMethod(borrower.intType)) return
        val rows = dao.getPaymentsForLoanOnce(loanId)
        val byId = rows.associateBy { it.id }
        val now = System.currentTimeMillis()
        app.fynlo.logic.InterestPolicy.resplitBorrowerPayments(borrower, rows).forEach { re ->
            if (byId[re.id] != re) {
                val updated = re.copy(updatedAt = now)
                dao.insertPayment(updated)
                sync { setPayment(updated) }
            }
        }
    }

    private suspend fun resplitDebtPaymentsInDb(debtId: String) {
        val debt = dao.getDebtById(debtId) ?: return
        if (!app.fynlo.logic.InterestPolicy.usesPaiseMethod(debt.intType)) return
        val rows = dao.getDebtPaymentsForDebtOnce(debtId)
        val byId = rows.associateBy { it.id }
        val now = System.currentTimeMillis()
        app.fynlo.logic.InterestPolicy.resplitDebtPayments(debt, rows).forEach { re ->
            if (byId[re.id] != re) {
                val updated = re.copy(updatedAt = now)
                dao.insertDebtPayment(updated)
                sync { setDebtPayment(updated) }
            }
        }
    }

    /** Explicit, compare-before-write repair. Never moves money or changes receipt rows. */
    suspend fun correctBorrowerPaymentClassifications(expected: List<Payment>, corrected: List<Payment>) {
        require(expected.isNotEmpty() && expected.size == corrected.size)
        require(expected.map { it.id }.toSet().size == expected.size)
        require(expected.map { it.loanId }.toSet().size == 1)
        val desired = corrected.associateBy { it.id }
        require(desired.keys == expected.map { it.id }.toSet())
        val changed = mutableListOf<Payment>()
        val loanId = expected.first().loanId
        db.withTransaction {
            requireNotNull(dao.getBorrowerById(loanId))
            for (before in expected) {
                val after = desired.getValue(before.id)
                require(after == before.copy(type = after.type, principal = after.principal, interest = after.interest,
                    interestAllocationType = after.interestAllocationType,
                    interestPeriodStartDate = after.interestPeriodStartDate, interestPeriodEndDate = after.interestPeriodEndDate)) {
                    "Only payment classification can be corrected here."
                }
                require(after.principal >= 0.0 && after.interest >= 0.0 &&
                    app.fynlo.logic.InterestEngine.rupeesToPaise(after.amount) ==
                    app.fynlo.logic.InterestEngine.rupeesToPaise(after.principal) +
                    app.fynlo.logic.InterestEngine.rupeesToPaise(after.interest) + after.penaltyPaise + after.roundingPaise)
                val current = requireNotNull(dao.getPaymentById(before.id))
                if (current.copy(updatedAt = after.updatedAt) == after) continue
                require(current == before) { "The payment changed. Review it again before correcting it." }
                val saved = after.copy(updatedAt = System.currentTimeMillis())
                dao.insertPayment(saved)
                changed += saved
                recordAudit(action = "CORRECTION", entityType = "payment", entityId = saved.id,
                    title = "Payment purpose corrected: ${saved.name}",
                    beforeValue = undoJson.encodeToString(before), afterValue = undoJson.encodeToString(saved),
                    amountDelta = 0.0, projectId = saved.projectId,
                    reason = "Confirmed interest period correction. Payment amount and account balance unchanged.")
            }
            if (changed.isNotEmpty()) {
                val borrower = requireNotNull(dao.getBorrowerById(loanId))
                val rows = dao.getPaymentsForLoanOnce(loanId).filter { it.date >= borrower.date }
                val principal = rows.sumOf { app.fynlo.logic.InterestPolicy.borrowerPrincipalAmount(it) }
                val interest = rows.sumOf { app.fynlo.logic.InterestPolicy.paymentInterestAmount(it) }
                dao.insertBorrower(borrower.copy(paid = principal + interest, paidPrincipal = principal,
                    paidInterest = interest, updatedAt = System.currentTimeMillis()))
            }
        }
        changed.forEach { payment -> sync { setPayment(payment) } }
        if (changed.isNotEmpty()) dao.getBorrowerById(loanId)?.let { borrower -> sync { setBorrower(borrower) } }
    }

    private suspend fun recordUndo(
        action: String,
        entityType: String,
        entityId: String,
        title: String,
        beforeJson: String = "",
        afterJson: String = "",
        projectId: String = "personal",
    ) {
        val now = System.currentTimeMillis()
        dao.pruneUndoActions(now)
        dao.insertUndoAction(
            UndoAction(
                id = app.fynlo.logic.Ids.newId(),
                action = action,
                entityType = entityType,
                entityId = entityId,
                title = title.take(120),
                beforeJson = beforeJson,
                afterJson = afterJson,
                projectId = projectId.ifBlank { "personal" },
                expiresAt = now + 10 * 60 * 1000L,
                updatedAt = now,
                createdAt = now,
            )
        )
    }

    suspend fun closeMonth(projectId: String, month: String, note: String = "") {
        val now = System.currentTimeMillis()
        val close = MonthlyClose(
            id = "${projectId.ifBlank { "personal" }}:$month",
            projectId = projectId.ifBlank { "personal" },
            month = month,
            status = "Closed",
            note = note,
            closedAt = now,
            updatedAt = now,
            createdAt = now,
        )
        dao.insertMonthlyClose(close)
        recordAudit("CLOSE", "monthly_close", close.id, "Month closed: $month", afterValue = note, projectId = close.projectId)
        sync { setMonthlyClose(close) }
    }

    suspend fun reopenMonth(projectId: String, month: String, note: String = "") {
        val now = System.currentTimeMillis()
        val close = MonthlyClose(
            id = "${projectId.ifBlank { "personal" }}:$month",
            projectId = projectId.ifBlank { "personal" },
            month = month,
            status = "Reopened",
            note = note,
            closedAt = 0L,
            reopenedAt = now,
            updatedAt = now,
            createdAt = now,
        )
        dao.insertMonthlyClose(close)
        recordAudit("REOPEN", "monthly_close", close.id, "Month reopened: $month", afterValue = note, projectId = close.projectId)
        sync { setMonthlyClose(close) }
    }

    suspend fun addProofAttachment(attachment: ProofAttachment) {
        val now = System.currentTimeMillis()
        val saved = attachment.copy(updatedAt = now, createdAt = if (attachment.createdAt == 0L) now else attachment.createdAt)
        dao.insertProofAttachment(saved)
        recordAudit("ATTACH", saved.ownerType, saved.ownerId, "Proof attached: ${saved.displayName}", afterValue = saved.localUri, projectId = saved.projectId)
        sync { setProofAttachment(saved) }
    }

    suspend fun deleteProofAttachment(id: String) {
        dao.deleteProofAttachmentById(id)
        sync { deleteProofAttachment(id) }
    }

    suspend fun resolveSyncConflict(id: String, resolution: String) {
        val upload = db.withTransaction {
            val now = System.currentTimeMillis()
            val conflict = requireNotNull(dao.getSyncConflictById(id)) { "Review the latest cloud changes." }
            require(conflict.resolution == "Open") { "This change was already reviewed." }
            val (label, snapshot) = when (resolution) {
                "KeepPhone" -> "Kept phone copy" to conflict.localJson
                "KeepCloud" -> "Kept cloud copy" to conflict.remoteJson
                "Reviewed" -> "Reviewed" to null
                else -> error("Choose a copy to keep.")
            }
            val send = snapshot?.let { applySyncConflictSnapshot(conflict, it, now) }
            dao.resolveSyncConflict(id, label, now)
            send
        }
        upload?.invoke()
    }

    private inline fun <reified T> decodeConflict(json: String): T =
        runCatching { undoJson.decodeFromString<T>(json) }
            .getOrElse { error("This copy is incomplete. Check the original record first.") }

    private suspend fun applySyncConflictSnapshot(conflict: SyncConflict, snapshotJson: String, now: Long): () -> Unit {
        when (conflict.collection) {
            "accounts" -> {
                val account = decodeConflict<Account>(snapshotJson)
                val current = dao.getAccountById(conflict.entityId)
                require(account.id == conflict.entityId && account.balance.isFinite() &&
                    ProjectScope.belongsToSelectedProject(account.projectId, conflict.projectId) &&
                    current != null && (current == decodeConflict<Account>(conflict.remoteJson) ||
                        current == decodeConflict<Account>(conflict.localJson))
                ) { "This account has changed. Review its latest balance first." }
                val saved = account.copy(updatedAt = now)
                dao.insertAccount(saved)
                recordAudit(
                    action = "SYNC_RESOLVE",
                    entityType = "account",
                    entityId = saved.id,
                    title = "Sync conflict resolved: ${saved.name}",
                    afterValue = "${saved.name} ${CurrencyFormatter.detail(saved.balance)}",
                    reason = "Applied ${conflict.collection} ${conflict.entityId}",
                    projectId = saved.projectId,
                )
                return { sync { setAccount(saved) } }
            }
            "transactions" -> {
                val txn = decodeConflict<Transaction>(snapshotJson)
                val current = dao.getTransactionById(conflict.entityId)
                require(txn.id == conflict.entityId && ProjectScope.belongsToSelectedProject(txn.projectId, conflict.projectId) &&
                    current != null && (current == decodeConflict<Transaction>(conflict.remoteJson) ||
                        current == decodeConflict<Transaction>(conflict.localJson))
                ) { "This entry has changed. Review the latest entry first." }
                // Account documents arrive independently. Replaying cash here could apply it twice.
                require(current.amount == txn.amount && current.type == txn.type && current.ref == txn.ref &&
                    current.fromAcctId == txn.fromAcctId && current.toAcctId == txn.toAcctId &&
                    current.fromAcct == txn.fromAcct && current.toAcct == txn.toAcct &&
                    current.isGeneratedJournalEntry() == txn.isGeneratedJournalEntry()
                ) { "The amount or account differs. Review and correct the original entry first." }
                if (current != txn) {
                    requireOpenDate(current.date, current.projectId)
                    requireOpenDate(txn.date, txn.projectId)
                }
                val saved = txn.copy(updatedAt = now).withResolvedAccountIds()
                dao.insertTransaction(saved)
                recordAudit(
                    action = "SYNC_RESOLVE",
                    entityType = "transaction",
                    entityId = saved.id,
                    title = "Sync conflict resolved: ${saved.desc.ifBlank { saved.category }}",
                    afterValue = "${saved.type} ${CurrencyFormatter.detail(saved.amount)}",
                    reason = "Applied ${conflict.collection} ${conflict.entityId}",
                    projectId = saved.projectId,
                )
                return { sync { setTransaction(saved) } }
            }
            else -> error("Review this record directly.")
        }
    }

    private val undoLock = kotlinx.coroutines.sync.Mutex()

    suspend fun undoLastMoneyAction(): Boolean {
        if (!undoLock.tryLock()) return false
        return try { undoLatest() } finally { undoLock.unlock() }
    }

    private suspend fun undoLatest(): Boolean {
        val now = System.currentTimeMillis()
        val action = dao.getLatestUndoAction(now) ?: return false
        when (action.entityType) {
            "transaction" -> when (action.action) {
                "CREATE" -> dao.getTransactionById(action.entityId)?.let { deleteTransaction(it) }
                "DELETE" -> {
                    val restored = undoJson.decodeFromString<Transaction>(action.beforeJson)
                    require(!restored.isLinkedRepayment()) { "Review this linked payment before restoring it." }
                    db.withTransaction {
                        dao.clearDeletionMarker("transactions", restored.id)
                        insertTransaction(restored.copy(updatedAt = now))
                    }
                }
                "EDIT" -> {
                    val before = undoJson.decodeFromString<Transaction>(action.beforeJson)
                    val current = dao.getTransactionById(action.entityId) ?: before
                    editTransaction(current, before.copy(updatedAt = now))
                }
            }
            "loan" -> when (action.action) {
                "CREATE" -> dao.getBorrowerById(action.entityId)?.let { deleteBorrower(it) }
                "DELETE" -> restoreLoanBundle(undoJson.decodeFromString(action.beforeJson))
                else -> return false
            }
            "debt" -> when (action.action) {
                "CREATE" -> dao.getDebtById(action.entityId)?.let { deleteDebt(it) }
                "DELETE" -> restoreDebtBundle(undoJson.decodeFromString(action.beforeJson))
                else -> return false
            }
            "payment" -> when (action.action) {
                "CREATE" -> undoPaymentCreate(undoJson.decodeFromString(action.afterJson))
                else -> return false
            }
            "debt_payment" -> when (action.action) {
                "CREATE" -> undoDebtPaymentCreate(undoJson.decodeFromString(action.afterJson))
                else -> return false
            }
            "investment" -> when (action.action) {
                "CREATE" -> undoInvestmentCreate(undoJson.decodeFromString(action.afterJson))
                "DELETE" -> restoreInvestmentBundle(undoJson.decodeFromString(action.beforeJson))
                "EDIT" -> undoInvestmentEdit(undoJson.decodeFromString(action.beforeJson))
                else -> return false
            }
            else -> return false
        }
        dao.markUndoConsumed(action.id, now)
        recordAudit("UNDO", action.entityType, action.entityId, "Undo: ${action.title}", projectId = action.projectId)
        return true
    }

    private suspend fun restoreLoanBundle(bundle: LoanUndoBundle) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            require(dao.getBorrowerById(bundle.borrower.id) == null)
            dao.clearDeletionMarker("borrowers", bundle.borrower.id)
            dao.insertBorrower(bundle.borrower.copy(updatedAt = now))
            bundle.transactions.forEach {
                require(dao.getTransactionById(it.id) == null) { "The linked entry already exists." }
                dao.clearDeletionMarker("transactions", it.id)
                applyTransactionBalance(it)
                dao.insertTransaction(it.copy(updatedAt = now))
            }
            bundle.payments.forEach { dao.clearDeletionMarker("payments", it.id); dao.insertPayment(it.copy(updatedAt = now)) }
            dao.rebuildBorrowerPaidFromPayments()
        }
        sync { setBorrower(bundle.borrower.copy(updatedAt = now)) }
        bundle.transactions.forEach { sync { setTransaction(it.copy(updatedAt = now)) } }
        bundle.payments.forEach { sync { setPayment(it.copy(updatedAt = now)) } }
        syncTouchedAccounts(bundle.transactions)
    }

    private suspend fun restoreDebtBundle(bundle: DebtUndoBundle) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            require(dao.getDebtById(bundle.debt.id) == null)
            dao.clearDeletionMarker("debts", bundle.debt.id)
            dao.insertDebt(bundle.debt.copy(updatedAt = now))
            bundle.transactions.forEach {
                require(dao.getTransactionById(it.id) == null) { "The linked entry already exists." }
                dao.clearDeletionMarker("transactions", it.id)
                applyTransactionBalance(it)
                dao.insertTransaction(it.copy(updatedAt = now))
            }
            bundle.payments.forEach { dao.clearDeletionMarker("debt_payments", it.id); dao.insertDebtPayment(it.copy(updatedAt = now)) }
            dao.rebuildDebtPaidFromDebtPayments()
        }
        sync { setDebt(bundle.debt.copy(updatedAt = now)) }
        bundle.transactions.forEach { sync { setTransaction(it.copy(updatedAt = now)) } }
        bundle.payments.forEach { sync { setDebtPayment(it.copy(updatedAt = now)) } }
        syncTouchedAccounts(bundle.transactions)
    }

    private suspend fun undoPaymentCreate(bundle: PaymentUndoBundle) {
        db.withTransaction {
            require(dao.getPaymentById(bundle.payment.id) != null) { "This payment was already removed." }
            bundle.transactions.forEach {
                require(dao.getTransactionById(it.id) != null) { "This receipt was already removed." }
                reverseTransactionBalance(it)
                dao.deleteTransaction(it)
                tombstoneRemoteDoc("transactions", it.id)
            }
            dao.deletePayment(bundle.payment)
            tombstoneRemoteDoc("payments", bundle.payment.id)
            dao.rebuildBorrowerPaidFromPayments()
            dao.getBorrowerById(bundle.payment.loanId)?.let { dao.insertBorrower(it.copy(updatedAt = System.currentTimeMillis())) }
            // v3.3.0 — later payments re-split without the undone one; paid totals
            // re-derived from the payments table (borrowerBefore predates later rows).
            resplitBorrowerPaymentsInDb(bundle.payment.loanId)
            dao.rebuildBorrowerPaidFromPayments()
        }
        bundle.transactions.forEach { sync { deleteTransaction(it.id) } }
        sync { deletePayment(bundle.payment.id) }
        (dao.getBorrowerById(bundle.payment.loanId) ?: bundle.borrowerBefore)?.let { sync { setBorrower(it) } }
        syncTouchedAccounts(bundle.transactions)
    }

    private suspend fun undoDebtPaymentCreate(bundle: DebtPaymentUndoBundle) {
        db.withTransaction {
            require(dao.getDebtPaymentById(bundle.payment.id) != null) { "This payment was already removed." }
            bundle.transactions.forEach {
                reverseTransactionBalance(it)
                dao.deleteTransaction(it)
                tombstoneRemoteDoc("transactions", it.id)
            }
            dao.deleteDebtPayment(bundle.payment)
            tombstoneRemoteDoc("debt_payments", bundle.payment.id)
            dao.rebuildDebtPaidFromDebtPayments()
            dao.getDebtById(bundle.payment.debtId)?.let { dao.insertDebt(it.copy(updatedAt = System.currentTimeMillis())) }
            resplitDebtPaymentsInDb(bundle.payment.debtId)
            dao.rebuildDebtPaidFromDebtPayments()
        }
        bundle.transactions.forEach { sync { deleteTransaction(it.id) } }
        sync { deleteDebtPayment(bundle.payment.id) }
        (dao.getDebtById(bundle.payment.debtId) ?: bundle.debtBefore)?.let { sync { setDebt(it) } }
        syncTouchedAccounts(bundle.transactions)
    }

    private suspend fun checkUnpaidFunding(investment: Investment, debt: Debt) {
        require(investment.sourceType == "new_loan" && investment.linkedDebtId == debt.id &&
            investment.projectId == debt.projectId && debt.paid == 0.0 && debt.paidPrincipal == 0.0 &&
            debt.paidInterest == 0.0 && dao.getDebtPaymentsForDebtOnce(debt.id).isEmpty() &&
            dao.getSnapshotInvestments().none { it.id != investment.id && it.linkedDebtId == debt.id }
        ) { "This debt has payments or other links. Keep it and remove only the investment." }
        requireOpenDate(debt.date, debt.projectId)
    }

    private suspend fun undoInvestmentCreate(bundle: InvestmentUndoBundle) {
        db.withTransaction {
            require(dao.getInvestmentById(bundle.investment.id) == bundle.investment) {
                "This investment changed. Review it before undoing."
            }
            bundle.linkedDebt?.let {
                require(dao.getDebtById(it.id) == it) { "The linked debt changed. Review it first." }
                checkUnpaidFunding(bundle.investment, it)
            }
            require(bundle.transactions.all { dao.getTransactionById(it.id) == it }) {
                "The funding record changed. Review it first."
            }
            bundle.transactions.forEach {
                reverseTransactionBalance(it)
                dao.deleteTransaction(it)
                tombstoneRemoteDoc("transactions", it.id)
            }
            bundle.linkedDebt?.let {
                dao.deleteDebt(it)
                tombstoneRemoteDoc("debts", it.id)
            }
            dao.deleteInvestment(bundle.investment)
            tombstoneRemoteDoc("investments", bundle.investment.id)
            dao.rebuildDebtPaidFromDebtPayments()
        }
        bundle.transactions.forEach { sync { deleteTransaction(it.id) } }
        bundle.linkedDebt?.let { sync { deleteDebt(it.id) } }
        sync { deleteInvestment(bundle.investment.id) }
        syncTouchedAccounts(bundle.transactions)
    }

    private suspend fun restoreInvestmentBundle(bundle: InvestmentUndoBundle) {
        val now = System.currentTimeMillis()
        val debt = bundle.linkedDebt?.copy(updatedAt = now)
        val holding = bundle.investment.copy(updatedAt = now)
        val entries = bundle.transactions.map { it.copy(updatedAt = now) }
        db.withTransaction {
            require(dao.getInvestmentById(holding.id) == null &&
                entries.none { dao.getTransactionById(it.id) != null }) { "This investment or its funding already exists." }
            debt?.let {
                require(dao.getDebtById(it.id) == null) { "This debt already exists." }
                dao.clearDeletionMarker("debts", it.id)
                dao.insertDebt(it)
            }
            dao.clearDeletionMarker("investments", holding.id)
            dao.insertInvestment(holding)
            entries.forEach {
                dao.clearDeletionMarker("transactions", it.id)
                if (bundle.replayBalancesOnRestore) applyTransactionBalance(it)
                dao.insertTransaction(it)
            }
        }
        debt?.let { sync { setDebt(it) } }
        sync { setInvestment(holding) }
        entries.forEach { sync { setTransaction(it) } }
        syncTouchedAccounts(entries)
    }

    private suspend fun undoInvestmentEdit(bundle: InvestmentEditUndoBundle) {
        db.withTransaction {
            bundle.createdTransactions.forEach {
                require(dao.getTransactionById(it.id) != null) { "This entry was already removed." }
                reverseTransactionBalance(it)
                dao.deleteTransaction(it)
                tombstoneRemoteDoc("transactions", it.id)
            }
            dao.insertInvestment(bundle.before.copy(updatedAt = System.currentTimeMillis()))
        }
        bundle.createdTransactions.forEach { sync { deleteTransaction(it.id) } }
        dao.getInvestmentById(bundle.before.id)?.let { restored -> sync { setInvestment(restored) } }
        syncTouchedAccounts(bundle.createdTransactions)
    }

    internal suspend fun saveReview(project: String, issue: app.fynlo.logic.LedgerIssue, key: String,
        decision: String, explanation: String) {
        require(decision in listOf("Confirmed", "Separate events", "Review later"))
        recordAudit(decision, "book_review", key, issue.title, beforeValue = issue.detail,
            afterValue = decision, projectId = project, reason = explanation)
    }

    internal suspend fun verifyWaiver(review: app.fynlo.logic.WaiverReview) {
        val event = db.withTransaction {
            val current = when (review.kind) {
                "loan" -> dao.getBorrowerById(review.id)?.let { app.fynlo.logic.WaiverReview.of(it) }
                "debt" -> dao.getDebtById(review.id)?.let { app.fynlo.logic.WaiverReview.of(it) }
                else -> null
            }
            require(current == review) { "Waiver changed. Review the current amount again." }
            if (dao.getAllAuditEventsOnce().any(review::matches)) return@withTransaction null
            review.confirmation().also { dao.insertAuditEvent(it) }
        } ?: return
        sync { setAuditEvent(event) }
    }

    private suspend fun recordAudit(
        action: String,
        entityType: String,
        entityId: String,
        title: String,
        beforeValue: String = "",
        afterValue: String = "",
        amountDelta: Double = 0.0,
        accountName: String = "",
        projectId: String = "personal",
        reason: String = "",
    ) {
        val event = AuditEvent(
            id = app.fynlo.logic.Ids.newId(),
            timestamp = System.currentTimeMillis(),
            action = action,
            entityType = entityType,
            entityId = entityId,
            title = title.take(120),
            beforeValue = beforeValue.take(600),
            afterValue = afterValue.take(600),
            amountDelta = amountDelta,
            accountName = accountName.take(120),
            projectId = projectId.ifBlank { "personal" },
            reason = reason.take(300),
        )
        dao.insertAuditEvent(event)
        sync { setAuditEvent(event) }
    }

    private fun Transaction.auditSummary(): String =
        "${type}:${category}:${amount}:${fromAcct}->${toAcct}:${date}:${desc}"

    private suspend fun Transaction.withResolvedAccountIds(): Transaction {
        if (isGeneratedJournalEntry() || type.equals("Info", true)) return this
        require(amount.isFinite() && amount > 0) { "Enter a valid positive amount." }
        val kind = type.lowercase()
        require(kind in setOf("income", "expense", "transfer")) { "Choose a transaction type." }
        val from = if (kind != "income") dao.requireAccount(fromAcct, projectId, fromAcctId) else null
        val to = if (kind != "expense") dao.requireAccount(toAcct, projectId, toAcctId) else null
        require(from == null || from.id != to?.id) { "Choose two different accounts." }
        return copy(fromAcct = from?.name.orEmpty(), fromAcctId = from?.id.orEmpty(),
            toAcct = to?.name.orEmpty(), toAcctId = to?.id.orEmpty())
    }

    suspend fun insertTransaction(transaction: Transaction) = postTransaction(transaction, null)

    internal suspend fun insertReviewedTransaction(transaction: Transaction, approved: Set<String>) {
        require(!app.fynlo.logic.needsDedicatedForm(transaction.category)) {
            "Choose the matching action from Home to link this entry."
        }
        postTransaction(transaction, approved)
    }

    private suspend fun postTransaction(transaction: Transaction, approved: Set<String>?) {
        // C03a Stage 2: scrub forbidden literal categories ("Expense" / "Income"
        // / "Transfer" — those are types, not categories) before persisting.
        // C03b Stage #1a: resolve account-name strings into immutable
        // account ids so a rename can't orphan the row.
        val sanitized = TransactionValidator.sanitize(transaction)
        require(!sanitized.isGeneratedJournalEntry()) { "Use the original entry to make this change." }
        requireOpenDate(sanitized.date, sanitized.projectId)
        val posted = db.withTransaction {
            if (dao.getTransactionById(sanitized.id) != null) return@withTransaction null
            val now = System.currentTimeMillis()
            val t = sanitized.withResolvedAccountIds().copy(updatedAt = now, createdAt = if (sanitized.createdAt == 0L) now else sanitized.createdAt)
            if (approved != null) {
                val matches = app.fynlo.logic.DuplicateReview(dao.getAllTransactionsList()).matches(t)
                require(matches.all { it.key in approved }) {
                    "A similar transaction appeared. Review the entries again before saving."
                }
            }
            dao.insertTransaction(t)
            // Record the resolved account and direction for each balance change.
            val srcTag = app.fynlo.logic.BalanceAuditLog.Source.MANUAL_TXN
            val note   = "Add ${transaction.type.lowercase()} \"${transaction.desc.take(28)}\""
            // C03b Stage #1b-1: use `t` (post-resolver) here — its
            // fromAcctId / toAcctId are populated for rows with a matching
            // account, so the balance update is rename-safe.
            when (transaction.type.lowercase()) {
                "expense"  -> {
                    applyAccountDelta(t.fromAcctId, t.fromAcct, -t.amount)
                    app.fynlo.logic.BalanceAuditLog.record(srcTag, t.fromAcct, -t.amount, note)
                }
                "income"   -> {
                    applyAccountDelta(t.toAcctId, t.toAcct, t.amount)
                    app.fynlo.logic.BalanceAuditLog.record(srcTag, t.toAcct, t.amount, note)
                }
                "transfer" -> {
                    applyAccountDelta(t.fromAcctId, t.fromAcct, -t.amount)
                    applyAccountDelta(t.toAcctId,   t.toAcct,    t.amount)
                    app.fynlo.logic.BalanceAuditLog.record(srcTag, t.fromAcct, -t.amount, "$note (out)")
                    app.fynlo.logic.BalanceAuditLog.record(srcTag, t.toAcct,    t.amount, "$note (in)")
                }
            }
            recordAudit(
                action = "CREATE",
                entityType = "transaction",
                entityId = t.id,
                title = "Transaction added: ${t.category}",
                afterValue = t.auditSummary(),
                amountDelta = when (t.type.lowercase()) {
                    "expense" -> -t.amount
                    "income" -> t.amount
                    else -> 0.0
                },
                accountName = listOf(t.fromAcct, t.toAcct).filter { it.isNotBlank() }.joinToString(" -> "),
                projectId = t.projectId,
            )
            recordUndo(
                action = "CREATE",
                entityType = "transaction",
                entityId = t.id,
                title = "Undo added ${t.category}",
                afterJson = undoJson.encodeToString(t),
                projectId = t.projectId,
            )
            t
        } ?: return
        sync { setTransaction(posted) }
        Analytics.transactionAdded(type = transaction.type, category = transaction.category)
        // Sync AFTER withTransaction commits so we push the updated balance
        syncTouchedAccounts(listOf(posted))
    }
    suspend fun editTransaction(old: Transaction, newRaw: Transaction) {
        if (old.isGeneratedJournalEntry()) return
        require(!old.isLinkedFunding() && !newRaw.isLinkedFunding()) {
            "Change this entry from its original loan, debt or investment."
        }
        app.fynlo.logic.repaymentMetadataEdit(old, newRaw)?.let { metadata ->
            requireOpenDate(old.date, old.projectId)
            val saved = metadata.copy(updatedAt = System.currentTimeMillis())
            db.withTransaction {
                require(dao.getTransactionById(old.id) == old) { "This entry changed. Reopen it before saving." }
                dao.insertTransaction(saved)
                recordAudit(action = "EDIT", entityType = "transaction", entityId = saved.id,
                    title = "Payment description updated", beforeValue = old.auditSummary(), afterValue = saved.auditSummary(),
                    amountDelta = 0.0, projectId = saved.projectId,
                    reason = "Description and notes only. Payment and account balances unchanged.")
                recordUndo(action = "EDIT", entityType = "transaction", entityId = saved.id,
                    title = "Undo payment description", beforeJson = undoJson.encodeToString(old),
                    afterJson = undoJson.encodeToString(saved), projectId = saved.projectId)
            }
            sync { setTransaction(saved) }
            return
        }
        // C03a Stage 2: scrub forbidden literal categories from the new
        // value before applying the edit. `old` is read-only — its
        // category is just used for the old-side Payment-row lookup and
        // doesn't get re-written, so no sanitization needed there.
        // C03b Stage #1a: resolve account-name strings into ids on the
        // new value so the edit refreshes the immutable mirror.
        require(old.id == newRaw.id && old.projectId == newRaw.projectId && !newRaw.isGeneratedJournalEntry()) {
            "Reopen this transaction before editing."
        }
        requireOpenDate(old.date, old.projectId)
        requireOpenDate(newRaw.date, newRaw.projectId)
        val new = db.withTransaction {
            require(dao.getTransactionById(old.id) == old) { "This entry changed. Reopen it before saving." }
            val new = TransactionValidator.sanitize(newRaw).withResolvedAccountIds().copy(updatedAt = System.currentTimeMillis())
            // 3.2.72 — audit log for both halves of the edit (reverse + apply).
            val revTag = app.fynlo.logic.BalanceAuditLog.Source.EDIT_TXN_REVERSE
            val appTag = app.fynlo.logic.BalanceAuditLog.Source.EDIT_TXN_APPLY
            val oldDesc = old.desc.take(28)
            val newDesc = new.desc.take(28)

            // 1. Reverse old transaction effect (id-keyed via Stage #1b-1).
            when (old.type.lowercase()) {
                "expense"  -> {
                    applyAccountDelta(old.fromAcctId, old.fromAcct,  old.amount)
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(revTag, old.fromAcct,  old.amount, "Reverse old expense \"$oldDesc\"")
                }
                "income"   -> {
                    applyAccountDelta(old.toAcctId, old.toAcct,   -old.amount)
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(revTag, old.toAcct,   -old.amount, "Reverse old income \"$oldDesc\"")
                }
                "transfer" -> {
                    applyAccountDelta(old.fromAcctId, old.fromAcct,  old.amount)
                    applyAccountDelta(old.toAcctId,   old.toAcct,   -old.amount)
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(revTag, old.fromAcct,  old.amount, "Reverse old transfer out \"$oldDesc\"")
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(revTag, old.toAcct,   -old.amount, "Reverse old transfer in \"$oldDesc\"")
                }
            }

            // 2. Apply new transaction effect (id-keyed via Stage #1b-1).
            when (new.type.lowercase()) {
                "expense"  -> {
                    applyAccountDelta(new.fromAcctId, new.fromAcct, -new.amount)
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(appTag, new.fromAcct, -new.amount, "Apply new expense \"$newDesc\"")
                }
                "income"   -> {
                    applyAccountDelta(new.toAcctId, new.toAcct,    new.amount)
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(appTag, new.toAcct,    new.amount, "Apply new income \"$newDesc\"")
                }
                "transfer" -> {
                    applyAccountDelta(new.fromAcctId, new.fromAcct, -new.amount)
                    applyAccountDelta(new.toAcctId,   new.toAcct,    new.amount)
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(appTag, new.fromAcct, -new.amount, "Apply new transfer out \"$newDesc\"")
                    if (!simulation) app.fynlo.logic.BalanceAuditLog.record(appTag, new.toAcct,    new.amount, "Apply new transfer in \"$newDesc\"")
                }
            }

            dao.insertTransaction(new)
            recordAudit(
                action = "EDIT",
                entityType = "transaction",
                entityId = new.id,
                title = "Transaction edited: ${new.category}",
                beforeValue = old.auditSummary(),
                afterValue = new.auditSummary(),
                amountDelta = when (new.type.lowercase()) {
                    "expense" -> -new.amount
                    "income" -> new.amount
                    else -> 0.0
                } - when (old.type.lowercase()) {
                    "expense" -> -old.amount
                    "income" -> old.amount
                    else -> 0.0
                },
                accountName = listOf(new.fromAcct, new.toAcct).filter { it.isNotBlank() }.joinToString(" -> "),
                projectId = new.projectId,
            )
            recordUndo(
                action = "EDIT",
                entityType = "transaction",
                entityId = new.id,
                title = "Undo edited ${new.category}",
                beforeJson = undoJson.encodeToString(old),
                afterJson = undoJson.encodeToString(new),
                projectId = new.projectId,
            )
            new
        }
        sync { setTransaction(new) }
        syncTouchedAccounts(listOf(old, new))
    }

    suspend fun deleteTransaction(transaction: Transaction) {
        requireOpenDate(transaction.date, transaction.projectId)
        var deleted: Transaction?= null
        db.withTransaction {
            val current = dao.getTransactionById(transaction.id) ?: return@withTransaction
            if (current.isGeneratedJournalEntry()) return@withTransaction
            require(current == transaction) { "This transaction changed. Reopen it before deleting." }
            require(!current.isLinkedFunding()) { "Change this entry from its original loan, debt or investment." }
            // 3.2.72 — audit-log every reversal so a delete shows up in the
            // diagnostic timeline.
            val delTag = app.fynlo.logic.BalanceAuditLog.Source.DELETE_TXN
            val delNote = "Delete ${current.type.lowercase()} \"${current.desc.take(28)}\""

            // Guard: only reverse balance if account name is non-blank.
            // C03b Stage #1b-1: id-keyed (with name fallback for orphans).
            when (current.type.lowercase()) {
                "expense"  -> if (current.fromAcct.isNotBlank()) {
                    applyAccountDelta(current.fromAcctId, current.fromAcct,  current.amount)
                    app.fynlo.logic.BalanceAuditLog.record(delTag, current.fromAcct,  current.amount, delNote)
                }
                "income"   -> if (current.toAcct.isNotBlank()) {
                    applyAccountDelta(current.toAcctId, current.toAcct,   -current.amount)
                    app.fynlo.logic.BalanceAuditLog.record(delTag, current.toAcct,   -current.amount, delNote)
                }
                "transfer" -> {
                    if (current.fromAcct.isNotBlank()) {
                        applyAccountDelta(current.fromAcctId, current.fromAcct,  current.amount)
                        app.fynlo.logic.BalanceAuditLog.record(delTag, current.fromAcct,  current.amount, "$delNote (out)")
                    }
                    if (current.toAcct.isNotBlank()) {
                        applyAccountDelta(current.toAcctId, current.toAcct,   -current.amount)
                        app.fynlo.logic.BalanceAuditLog.record(delTag, current.toAcct,   -current.amount, "$delNote (in)")
                    }
                }
            }
            // Handle payment reversals if transaction belongs to a loan/debt.
            // IMPORTANT: also delete the Payment record from payments table so that
            // rebuildBorrowerPaidFromPayments() recalculates correctly on next startup.
            if (current.category == "Loan Repayment" && current.ref.isNotBlank()) {
                val matchingPayment = requireNotNull(dao.getPaymentsForLoanOnce(current.ref)
                    .singleOrNull {
                        it.projectId == current.projectId && it.amount == current.amount && it.date == current.date &&
                            (!current.id.startsWith("loan-payment-") || current.id == "loan-payment-${it.id}")
                    }) {
                    "This receipt cannot be matched to one payment. Check the loan history first."
                }
                dao.deletePayment(matchingPayment)
                tombstoneRemoteDoc("payments", matchingPayment.id)
                sync { deletePayment(matchingPayment.id) }
                resplitBorrowerPaymentsInDb(current.ref)
                dao.rebuildBorrowerPaidFromPayments()
                val b = dao.getBorrowerById(current.ref)
                sync { b?.let { setBorrower(it) } }
            } else if (current.category == "Debt Repayment" && current.ref.isNotBlank()) {
                val matchingPayment = requireNotNull(dao.getDebtPaymentsForDebtOnce(current.ref)
                    .singleOrNull {
                        it.projectId == current.projectId && it.amount == current.amount && it.date == current.date &&
                            (!current.id.startsWith("debt-payment-") || current.id == "debt-payment-${it.id}") &&
                            !it.id.startsWith("external-")
                    }) {
                    "This receipt cannot be matched to one payment. Check the debt history first."
                }
                val interest = app.fynlo.logic.InterestPolicy.debtPaymentInterestAmount(matchingPayment)
                val journals = dao.getTransactionsByRef(current.ref).filter {
                    it.isGeneratedJournalEntry() && it.category == "Interest Expense" &&
                        it.date == current.date && it.amount == interest && it.projectId == current.projectId &&
                        if (current.id.startsWith("debt-payment-")) it.id == "debt-interest-${matchingPayment.id}"
                        else !it.id.startsWith("debt-interest-")
                }
                require(journals.size <= 1) { "Check matching interest entries in the debt history first." }
                journals.forEach {
                    dao.deleteTransaction(it)
                    tombstoneRemoteDoc("transactions", it.id)
                    sync { deleteTransaction(it.id) }
                }
                dao.deleteDebtPayment(matchingPayment)
                tombstoneRemoteDoc("debt_payments", matchingPayment.id)
                sync { deleteDebtPayment(matchingPayment.id) }
                resplitDebtPaymentsInDb(current.ref)
                dao.rebuildDebtPaidFromDebtPayments()
                val d = dao.getDebtById(current.ref)
                sync { d?.let { setDebt(it) } }
            }

            dao.deleteTransaction(current)
            tombstoneRemoteDoc("transactions", current.id)
            recordAudit(
                action = "DELETE",
                entityType = "transaction",
                entityId = current.id,
                title = "Transaction deleted: ${current.category}",
                beforeValue = current.auditSummary(),
                amountDelta = when (current.type.lowercase()) {
                    "expense" -> current.amount
                    "income" -> -current.amount
                    else -> 0.0
                },
                accountName = listOf(current.fromAcct, current.toAcct).filter { it.isNotBlank() }.joinToString(" -> "),
                projectId = current.projectId,
            )
            if (!current.isLinkedRepayment()) recordUndo(
                action = "DELETE",
                entityType = "transaction",
                entityId = current.id,
                title = "Undo deleted ${current.category}",
                beforeJson = undoJson.encodeToString(current),
                projectId = current.projectId,
            )
            deleted = current
        }
        val current = deleted ?: return
        syncTouchedAccounts(listOf(current))
        sync { deleteTransaction(current.id) }
    }
    suspend fun insertBorrower(borrower: Borrower) = insertBorrowerWithSource(borrower, "Personal Cash")

    suspend fun updateBorrower(borrower: Borrower) {
        updateBorrowerWithSource(borrower, borrower.sourceAccount)
    }

    suspend fun updateBorrowerWithSource(borrower: Borrower, sourceAccount: String) {
        requirePositivePrincipal(borrower.amount)
        requireOpenDate(borrower.date, borrower.projectId)
        val before = dao.getBorrowerById(borrower.id)
        val now = System.currentTimeMillis()
        var oldSource = ""
        var newSource = ""
        var updatedBorrower: Borrower?= null
        var updatedFundingTxn: Transaction?= null
        var paymentsNeedingReview: List<Payment> = emptyList()
        db.withTransaction {
            val fundingTxn = dao.getTransactionsByRef(borrower.id)
                .firstOrNull { it.category == "Lending" && it.type.equals("Expense", ignoreCase = true) }
            oldSource = fundingTxn?.fromAcct ?: before?.sourceAccount.orEmpty()
            newSource = sourceAccount.ifBlank { oldSource.ifBlank { before?.sourceAccount.orEmpty() } }
            val newSourceId = if (fundingTxn == null) "" else dao.requireAccount(newSource, borrower.projectId,
                fundingTxn.fromAcctId.takeIf { newSource == oldSource }.orEmpty()).id
            val b = borrower.copy(sourceAccount = newSource, updatedAt = now)
            dao.insertBorrower(b)
            if (before != null && fundingTxn != null) {
                applyAccountDelta(fundingTxn.fromAcctId, fundingTxn.fromAcct, fundingTxn.amount)
                applyAccountDelta(newSourceId, newSource, -b.amount)
                val fundingUpdate = fundingTxn.copy(
                    date = b.date,
                    amount = b.amount,
                    fromAcct = newSource,
                    fromAcctId = newSourceId,
                    category = "Lending",
                    desc = "Lent to ${b.name}",
                    notes = b.notes,
                    projectId = b.projectId,
                    updatedAt = now,
                )
                updatedFundingTxn = fundingUpdate
                dao.insertTransaction(fundingUpdate)
            }
            recordAudit(
                action = "EDIT",
                entityType = "loan",
                entityId = b.id,
                title = "Loan edited: ${b.name}",
                beforeValue = before?.let { "${it.name}:${it.amount}:paid=${it.paid}:source=${it.sourceAccount}:status=${it.status}" } ?: "",
                afterValue = "${b.name}:${b.amount}:paid=${b.paid}:source=${b.sourceAccount}:status=${b.status}",
                amountDelta = b.amount - (before?.amount ?: b.amount),
                accountName = b.sourceAccount,
                projectId = b.projectId,
            )
            if (before != null && before.date != b.date) {
                paymentsNeedingReview = dao.getPaymentsForLoanOnce(b.id)
                    .filter { payment ->
                        val interest = app.fynlo.logic.InterestPolicy.paymentInterestAmount(payment)
                        app.fynlo.logic.InterestPolicy.isStaleCurrentPeriodInterest(
                            allocationType = payment.interestAllocationType,
                            interestAmount = interest,
                            periodStartDate = payment.interestPeriodStartDate,
                            currentStartDate = b.date,
                        )
                    }
                    .map { payment ->
                        payment.copy(
                            interestAllocationType = app.fynlo.logic.InterestPolicy.UNKNOWN_REVIEW,
                            updatedAt = now,
                        )
                    }
                paymentsNeedingReview.forEach { dao.insertPayment(it) }
            }
            // Paid totals are derived from payment rows. Rebuild after edits so
            // changing a loan date cannot keep stale interest-window totals from
            // the previous date or from a pre-repair UI snapshot.
            dao.rebuildBorrowerPaidFromPayments()
            updatedBorrower = dao.getBorrowerById(b.id) ?: b
        }
        sync {
            updatedBorrower?.let { setBorrower(it) }
            updatedFundingTxn?.let { setTransaction(it) }
            paymentsNeedingReview.forEach { setPayment(it) }
        }
        if (oldSource.isNotBlank()) syncAccountByName(oldSource)
        if (newSource.isNotBlank() && newSource != oldSource) syncAccountByName(newSource)
    }

    suspend fun updateDebt(debt: Debt) {
        val existingDestination = dao.getTransactionsByRef(debt.id)
            .firstOrNull { it.category == "Debt Received" && it.type.equals("Income", ignoreCase = true) }
            ?.toAcct.orEmpty()
        updateDebtWithDestination(debt, existingDestination)
    }

    suspend fun updateDebtWithDestination(debt: Debt, requestedDestinationAccount: String) {
        requirePositivePrincipal(debt.amount)
        requireOpenDate(debt.date, debt.projectId)
        var destinationAccount = ""
        var oldDestinationAccount = ""
        var updatedFundingTxn: Transaction?= null
        var debtPaymentsNeedingReview: List<DebtPayment> = emptyList()
        val before = dao.getDebtById(debt.id)
        val now = System.currentTimeMillis()
        val d = debt.copy(updatedAt = now)
        db.withTransaction {
            val fundingTxn = dao.getTransactionsByRef(d.id)
                .firstOrNull { it.category == "Debt Received" && it.type.equals("Income", ignoreCase = true) }
            oldDestinationAccount = fundingTxn?.toAcct.orEmpty()
            destinationAccount = requestedDestinationAccount.ifBlank { oldDestinationAccount }
            val destinationAccountId = if (fundingTxn == null) "" else dao.requireAccount(destinationAccount, debt.projectId,
                fundingTxn.toAcctId.takeIf { destinationAccount == oldDestinationAccount }.orEmpty()).id
            dao.insertDebt(d)
            if (fundingTxn != null) {
                if (before != null) {
                    applyAccountDelta(fundingTxn.toAcctId, fundingTxn.toAcct, -fundingTxn.amount)
                    applyAccountDelta(destinationAccountId, destinationAccount, d.amount)
                }
                val fundingUpdate = fundingTxn.copy(
                    date = d.date,
                    amount = d.amount,
                    toAcct = destinationAccount,
                    toAcctId = destinationAccountId,
                    category = "Debt Received",
                    desc = "Loan received from ${d.name}",
                    notes = d.notes,
                    projectId = d.projectId,
                    updatedAt = now,
                )
                updatedFundingTxn = fundingUpdate
                dao.insertTransaction(fundingUpdate)
            }
            recordAudit(
                action = "EDIT",
                entityType = "debt",
                entityId = d.id,
                title = "Debt edited: ${d.name}",
                beforeValue = before?.let { "${it.name}:${it.amount}:paid=${it.paid}:status=${it.status}" } ?: "",
                afterValue = "${d.name}:${d.amount}:paid=${d.paid}:status=${d.status}:to=$destinationAccount",
                amountDelta = d.amount - (before?.amount ?: d.amount),
                accountName = destinationAccount,
                projectId = d.projectId,
            )
            if (before != null && before.date != d.date) {
                debtPaymentsNeedingReview = dao.getDebtPaymentsForDebtOnce(d.id)
                    .filter { payment ->
                        val interest = app.fynlo.logic.InterestPolicy.debtPaymentInterestAmount(payment)
                        app.fynlo.logic.InterestPolicy.isStaleCurrentPeriodInterest(
                            allocationType = payment.interestAllocationType,
                            interestAmount = interest,
                            periodStartDate = payment.interestPeriodStartDate,
                            currentStartDate = d.date,
                        )
                    }
                    .map { payment ->
                        payment.copy(
                            interestAllocationType = app.fynlo.logic.InterestPolicy.UNKNOWN_REVIEW,
                            updatedAt = now,
                        )
                    }
                debtPaymentsNeedingReview.forEach { dao.insertDebtPayment(it) }
            }
            // Same derived-field rule as borrowers: debt paid totals belong to
            // debt payment rows, not to the edit form payload.
            dao.rebuildDebtPaidFromDebtPayments()
        }
        val updatedDebt = dao.getDebtById(d.id) ?: d
        sync {
            setDebt(updatedDebt)
            updatedFundingTxn?.let { setTransaction(it) }
            debtPaymentsNeedingReview.forEach { setDebtPayment(it) }
        }
        if (oldDestinationAccount.isNotBlank()) syncAccountByName(oldDestinationAccount)
        if (destinationAccount.isNotBlank()) syncAccountByName(destinationAccount)
    }
    /**
     * C03b Stage #3 (3.2.90) — find a Person by phone, or create one and
     * return its id. The dedup spine for borrowers/debts: every loan to
     * the same phone number links to ONE Person. Empty-phone callers
     * get `""` back (can't dedup safely on name alone — the user has to
     * link manually via the People screen).
     *
     * Side effect: when creating, the new Person row is also pushed to
     * Firestore via the same sync path borrowers/debts use.
     */
    private suspend fun findOrCreatePersonId(name: String, phone: String, projectId: String): String {
        if (phone.isBlank()) return ""
        dao.getPersonByPhone(phone)?.let { return it.id }
        val now = System.currentTimeMillis()
        val newPerson = Person(
            id        = app.fynlo.logic.Ids.newId(),
            name      = name,
            phone     = phone,
            type      = "Individual",
            notes     = "",
            projectId = projectId,
            updatedAt = now,
            createdAt = now,
        )
        dao.insertPerson(newPerson)
        sync { setPerson(newPerson) }
        return newPerson.id
    }

    suspend fun insertBorrowerWithSource(borrower: Borrower, sourceAccount: String, projectId: String = borrower.projectId) {
        requirePositivePrincipal(borrower.amount)
        requireOpenDate(borrower.date, projectId)
        db.withTransaction {
            if (dao.getBorrowerById(borrower.id) != null) return@withTransaction
            val now = System.currentTimeMillis()
            // C03b Stage #3: resolve peopleId at write time so subsequent
            // loans to the same phone aggregate under one Person record.
            val resolvedPeopleId =
                if (borrower.peopleId.isNotEmpty()) borrower.peopleId
                else findOrCreatePersonId(borrower.name, borrower.phone, projectId)
            val b = borrower.copy(
                projectId = projectId,
                peopleId  = resolvedPeopleId,
                updatedAt = now,
                createdAt = if (borrower.createdAt == 0L) now else borrower.createdAt,
            )
            val bWithSource = b.copy(sourceAccount = sourceAccount)
            dao.insertBorrower(bWithSource)
            val sourceAccountId = dao.requireAccount(sourceAccount, projectId).id
            applyAccountDelta(sourceAccountId, sourceAccount, -borrower.amount)
            val t = Transaction(app.fynlo.logic.Ids.newId(), borrower.date, "Expense", borrower.amount, fromAcct = sourceAccount, fromAcctId = sourceAccountId, category = "Lending", desc = "Lent to ${borrower.name}", ref = borrower.id, notes = borrower.notes, projectId = projectId, updatedAt = now, createdAt = now)
            dao.insertTransaction(t)
            recordAudit(
                action = "CREATE",
                entityType = "loan",
                entityId = bWithSource.id,
                title = "Loan created: ${bWithSource.name}",
                afterValue = "lent=${bWithSource.amount}:from=$sourceAccount:txn=${t.id}",
                amountDelta = -bWithSource.amount,
                accountName = sourceAccount,
                projectId = projectId,
            )
            recordUndo(
                action = "CREATE",
                entityType = "loan",
                entityId = bWithSource.id,
                title = "Create loan: ${bWithSource.name}",
                afterJson = undoJson.encodeToString(LoanUndoBundle(borrower = bWithSource, transactions = listOf(t))),
                projectId = projectId,
            )
            sync { setBorrower(bWithSource); setTransaction(t) }
        }
        Analytics.loanCreated(hasInterest = borrower.rate > 0.0)
        syncAccountByName(sourceAccount)
    }
    suspend fun deleteBorrower(borrower: Borrower) {
        requireOpenDate(borrower.date, borrower.projectId)
        var linkedTxns = emptyList<Transaction>()
        var linkedPayments = emptyList<Payment>()
        db.withTransaction {
            val current = dao.getBorrowerById(borrower.id) ?: return@withTransaction
            val byRef = dao.getTransactionsByRef(current.id)
            val legacy = if (byRef.any { it.category == "Lending" }) emptyList() else
                dao.getTransactionsByDesc("Lent to ${current.name}").filter {
                    it.ref.isBlank() && it.category == "Lending" &&
                        ProjectScope.belongsToSelectedProject(it.projectId, current.projectId)
                }
            require(legacy.isEmpty() || (legacy.size == 1 && legacy.single().date == current.date &&
                legacy.single().amount == current.amount && dao.getSnapshotBorrowers().count {
                    it.name == current.name && it.date == current.date && it.amount == current.amount &&
                        ProjectScope.belongsToSelectedProject(it.projectId, current.projectId)
                } == 1)) { "Check the original lending entry before deleting this loan." }
            linkedTxns = byRef + legacy
            linkedTxns.forEach { txn ->
                requireOpenDate(txn.date, txn.projectId)
                reverseTransactionBalance(txn)
                dao.deleteTransaction(txn)
                tombstoneRemoteDoc("transactions", txn.id)
            }
            linkedPayments = dao.getPaymentsForLoanOnce(borrower.id)
            linkedPayments.forEach { p ->
                dao.deletePayment(p)
                tombstoneRemoteDoc("payments", p.id)
            }
            recordUndo(
                action = "DELETE",
                entityType = "loan",
                entityId = borrower.id,
                title = "Delete loan: ${borrower.name}",
                beforeJson = undoJson.encodeToString(
                    LoanUndoBundle(
                        borrower = current,
                        transactions = linkedTxns,
                        payments = linkedPayments,
                    )
                ),
                projectId = borrower.projectId,
            )
            dao.deleteBorrower(borrower)
            tombstoneRemoteDoc("borrowers", borrower.id)
            recordAudit(
                action = "DELETE",
                entityType = "loan",
                entityId = borrower.id,
                title = "Loan deleted: ${borrower.name}",
                beforeValue = "lent=${borrower.amount}:paid=${borrower.paid}:source=${borrower.sourceAccount}",
                amountDelta = borrower.amount,
                accountName = borrower.sourceAccount,
                projectId = borrower.projectId,
            )
        }
        linkedTxns.forEach { sync { deleteTransaction(it.id) } }
        linkedPayments.forEach { sync { deletePayment(it.id) } }
        sync { deleteBorrower(borrower.id) }
        linkedTxns.map { it.fromAcct }.filter { it.isNotBlank() }.distinct().forEach { syncAccountByName(it) }
        linkedTxns.map { it.toAcct   }.filter { it.isNotBlank() }.distinct().forEach { syncAccountByName(it) }
    }
    /**
     * Recalculates all account balances from scratch by summing every transaction.
     * Fixes balances that got out of sync due to failed/partial deletes.
     */
    // ─── Fix double-counted paid field (safe to run on every startup) ────────
    suspend fun fixPaidDoubleCount() {
        // Backfill sourceAccount for borrowers that don't have it set yet
        dao.backfillBorrowerSourceAccount()
        // Rebuild paid, paidPrincipal, paidInterest from the payments table (source of truth).
        // This fixes any corruption from previous migrations that used the wrong
        // denormalized fields as the source.
        dao.rebuildBorrowerPaidFromPayments()
        dao.rebuildDebtPaidFromDebtPayments()
    }

    /**
     * Legacy interest rows created before period-aware payments used
     * UNKNOWN_REVIEW as a safe default. This repair only labels rows when the
     * date evidence is deterministic; it never changes amount, principal,
     * interest, account balances, or transaction rows.
     */
    suspend fun repairLegacyInterestReviewRows(): Int {
        val loanRows = dao.getAllPayments().first()
        val debtRows = dao.getAllDebtPayments().first()
        val borrowers = dao.getAllBorrowers().first().associateBy { it.id }
        val debts = dao.getAllDebts().first().associateBy { it.id }
        val repairedPayments = mutableListOf<Payment>()
        val repairedDebtPayments = mutableListOf<DebtPayment>()
        val now = System.currentTimeMillis()

        fun isReview(allocation: String): Boolean =
            allocation.isBlank() || allocation == app.fynlo.logic.InterestPolicy.UNKNOWN_REVIEW

        fun parseDate(value: String): LocalDate? =
            runCatching { LocalDate.parse(value, DateTimeFormatter.ofPattern("yyyy-MM-dd")) }.getOrNull()

        fun oldPeriodRange(
            loanStart: String,
            paymentDate: String,
            periodStart: String,
            periodEnd: String,
        ): Pair<String, String> {
            val startDate = parseDate(loanStart)
            val payment = parseDate(paymentDate)
            val existingEnd = parseDate(periodEnd)
            val safeEnd = when {
                startDate != null && existingEnd != null && !existingEnd.isBefore(startDate) -> startDate.minusDays(1)
                startDate != null && payment != null && !payment.isBefore(startDate) -> startDate.minusDays(1)
                existingEnd != null -> existingEnd
                payment != null -> payment
                else -> null
            }
            return periodStart to (safeEnd?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")) ?: periodEnd)
        }

        fun classifyInterest(
            startDate: String,
            paymentDate: String,
            periodStartDate: String,
            periodEndDate: String,
            interest: Double,
            accruedAtPayment: Double,
        ): Triple<String, String, String>? {
            if (interest <= 0.01) return null
            val start = parseDate(startDate)
            val payment = parseDate(paymentDate)
            val periodStart = parseDate(periodStartDate)
            val periodEnd = parseDate(periodEndDate)
            val beforeStart = start != null && payment != null && payment.isBefore(start)
            val periodStartsBeforeCurrent = start != null && periodStart != null && periodStart.isBefore(start)
            val periodEndsBeforeCurrent = start != null && periodEnd != null && periodEnd.isBefore(start)
            return when {
                beforeStart || periodStartsBeforeCurrent || periodEndsBeforeCurrent -> {
                    val (safeStart, safeEnd) = oldPeriodRange(startDate, paymentDate, periodStartDate, periodEndDate)
                    Triple(app.fynlo.logic.InterestPolicy.OLD_PERIOD_INTEREST, safeStart, safeEnd)
                }
                periodStartDate.isNotBlank() -> {
                    Triple(app.fynlo.logic.InterestPolicy.CURRENT_PERIOD_INTEREST, periodStartDate, periodEndDate.ifBlank { paymentDate })
                }
                interest <= accruedAtPayment + 1.0 -> {
                    Triple(app.fynlo.logic.InterestPolicy.CURRENT_PERIOD_INTEREST, startDate, paymentDate)
                }
                else -> {
                    Triple(app.fynlo.logic.InterestPolicy.EXTRA_INTEREST, "", "")
                }
            }
        }

        db.withTransaction {
            loanRows.forEach { payment ->
                val borrower = borrowers[payment.loanId] ?: return@forEach
                val interest = app.fynlo.logic.InterestPolicy.paymentInterestAmount(payment)
                if (!isReview(payment.interestAllocationType) || interest <= 0.01) return@forEach
                val accruedAtPayment = app.fynlo.logic.InterestPolicy.accruedForBorrower(borrower, payment.date)
                val classified = classifyInterest(
                    startDate = borrower.date,
                    paymentDate = payment.date,
                    periodStartDate = payment.interestPeriodStartDate,
                    periodEndDate = payment.interestPeriodEndDate,
                    interest = interest,
                    accruedAtPayment = accruedAtPayment,
                ) ?: return@forEach
                val repaired = payment.copy(
                    interestAllocationType = classified.first,
                    interestPeriodStartDate = classified.second,
                    interestPeriodEndDate = classified.third,
                    updatedAt = now,
                )
                if (repaired != payment) {
                    dao.insertPayment(repaired)
                    repairedPayments += repaired
                }
            }

            debtRows.forEach { payment ->
                val debt = debts[payment.debtId] ?: return@forEach
                val interest = app.fynlo.logic.InterestPolicy.debtPaymentInterestAmount(payment)
                if (!isReview(payment.interestAllocationType) || interest <= 0.01) return@forEach
                val accruedAtPayment = app.fynlo.logic.InterestPolicy.accruedForDebt(debt, payment.date)
                val classified = classifyInterest(
                    startDate = debt.date,
                    paymentDate = payment.date,
                    periodStartDate = payment.interestPeriodStartDate,
                    periodEndDate = payment.interestPeriodEndDate,
                    interest = interest,
                    accruedAtPayment = accruedAtPayment,
                ) ?: return@forEach
                val repaired = payment.copy(
                    interestAllocationType = classified.first,
                    interestPeriodStartDate = classified.second,
                    interestPeriodEndDate = classified.third,
                    updatedAt = now,
                )
                if (repaired != payment) {
                    dao.insertDebtPayment(repaired)
                    repairedDebtPayments += repaired
                }
            }
            dao.rebuildBorrowerPaidFromPayments()
            dao.rebuildDebtPaidFromDebtPayments()
        }

        repairedPayments.forEach { payment -> sync { setPayment(payment) } }
        repairedDebtPayments.forEach { payment -> sync { setDebtPayment(payment) } }
        return repairedPayments.size + repairedDebtPayments.size
    }

    suspend fun repairDeletedAuditResidue(): Int {
        val latestDeleteByEntity = dao.getAllAuditEventsOnce()
            .filter { it.action == "DELETE" && it.entityId.isNotBlank() }
            .groupBy { it.entityType to it.entityId }
            .mapValues { (_, events) -> events.maxOf { it.timestamp } }

        val deletedLoanIds = latestDeleteByEntity.keys
            .filter { it.first == "loan" }
            .map { it.second }
            .toSet()
        val deletedDebtIds = latestDeleteByEntity.keys
            .filter { it.first == "debt" }
            .map { it.second }
            .toSet()
        val deletedTransactionIds = latestDeleteByEntity.keys
            .filter { it.first == "transaction" }
            .map { it.second }
            .toSet()

        val remoteTransactions = mutableSetOf<String>()
        val remotePayments = mutableSetOf<String>()
        val remoteDebtPayments = mutableSetOf<String>()
        val remoteBorrowers = mutableSetOf<String>()
        val remoteDebts = mutableSetOf<String>()
        var repaired = 0

        db.withTransaction {
            deletedTransactionIds.forEach { id ->
                val deletedAt = latestDeleteByEntity["transaction" to id] ?: return@forEach
                val txn = dao.getTransactionById(id)
                if (txn != null && txn.updatedAt <= deletedAt) {
                    dao.deleteTransaction(txn)
                    repaired++
                }
                tombstoneRemoteDoc("transactions", id)
                remoteTransactions += id
            }

            deletedLoanIds.forEach { id ->
                val deletedAt = latestDeleteByEntity["loan" to id] ?: return@forEach
                dao.getTransactionsByRef(id).forEach { txn ->
                    if (txn.updatedAt <= deletedAt) {
                        dao.deleteTransaction(txn)
                        tombstoneRemoteDoc("transactions", txn.id)
                        remoteTransactions += txn.id
                        repaired++
                    }
                }
                dao.getPaymentsForLoanOnce(id).forEach { payment ->
                    if (payment.updatedAt <= deletedAt) {
                        dao.deletePayment(payment)
                        tombstoneRemoteDoc("payments", payment.id)
                        remotePayments += payment.id
                        repaired++
                    }
                }
                dao.getBorrowerById(id)?.let { borrower ->
                    if (borrower.updatedAt <= deletedAt) {
                        dao.deleteBorrower(borrower)
                        repaired++
                    }
                }
                tombstoneRemoteDoc("borrowers", id)
                remoteBorrowers += id
            }

            deletedDebtIds.forEach { id ->
                val deletedAt = latestDeleteByEntity["debt" to id] ?: return@forEach
                dao.getTransactionsByRef(id).forEach { txn ->
                    if (txn.updatedAt <= deletedAt) {
                        dao.deleteTransaction(txn)
                        tombstoneRemoteDoc("transactions", txn.id)
                        remoteTransactions += txn.id
                        repaired++
                    }
                }
                dao.getDebtPaymentsForDebtOnce(id).forEach { payment ->
                    if (payment.updatedAt <= deletedAt) {
                        dao.deleteDebtPayment(payment)
                        tombstoneRemoteDoc("debt_payments", payment.id)
                        remoteDebtPayments += payment.id
                        repaired++
                    }
                }
                dao.getDebtById(id)?.let { debt ->
                    if (debt.updatedAt <= deletedAt) {
                        dao.deleteDebt(debt)
                        repaired++
                    }
                }
                tombstoneRemoteDoc("debts", id)
                remoteDebts += id
            }

            dao.rebuildBorrowerPaidFromPayments()
            dao.rebuildDebtPaidFromDebtPayments()
        }

        remoteTransactions.forEach { sync { deleteTransaction(it) } }
        remotePayments.forEach { sync { deletePayment(it) } }
        remoteDebtPayments.forEach { sync { deleteDebtPayment(it) } }
        remoteBorrowers.forEach { sync { deleteBorrower(it) } }
        remoteDebts.forEach { sync { deleteDebt(it) } }
        return repaired
    }

    /**
     * Legacy debt-funded investments used to create an Investment/Transfer
     * transaction for traceability. That is fine when it is only a journal
     * row, but any row whose from/to values happen to be real accounts can
     * distort cash balances during later edits or manual recalculation.
     *
     * Convert those old rows into explicit journal-only trace rows and reverse
     * the account movement once. The conversion is one-way: after type becomes
     * Info and account columns are blank, this method will not match it again.
     */
    suspend fun repairDebtFundedInvestmentTransferTraces(): Int {
        val accounts = dao.getAllAccountsList()
        val accountNames = accounts.map { it.name }.toSet()
        val accountIds = accounts.map { it.id }.toSet()
        val investments = dao.getAllInvestments().first()
            .filter { it.sourceType in setOf("existing_debt", "new_loan") && it.linkedDebtId.isNotBlank() }
        val transactions = dao.getAllTransactionsList()
        val remoteTransactions = mutableListOf<Transaction>()
        val touchedAccounts = mutableSetOf<String>()
        var repaired = 0

        db.withTransaction {
            investments.forEach { investment ->
                val candidates = transactions.filter { txn ->
                    txn.category.equals("Investment", ignoreCase = true) &&
                        txn.type.equals("Transfer", ignoreCase = true) &&
                        (txn.ref == investment.id ||
                            (txn.desc.contains(investment.name, ignoreCase = true) &&
                                (investment.fundingSource.isBlank() ||
                                    txn.desc.contains(investment.fundingSource, ignoreCase = true))))
                }

                candidates.forEach { txn ->
                    if (txn.fromAcct in accountNames || txn.fromAcctId in accountIds) {
                        applyAccountDelta(txn.fromAcctId, txn.fromAcct, txn.amount)
                        touchedAccounts += txn.fromAcct.takeIf { it.isNotBlank() }
                            ?: accounts.firstOrNull { it.id == txn.fromAcctId }?.name.orEmpty()
                    }
                    if (txn.toAcct in accountNames || txn.toAcctId in accountIds) {
                        applyAccountDelta(txn.toAcctId, txn.toAcct, -txn.amount)
                        touchedAccounts += txn.toAcct.takeIf { it.isNotBlank() }
                            ?: accounts.firstOrNull { it.id == txn.toAcctId }?.name.orEmpty()
                    }
                    val repairedTags = (txn.tags.split(",") + "journal_only")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(",")
                    val repairedTxn = txn.copy(
                        type = "Info",
                        fromAcct = "",
                        toAcct = "",
                        fromAcctId = "",
                        toAcctId = "",
                        ref = investment.id,
                        tags = repairedTags,
                        updatedAt = System.currentTimeMillis(),
                    )
                    dao.insertTransaction(repairedTxn)
                    remoteTransactions += repairedTxn
                    recordAudit(
                        action = "REPAIR",
                        entityType = "transaction",
                        entityId = repairedTxn.id,
                        title = "Debt-funded investment trace neutralized: ${investment.name}",
                        beforeValue = txn.auditSummary(),
                        afterValue = repairedTxn.auditSummary(),
                        amountDelta = 0.0,
                        accountName = listOf(txn.fromAcct, txn.toAcct).filter { it.isNotBlank() }.joinToString(" -> "),
                        projectId = repairedTxn.projectId,
                        reason = "Debt-funded investment trace must not move account balances",
                    )
                    repaired++
                }
            }
        }

        remoteTransactions.forEach { txn -> sync { setTransaction(txn) } }
        touchedAccounts.filter { it.isNotBlank() }.forEach { syncAccountByName(it) }
        return repaired
    }

    /**
     * Direct loans and legacy investments use journal traces. Investments
     * paid from a deposited loan already have an account posting.
     * Some legacy/edit paths left the right journal amount attached to the
     * wrong investment id, which made the money trail unclear even when the
     * account totals were correct.
     */
    suspend fun repairDebtFundedInvestmentJournalTraceRefs(): Int {
        val candidates = dao.getAllInvestments().first()
            .filter { it.sourceType in setOf("existing_debt", "new_loan") && it.linkedDebtId.isNotBlank() }
        val remoteTransactions = mutableListOf<Transaction>()
        var repaired = 0

        db.withTransaction {
            val txCache = dao.getAllTransactionsList().toMutableList()

            // Cash-funded rows already document the loan use. Do not add a second journal.
            val funded = txCache.filter { it.category == "Investment" && it.type.equals("Expense", true) }
                .mapTo(mutableSetOf()) { it.ref }
            val investments = candidates.filterNot { it.id in funded }

            fun replaceCached(updated: Transaction) {
                val index = txCache.indexOfFirst { it.id == updated.id }
                if (index >= 0) txCache[index] = updated else txCache += updated
            }

            fun hasExactTrace(investment: Investment): Boolean =
                txCache.any { txn ->
                    txn.ref == investment.id &&
                        isInvestmentJournalTrace(txn) &&
                        kotlin.math.abs(txn.amount - investment.invested) <= 0.005
                }

            investments.forEach { investment ->
                val linked = txCache.filter { txn ->
                    txn.ref == investment.id && isInvestmentJournalTrace(txn)
                }
                val wrongLinked = linked.filter { txn ->
                    kotlin.math.abs(txn.amount - investment.invested) > 0.005
                }

                wrongLinked.forEach { txn ->
                    val target = investments.firstOrNull { other ->
                        other.id != investment.id &&
                            !hasExactTrace(other) &&
                            other.name.equals(investment.name, ignoreCase = true) &&
                            other.fundingSource.equals(investment.fundingSource, ignoreCase = true) &&
                            kotlin.math.abs(other.invested - txn.amount) <= 0.005
                    }
                    if (target != null) {
                        val relinked = txn.copy(
                            ref = target.id,
                            updatedAt = System.currentTimeMillis(),
                        )
                        dao.insertTransaction(relinked)
                        replaceCached(relinked)
                        remoteTransactions += relinked
                        recordAudit(
                            action = "REPAIR",
                            entityType = "transaction",
                            entityId = relinked.id,
                            title = "Investment trace relinked: ${target.name}",
                            beforeValue = txn.auditSummary(),
                            afterValue = relinked.auditSummary(),
                            amountDelta = 0.0,
                            accountName = target.fundingSource,
                            projectId = relinked.projectId,
                            reason = "Debt-funded investment journal trace must point to the matching investment row",
                        )
                        repaired++
                    }
                }

                if (hasExactTrace(investment)) return@forEach

                val candidate = txCache.firstOrNull { txn ->
                    txn.ref != investment.id &&
                        isInvestmentJournalTrace(txn) &&
                        kotlin.math.abs(txn.amount - investment.invested) <= 0.005 &&
                        txn.desc.contains(investment.name, ignoreCase = true) &&
                        (investment.fundingSource.isBlank() ||
                            txn.desc.contains(investment.fundingSource, ignoreCase = true))
                }

                if (candidate != null) {
                    val relinked = candidate.copy(
                        ref = investment.id,
                        updatedAt = System.currentTimeMillis(),
                    )
                    dao.insertTransaction(relinked)
                    replaceCached(relinked)
                    remoteTransactions += relinked
                    recordAudit(
                        action = "REPAIR",
                        entityType = "transaction",
                        entityId = relinked.id,
                        title = "Investment trace relinked: ${investment.name}",
                        beforeValue = candidate.auditSummary(),
                        afterValue = relinked.auditSummary(),
                        amountDelta = 0.0,
                        accountName = investment.fundingSource,
                        projectId = relinked.projectId,
                        reason = "Debt-funded investment journal trace must point to the matching investment row",
                    )
                    repaired++
                } else {
                    val created = Transaction(
                        id = app.fynlo.logic.Ids.newId(),
                        date = investment.date,
                        type = "Info",
                        amount = investment.invested,
                        category = "Investment",
                        desc = "Invested in ${investment.name} using ${investment.fundingSource} loan funds",
                        ref = investment.id,
                        notes = investment.notes,
                        tags = "journal_only",
                        projectId = investment.projectId,
                        updatedAt = System.currentTimeMillis(),
                        createdAt = System.currentTimeMillis(),
                    )
                    dao.insertTransaction(created)
                    replaceCached(created)
                    remoteTransactions += created
                    recordAudit(
                        action = "REPAIR",
                        entityType = "transaction",
                        entityId = created.id,
                        title = "Investment trace created: ${investment.name}",
                        afterValue = created.auditSummary(),
                        amountDelta = 0.0,
                        accountName = investment.fundingSource,
                        projectId = created.projectId,
                        reason = "Debt-funded investment must have an exact journal-only source trace",
                    )
                    repaired++
                }
            }
        }

        remoteTransactions.forEach { txn -> sync { setTransaction(txn) } }
        return repaired
    }

    /**
     * Some legacy debt edits changed the Debt principal but left the linked
     * "Debt Received" transaction at the old amount. That makes the debt page
     * and the destination account disagree. The debt row is the source of
     * truth; this repair updates the linked receipt and applies only the
     * missing delta to the original destination account.
     */
    suspend fun repairDebtReceiptAmountMismatches(): Int {
        val debts = dao.getAllDebts().first()
        val transactions = dao.getAllTransactionsList()
        val remoteTransactions = mutableListOf<Transaction>()
        val touchedAccounts = mutableSetOf<String>()
        var repaired = 0

        db.withTransaction {
            debts.forEach { debt ->
                val receipt = transactions.firstOrNull { txn ->
                    txn.ref == debt.id && txn.category.equals("Debt Received", ignoreCase = true)
                } ?: return@forEach
                val delta = debt.amount - receipt.amount
                if (kotlin.math.abs(delta) <= 0.005) return@forEach

                val destinationId = receipt.toAcctId.ifBlank {
                    dao.getAccountByName(receipt.toAcct)?.id.orEmpty()
                }
                val destinationName = receipt.toAcct.ifBlank {
                    dao.getAccountById(destinationId)?.name.orEmpty()
                }
                applyAccountDelta(destinationId, destinationName, delta)
                val repairedReceipt = receipt.copy(
                    amount = debt.amount,
                    toAcct = destinationName,
                    toAcctId = destinationId,
                    updatedAt = System.currentTimeMillis(),
                )
                dao.insertTransaction(repairedReceipt)
                remoteTransactions += repairedReceipt
                if (destinationName.isNotBlank()) touchedAccounts += destinationName
                recordAudit(
                    action = "REPAIR",
                    entityType = "transaction",
                    entityId = repairedReceipt.id,
                    title = "Debt receipt amount repaired: ${debt.name}",
                    beforeValue = receipt.auditSummary(),
                    afterValue = repairedReceipt.auditSummary(),
                    amountDelta = delta,
                    accountName = destinationName,
                    projectId = repairedReceipt.projectId,
                    reason = "Debt principal and linked Debt Received transaction must match",
                )
                repaired++
            }
        }

        remoteTransactions.forEach { txn -> sync { setTransaction(txn) } }
        touchedAccounts.filter { it.isNotBlank() }.forEach { syncAccountByName(it) }
        return repaired
    }

    private fun isInvestmentJournalTrace(txn: Transaction): Boolean =
        txn.category.equals("Investment", ignoreCase = true) &&
            txn.type.equals("Info", ignoreCase = true) &&
            txn.tags.split(",").any { it.trim().equals("journal_only", ignoreCase = true) }

    /**
     * Runtime backfill for transactions restored after the schema migration.
     * It links legacy name-only rows to the current account id without moving
     * money or changing the transaction amount/type/category.
     */
    suspend fun repairTransactionAccountIds(): Int {
        val accounts = dao.getAllAccountsList()
        val idByName = accounts.associate { it.name to it.id }
        if (idByName.isEmpty()) return 0

        val repairedTransactions = dao.getAllTransactionsList().mapNotNull { txn ->
            val resolvedFrom = if (txn.fromAcctId.isBlank() && txn.fromAcct.isNotBlank()) {
                idByName[txn.fromAcct].orEmpty()
            } else {
                txn.fromAcctId
            }
            val resolvedTo = if (txn.toAcctId.isBlank() && txn.toAcct.isNotBlank()) {
                idByName[txn.toAcct].orEmpty()
            } else {
                txn.toAcctId
            }

            if (resolvedFrom == txn.fromAcctId && resolvedTo == txn.toAcctId) {
                null
            } else {
                txn.copy(
                    fromAcctId = resolvedFrom,
                    toAcctId = resolvedTo,
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
        if (repairedTransactions.isEmpty()) return 0

        db.withTransaction {
            repairedTransactions.forEach { dao.insertTransaction(it) }
        }
        repairedTransactions.forEach { txn -> sync { setTransaction(txn) } }
        return repairedTransactions.size
    }

    /**
     * Last-resort account reconciliation for stored balance drift. It uses the
     * account CREATE audit as the opening balance, then replays current
     * transaction rows. Rows marked Info or journal_only are ignored because
     * they are trace notes, not money movement.
     */
    suspend fun repairAccountBalanceDriftFromLedger(): Int {
        val repairedAccounts = mutableListOf<Account>()
        var repaired = 0

        db.withTransaction {
            val accounts = dao.getAllAccountsList()
            val transactions = dao.getAllTransactionsList()
            val auditEvents = dao.getAllAuditEventsOnce()
            accounts.forEach { account ->
                // An old name-only entry cannot identify one of two same-name accounts.
                if (accounts.any { it.id != account.id && it.name == account.name &&
                        ProjectScope.belongsToSelectedProject(it.projectId, account.projectId) }) return@forEach
                val openingAudit = auditEvents
                    .filter { event ->
                        event.action == "CREATE" &&
                            event.entityType == "account" &&
                            ProjectScope.belongsToSelectedProject(event.projectId, account.projectId) &&
                            accountMatches(account, event.entityId, event.accountName)
                    }
                    .minByOrNull { it.timestamp }
                    ?: return@forEach
                val expected = expectedBalanceFromLedger(
                    account = account,
                    openingBalance = openingAudit.amountDelta,
                    transactions = transactions,
                    auditEvents = auditEvents,
                )
                val delta = expected - account.balance
                if (kotlin.math.abs(delta) <= 0.005) return@forEach

                val repairedAccount = account.copy(
                    balance = expected,
                    updatedAt = System.currentTimeMillis(),
                )
                dao.insertAccount(repairedAccount)
                repairedAccounts += repairedAccount
                recordAudit(
                    action = "REPAIR",
                    entityType = "account",
                    entityId = account.id,
                    title = "Account balance reconciled: ${account.name}",
                    beforeValue = account.balance.toString(),
                    afterValue = expected.toString(),
                    amountDelta = delta,
                    accountName = account.name,
                    projectId = account.projectId,
                    reason = "Stored account balance must match opening balance plus transaction ledger",
                )
                repaired++
            }
        }

        repairedAccounts.forEach { account -> sync { setAccount(account) } }
        return repaired
    }

    private fun expectedBalanceFromLedger(
        account: Account,
        openingBalance: Double,
        transactions: List<Transaction>,
        auditEvents: List<AuditEvent>,
    ): Double {
        var balance = openingBalance + auditEvents
            .filter { event ->
                event.action == "EDIT" &&
                    event.entityType == "account" &&
                    event.title.startsWith("Account edited:") &&
                    ProjectScope.belongsToSelectedProject(event.projectId, account.projectId) &&
                            accountMatches(account, event.entityId, event.accountName)
            }
            .sumOf { it.amountDelta }
        transactions.forEach { txn ->
            if (!ProjectScope.belongsToSelectedProject(txn.projectId, account.projectId)) return@forEach
            if (txn.type.equals("Info", ignoreCase = true)) return@forEach
            if (txn.tags.split(",").any { it.trim().equals("journal_only", ignoreCase = true) }) return@forEach

            val fromMatches = accountMatches(account, txn.fromAcctId, txn.fromAcct)
            val toMatches = accountMatches(account, txn.toAcctId, txn.toAcct)
            when (txn.type.lowercase()) {
                "expense" -> if (fromMatches) balance -= txn.amount
                "income" -> if (toMatches) balance += txn.amount
                "transfer" -> {
                    if (fromMatches) balance -= txn.amount
                    if (toMatches) balance += txn.amount
                }
            }
        }
        return balance
    }

    private fun accountMatches(account: Account, id: String, name: String): Boolean =
        if (id.isNotBlank()) id == account.id else name.isNotBlank() && name == account.name

    suspend fun recalculateAllBalances() {
        // C01 fix — Sprint 1 (decisions/2026-05-26-c01-fix-strategy.md).
        // Derives `paid` / `paidPrincipal` / `paidInterest` from the
        // `payments` and `debt_payments` tables (the single source of truth).
        // … (unchanged comment block)
        //
        // 3.2.73 — wrap rebuilds with snapshot diff so the audit log captures
        // any borrower / debt rows whose `paid` total moved. A "no-op recalc"
        // (everything already in sync) records nothing; a recalc that fixes
        // real drift surfaces it per-row with the delta and old→new pair.
        dao.backfillBorrowerSourceAccount()
        val borrowersBefore = dao.getAllBorrowers().first().associate { it.id to (it.name to it.paid) }
        val debtsBefore     = dao.getAllDebts().first().associate     { it.id to (it.name to it.paid) }
        dao.rebuildBorrowerPaidFromPayments()
        dao.rebuildDebtPaidFromDebtPayments()
        val borrowersAfter = dao.getAllBorrowers().first().associate { it.id to it.paid }
        val debtsAfter     = dao.getAllDebts().first().associate     { it.id to it.paid }
        for ((id, namePaid) in borrowersBefore) {
            val (name, oldPaid) = namePaid
            val newPaid = borrowersAfter[id] ?: continue
            val delta = newPaid - oldPaid
            if (kotlin.math.abs(delta) > 0.005) {
                app.fynlo.logic.BalanceAuditLog.record(
                    source  = app.fynlo.logic.BalanceAuditLog.Source.RECALC_BORROWER_PAID,
                    account = "Loan: $name",
                    delta   = delta,
                    note    = "Recalc rebuilt borrower.paid from payments ($oldPaid → $newPaid)",
                )
                recordAudit(
                    action = "RECALC",
                    entityType = "loan",
                    entityId = id,
                    title = "Loan paid total rebuilt: $name",
                    beforeValue = oldPaid.toString(),
                    afterValue = newPaid.toString(),
                    amountDelta = delta,
                )
            }
        }
        for ((id, namePaid) in debtsBefore) {
            val (name, oldPaid) = namePaid
            val newPaid = debtsAfter[id] ?: continue
            val delta = newPaid - oldPaid
            if (kotlin.math.abs(delta) > 0.005) {
                app.fynlo.logic.BalanceAuditLog.record(
                    source  = app.fynlo.logic.BalanceAuditLog.Source.RECALC_DEBT_PAID,
                    account = "Debt: $name",
                    delta   = delta,
                    note    = "Recalc rebuilt debt.paid from debt_payments ($oldPaid → $newPaid)",
                )
                recordAudit(
                    action = "RECALC",
                    entityType = "debt",
                    entityId = id,
                    title = "Debt paid total rebuilt: $name",
                    beforeValue = oldPaid.toString(),
                    afterValue = newPaid.toString(),
                    amountDelta = delta,
                )
            }
        }
    }

    /** Directly set account balance for corrections by writing a balancing transaction. */
    suspend fun quickEditBalance(
        accountName: String,
        newBalance: Double,
        oldBalance: Double,
        accountId: String = "",
    ) {
        db.withTransaction {
            val account = requireNotNull(if (accountId.isNotBlank()) dao.getAccountById(accountId)
                else dao.getAllAccountsList().singleOrNull { it.name == accountName }) { "Choose the account again." }
            require(newBalance.isFinite() && account.balance == oldBalance && account.name == accountName) {
                "The balance changed. Reopen the account before making a correction."
            }
            val diff = newBalance - oldBalance
            if (diff == 0.0) return@withTransaction
            requireOpenDate(LocalDate.now().toString(), account.projectId)
            applyAccountDelta(account.id, accountName, diff)
            // 3.2.72 — manual balance edit audit entry.
            if (!simulation) app.fynlo.logic.BalanceAuditLog.record(
                source  = app.fynlo.logic.BalanceAuditLog.Source.QUICK_EDIT_BALANCE,
                account = accountName,
                delta   = diff,
                note    = "Manual balance edit: $oldBalance → $newBalance",
            )
            val t = Transaction(
                id       = app.fynlo.logic.Ids.newId(),
                date     = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                type     = if (diff >= 0) "Income" else "Expense",
                amount   = Math.abs(diff),
                category = "Balance Correction",
                desc     = "Manual balance adjustment",
                toAcct   = if (diff >= 0) accountName else "",
                toAcctId = if (diff >= 0) account.id else "",
                fromAcct = if (diff < 0) accountName else "",
                fromAcctId = if (diff < 0) account.id else "",
                projectId = account.projectId,
                updatedAt = System.currentTimeMillis()
            )
            dao.insertTransaction(t)
            recordAudit(
                action = "EDIT",
                entityType = "account",
                entityId = accountName,
                title = "Account balance corrected: $accountName",
                beforeValue = oldBalance.toString(),
                afterValue = newBalance.toString(),
                amountDelta = diff,
                accountName = accountName,
                projectId = t.projectId,
                reason = "Manual balance correction",
            )
            sync { setTransaction(t) }
        }
        // Push updated account
        syncAccountByName(accountName)
    }

    suspend fun insertAccount(account: Account) {
        val now = System.currentTimeMillis()
        val a = account.copy(updatedAt = now, createdAt = if (account.createdAt == 0L) now else account.createdAt)
        dao.insertAccount(a)
        recordAudit(
            action = "CREATE",
            entityType = "account",
            entityId = a.id,
            title = "Account created: ${a.name}",
            afterValue = "${a.name}:${a.type}:${a.balance}",
            amountDelta = a.balance,
            accountName = a.name,
            projectId = a.projectId,
        )
        sync { setAccount(a) }
    }
    // ─── Investment — funded by own account ────────────────────────────────────
    suspend fun insertInvestmentFundedByAccount(investment: Investment, accountName: String, projectId: String = investment.projectId, accountId: String = "") {
        validateInvestment(investment)
        requireOpenDate(investment.date, projectId)
        db.withTransaction {
            if (dao.getInvestmentById(investment.id) != null) return@withTransaction
            val resolvedAccountId = dao.requireAccount(accountName, projectId, accountId).id
            val i = investment.copy(sourceType = "account", fundingSource = accountName, projectId = projectId, updatedAt = System.currentTimeMillis(), createdAt = if (investment.createdAt == 0L) System.currentTimeMillis() else investment.createdAt)
            dao.insertInvestment(i)
            applyAccountDelta(resolvedAccountId, accountName, -investment.invested)
            val t = Transaction(app.fynlo.logic.Ids.newId(), investment.date, "Expense", investment.invested,
                fromAcct = accountName, fromAcctId = resolvedAccountId, category = "Investment",
                desc = "Invested in ${investment.name}", ref = i.id,
                notes = investment.notes, projectId = projectId, updatedAt = System.currentTimeMillis())
            dao.insertTransaction(t)
            recordAudit(
                action = "CREATE",
                entityType = "investment",
                entityId = i.id,
                title = "Investment created: ${i.name}",
                afterValue = "invested=${i.invested}:current=${i.currentVal}:fundedBy=$accountName:txn=${t.id}",
                amountDelta = -i.invested,
                accountName = accountName,
                projectId = projectId,
            )
            recordUndo(
                action = "CREATE",
                entityType = "investment",
                entityId = i.id,
                title = "Create investment: ${i.name}",
                afterJson = undoJson.encodeToString(
                    InvestmentUndoBundle(investment = i, transactions = listOf(t))
                ),
                projectId = projectId,
            )
            sync { setInvestment(i); setTransaction(t) }
        }
        if (!simulation) Analytics.investmentCreated(type = investment.type)
        syncAccountByName(accountName)
    }

    // ─── Investment — funded by existing recorded debt ──────────────────────────
    suspend fun insertInvestmentFundedByExistingDebt(investment: Investment, debt: app.fynlo.data.model.Debt, projectId: String = investment.projectId) {
        validateInvestment(investment)
        requireOpenDate(investment.date, projectId)
        var posting: Transaction? = null
        db.withTransaction {
            if (dao.getInvestmentById(investment.id) != null) return@withTransaction
            val i = investment.copy(sourceType = "existing_debt", fundingSource = debt.name, linkedDebtId = debt.id, projectId = projectId, updatedAt = System.currentTimeMillis(), createdAt = if (investment.createdAt == 0L) System.currentTimeMillis() else investment.createdAt)
            dao.insertInvestment(i)
            val t = dao.postExistingDebtFunding(i)
            dao.insertTransaction(t)
            posting = t
            recordAudit(
                action = "CREATE",
                entityType = "investment",
                entityId = i.id,
                title = "Investment created from debt: ${i.name}",
                afterValue = "invested=${i.invested}:debt=${debt.name}:debtId=${debt.id}:txn=${t.id}",
                amountDelta = i.invested,
                accountName = debt.name,
                projectId = projectId,
            )
            recordUndo(
                action = "CREATE",
                entityType = "investment",
                entityId = i.id,
                title = "Create investment: ${i.name}",
                afterJson = undoJson.encodeToString(
                    InvestmentUndoBundle(investment = i, transactions = listOf(t))
                ),
                projectId = projectId,
            )
            sync { setInvestment(i); setTransaction(t) }
        }
        posting?.let { syncTouchedAccounts(listOf(it)) }
        if (!simulation) Analytics.investmentCreated(type = investment.type)
    }

    // ─── Investment — auto-create new loan + link to investment ─────────────────
    suspend fun insertInvestmentFundedByNewLoan(investment: Investment, newDebt: app.fynlo.data.model.Debt, projectId: String = investment.projectId) {
        validateInvestment(investment)
        requirePositivePrincipal(newDebt.amount)
        requireOpenDate(investment.date, projectId)
        requireOpenDate(newDebt.date, projectId)
        db.withTransaction {
            if (dao.getInvestmentById(investment.id) != null) return@withTransaction
            val d = newDebt.copy(projectId = projectId, updatedAt = System.currentTimeMillis())
            dao.insertDebt(d)
            val i = investment.copy(sourceType = "new_loan", fundingSource = d.name, linkedDebtId = d.id, projectId = projectId, updatedAt = System.currentTimeMillis(), createdAt = if (investment.createdAt == 0L) System.currentTimeMillis() else investment.createdAt)
            dao.insertInvestment(i)
            val projectCurrency = dao.getProjectById(projectId)?.currency ?: "INR"
            val investedText = app.fynlo.logic.CurrencyFormatter.detail(investment.invested, projectCurrency)
            val t = Transaction(app.fynlo.logic.Ids.newId(), investment.date, "Info", investment.invested,
                category = "Investment",
                desc = "Invested $investedText in ${investment.name} via ${d.name} loan",
                ref = i.id, notes = investment.notes, tags = "journal_only",
                projectId = projectId, updatedAt = System.currentTimeMillis())
            dao.insertTransaction(t)
            recordAudit(
                action = "CREATE",
                entityType = "investment",
                entityId = i.id,
                title = "Investment created from new loan: ${i.name}",
                afterValue = "invested=${i.invested}:newDebt=${d.name}:debtId=${d.id}:txn=${t.id}",
                amountDelta = i.invested,
                accountName = d.name,
                projectId = projectId,
            )
            recordUndo(
                action = "CREATE",
                entityType = "investment",
                entityId = i.id,
                title = "Create investment: ${i.name}",
                afterJson = undoJson.encodeToString(
                    InvestmentUndoBundle(investment = i, transactions = listOf(t), linkedDebt = d)
                ),
                projectId = projectId,
            )
            sync { setDebt(d); setInvestment(i); setTransaction(t) }
        }
        if (!simulation) Analytics.investmentCreated(type = investment.type)
    }

    // ─── Keep old function as no-op shim so nothing else breaks ───────────────
    suspend fun insertInvestmentWithSource(investment: Investment, sourceAccount: String, projectId: String = investment.projectId) {
        insertInvestmentFundedByAccount(investment, sourceAccount, projectId)
    }

    // ─── Delete — record only, no balance reversal ─────────────────────────────
    suspend fun deleteInvestmentOnly(investment: Investment) {
        requireOpenDate(investment.date, investment.projectId)
        var didDelete = false
        db.withTransaction {
            val current = dao.getInvestmentById(investment.id) ?: return@withTransaction
            require(!current.archived) { "Archived history is protected." }
            // Remove the investment transaction that moved money out of an account
            val invTxns = dao.getTransactionsByRef(current.id)
                .filter { it.category == "Investment" }
            recordUndo(
                action = "DELETE",
                entityType = "investment",
                entityId = current.id,
                title = "Delete investment: ${current.name}",
                beforeJson = undoJson.encodeToString(
                    InvestmentUndoBundle(
                        investment = current,
                        transactions = invTxns,
                        replayBalancesOnRestore = false,
                    )
                ),
                projectId = current.projectId,
            )
            invTxns.forEach { invTxn ->
                dao.deleteTransaction(invTxn)
                tombstoneRemoteDoc("transactions", invTxn.id)
                sync { deleteTransaction(invTxn.id) }
            }
            dao.deleteInvestment(current)
            tombstoneRemoteDoc("investments", current.id)
            recordAudit(
                action = "DELETE",
                entityType = "investment",
                entityId = current.id,
                title = "Investment deleted: ${current.name}",
                beforeValue = "invested=${current.invested}:current=${current.currentVal}:source=${current.fundingSource}",
                amountDelta = -current.currentVal,
                accountName = current.fundingSource,
                projectId = current.projectId,
                reason = "Delete investment only",
            )
            didDelete = true
        }
        if (didDelete) sync { deleteInvestment(investment.id) }
    }

    // ─── Delete — record + reverse source account balance ─────────────────────
    suspend fun deleteInvestmentAndReverseAccount(investment: Investment) {
        requireOpenDate(investment.date, investment.projectId)
        var didDelete = false
        var fundingSourceToSync = ""
        db.withTransaction {
            val current = dao.getInvestmentById(investment.id) ?: return@withTransaction
            require(!current.archived) { "Archived history is protected." }
            val invTxns = dao.getTransactionsByRef(current.id).filter { it.category == "Investment" }
            require(current.withdrawn == 0.0 && invTxns.size <= 1 && invTxns.all {
                it.type.equals("Expense", true) && !it.tags.contains("journal_only", true) &&
                    it.projectId == current.projectId && kotlin.math.abs(it.amount - current.invested) < 0.005 &&
                    (it.fromAcctId.isNotBlank() || it.fromAcct.isNotBlank())
            }) { "Review the original funding and withdrawals before returning money." }
            recordUndo(
                action = "DELETE",
                entityType = "investment",
                entityId = current.id,
                title = "Delete investment: ${current.name}",
                beforeJson = undoJson.encodeToString(
                    InvestmentUndoBundle(
                        investment = current,
                        transactions = invTxns,
                        replayBalancesOnRestore = true,
                    )
                ),
                projectId = current.projectId,
            )
            invTxns.forEach { invTxn ->
                applyAccountDelta(invTxn.fromAcctId, invTxn.fromAcct, invTxn.amount)
                fundingSourceToSync = invTxn.fromAcct
                dao.deleteTransaction(invTxn)
                tombstoneRemoteDoc("transactions", invTxn.id)
                sync { deleteTransaction(invTxn.id) }
            }
            dao.deleteInvestment(current)
            tombstoneRemoteDoc("investments", current.id)
            recordAudit(
                action = "DELETE",
                entityType = "investment",
                entityId = current.id,
                title = "Investment deleted and funding reversed: ${current.name}",
                beforeValue = "invested=${current.invested}:current=${current.currentVal}:source=${current.fundingSource}",
                amountDelta = current.invested,
                accountName = fundingSourceToSync.ifBlank { current.fundingSource },
                projectId = current.projectId,
                reason = "Investment funding reversed to source account",
            )
            didDelete = true
        }
        if (didDelete) {
            sync { deleteInvestment(investment.id) }
            if (fundingSourceToSync.isNotBlank()) syncAccountByName(fundingSourceToSync)
        }
    }

    // ─── Delete — record + delete the linked loan that was auto-created ────────
    suspend fun deleteInvestmentAndLinkedLoan(investment: Investment) {
        requireOpenDate(investment.date, investment.projectId)
        var deletedInvestment: Investment?= null
        val removed = mutableListOf<Transaction>()
        db.withTransaction {
            val current = dao.getInvestmentById(investment.id) ?: return@withTransaction
            require(!current.archived) { "Archived history is protected." }
            // Delete the investment transaction
            val invTxns = dao.getTransactionsByRef(current.id)
                .filter { it.category == "Investment" }
            val linkedDebt = current.linkedDebtId.takeIf { it.isNotEmpty() }?.let { dao.getDebtById(it) }
            val linkedDebtTxns = current.linkedDebtId.takeIf { it.isNotEmpty() }
                ?.let { dao.getTransactionsByRef(it) }
                .orEmpty()
            requireNotNull(linkedDebt) { "The linked debt is missing. Remove only the investment." }
            checkUnpaidFunding(current, linkedDebt)
            require(current.withdrawn == 0.0 && (invTxns + linkedDebtTxns).all {
                it.projectId == current.projectId && it.type.equals("Info", true)
            }) { "This funding has other movements. Review the investment and debt separately." }
            recordUndo(
                action = "DELETE",
                entityType = "investment",
                entityId = current.id,
                title = "Delete investment: ${current.name}",
                beforeJson = undoJson.encodeToString(
                    InvestmentUndoBundle(
                        investment = current,
                        transactions = invTxns + linkedDebtTxns,
                        linkedDebt = linkedDebt,
                        replayBalancesOnRestore = true,
                    )
                ),
                projectId = current.projectId,
            )
            removed.addAll(invTxns + linkedDebtTxns)
            removed.forEach {
                dao.deleteTransaction(it)
                tombstoneRemoteDoc("transactions", it.id)
            }
            dao.deleteDebtById(linkedDebt.id)
            tombstoneRemoteDoc("debts", linkedDebt.id)
            dao.deleteInvestment(current)
            tombstoneRemoteDoc("investments", current.id)
            recordAudit(
                action = "DELETE",
                entityType = "investment",
                entityId = current.id,
                title = "Investment and linked loan deleted: ${current.name}",
                beforeValue = "invested=${current.invested}:linkedDebt=${current.linkedDebtId}:source=${current.fundingSource}",
                amountDelta = -current.currentVal,
                accountName = current.fundingSource,
                projectId = current.projectId,
                reason = "Delete investment with linked debt",
            )
            deletedInvestment = current
        }
        val current = deletedInvestment ?: return
        sync {
            removed.forEach { deleteTransaction(it.id) }
            if (current.linkedDebtId.isNotEmpty()) deleteDebt(current.linkedDebtId)
            deleteInvestment(current.id)
        }
    }

    suspend fun upsertAccount(account: Account) {
        val before = dao.getAccountById(account.id)
        dao.insertAccount(account)
        recordAudit(
            action = if (before == null) "CREATE" else "EDIT",
            entityType = "account",
            entityId = account.id,
            title = if (before == null) "Account created: ${account.name}" else "Account edited: ${account.name}",
            beforeValue = before?.let { "${it.name}:${it.type}:${it.balance}" } ?: "",
            afterValue = "${account.name}:${account.type}:${account.balance}",
            amountDelta = account.balance - (before?.balance ?: 0.0),
            accountName = account.name,
            projectId = account.projectId,
        )
        sync { setAccount(account) }
    }

    suspend fun deleteUnusedAccount(account: Account) {
        dao.deleteAccountById(account.id)
        recordAudit(
            action = "DELETE",
            entityType = "account",
            entityId = account.id,
            title = "Account deleted: ${account.name}",
            beforeValue = "${account.name}:${account.type}:${account.balance}",
            amountDelta = -account.balance,
            accountName = account.name,
            projectId = account.projectId,
        )
        sync { deleteAccount(account.id) }
    }

    suspend fun updateInvestmentValue(investment: Investment, newCurrentVal: Double) {
        require(dao.getInvestmentById(investment.id)?.archived != true) { "Archived history is protected." }
        requireInvestmentValue(newCurrentVal)
        val updated = investment.copy(currentVal = newCurrentVal, updatedAt = System.currentTimeMillis())
        dao.insertInvestment(updated)
        sync { setInvestment(updated) }
    }

    suspend fun updateInvestment(investment: Investment) {
        require(dao.getInvestmentById(investment.id)?.archived != true) { "Archived history is protected." }
        validateInvestment(investment)
        val updated = investment.copy(updatedAt = System.currentTimeMillis())
        dao.insertInvestment(updated)
        sync { setInvestment(updated) }
    }

    suspend fun updateInvestmentFundedByAccount(
        investment: Investment,
        accountName: String,
        projectId: String = investment.projectId,
        accountId: String = "",
    ) {
        require(dao.getInvestmentById(investment.id)?.archived != true) { "Archived history is protected." }
        validateInvestment(investment)
        requireOpenDate(investment.date, projectId)
        val before = dao.getInvestmentById(investment.id)
        val now = System.currentTimeMillis()
        var oldSource = ""
        var newSource = accountName
        var updatedInvestment: Investment?= null
        var updatedFundingTxn: Transaction?= null
        db.withTransaction {
            val linkedTxns = dao.getTransactionsByRef(investment.id)
            val fundingTxn = linkedTxns
                .firstOrNull { it.category == "Investment" && it.type.equals("Expense", ignoreCase = true) }
            val journalTxn = linkedTxns
                .firstOrNull { isInvestmentJournalTrace(it) }
            oldSource = fundingTxn?.fromAcct ?: before?.fundingSource.orEmpty()
            newSource = accountName.ifBlank { oldSource }
            val resolvedAccountId = dao.requireAccount(newSource, projectId, accountId).id
            val i = investment.copy(
                sourceType = "account",
                linkedDebtId = "",
                fundingSource = newSource,
                projectId = projectId,
                updatedAt = now,
                createdAt = if (investment.createdAt == 0L) before?.createdAt ?: now else investment.createdAt,
            )
            dao.insertInvestment(i)
            updatedInvestment = i
            if (before != null) {
                if (fundingTxn != null) {
                    applyAccountDelta(fundingTxn.fromAcctId, fundingTxn.fromAcct, fundingTxn.amount)
                }
                applyAccountDelta(resolvedAccountId, newSource, -i.invested)
                val fundingUpdate = (fundingTxn ?: journalTxn)?.copy(
                    date = i.date,
                    type = "Expense",
                    amount = i.invested,
                    fromAcct = newSource,
                    fromAcctId = resolvedAccountId,
                    toAcct = "",
                    toAcctId = "",
                    category = "Investment",
                    desc = "Invested in ${i.name}",
                    notes = i.notes,
                    tags = removeTag((fundingTxn ?: journalTxn)?.tags.orEmpty(), "journal_only"),
                    projectId = projectId,
                    updatedAt = now,
                ) ?: Transaction(
                    id = app.fynlo.logic.Ids.newId(),
                    date = i.date,
                    type = "Expense",
                    amount = i.invested,
                    fromAcct = newSource,
                    fromAcctId = resolvedAccountId,
                    category = "Investment",
                    desc = "Invested in ${i.name}",
                    ref = i.id,
                    notes = i.notes,
                    projectId = projectId,
                    updatedAt = now,
                    createdAt = now,
                )
                updatedFundingTxn = fundingUpdate
                dao.insertTransaction(fundingUpdate)
            }
            recordAudit(
                action = "EDIT",
                entityType = "investment",
                entityId = i.id,
                title = "Investment edited: ${i.name}",
                beforeValue = before?.let { "${it.name}:${it.invested}:current=${it.currentVal}:source=${it.fundingSource}" } ?: "",
                afterValue = "${i.name}:${i.invested}:current=${i.currentVal}:source=${i.fundingSource}",
                amountDelta = i.invested - (before?.invested ?: i.invested),
                accountName = i.fundingSource,
                projectId = projectId,
            )
        }
        sync {
            updatedInvestment?.let { setInvestment(it) }
            updatedFundingTxn?.let { setTransaction(it) }
        }
        if (oldSource.isNotBlank()) syncAccountByName(oldSource)
        if (newSource.isNotBlank() && newSource != oldSource) syncAccountByName(newSource)
    }

    suspend fun updateInvestmentFundedByExistingDebt(
        investment: Investment,
        debt: Debt,
        projectId: String = investment.projectId,
    ) {
        require(dao.getInvestmentById(investment.id)?.archived != true) { "Archived history is protected." }
        validateInvestment(investment)
        val before = dao.getInvestmentById(investment.id)
        val now = System.currentTimeMillis()
        val remoteTransactions = mutableListOf<Transaction>()
        val touchedAccounts = mutableListOf<Transaction>()
        var updatedInvestment: Investment?= null
        db.withTransaction {
            val original = requireNotNull(dao.getInvestmentById(investment.id))
            require(original.projectId == projectId) { "Select an investment from this ledger." }
            val linkedTxns = dao.getTransactionsByRef(investment.id)
            require(linkedTxns.count { it.category == "Investment" } <= 1) {
                "Review duplicate investment funding entries first."
            }
            val oldFundingTxn = linkedTxns.firstOrNull {
                it.category == "Investment" && it.type.equals("Expense", ignoreCase = true)
            }
            val journalTxn = linkedTxns.firstOrNull { isInvestmentJournalTrace(it) }

            require(linkedTxns.none { it.category == "Investment" } || oldFundingTxn != null || journalTxn != null) {
                "Review the original investment funding first."
            }
            if (oldFundingTxn != null) {
                applyAccountDelta(oldFundingTxn.fromAcctId, oldFundingTxn.fromAcct, oldFundingTxn.amount)
                touchedAccounts += oldFundingTxn
            }

            val i = investment.copy(
                sourceType = "existing_debt",
                fundingSource = debt.name,
                linkedDebtId = debt.id,
                projectId = projectId,
                updatedAt = now,
                createdAt = if (investment.createdAt == 0L) before?.createdAt ?: now else investment.createdAt,
            )
            dao.insertInvestment(i)
            updatedInvestment = i

            val trace = dao.postExistingDebtFunding(i, original, journalTxn ?: oldFundingTxn)
            touchedAccounts += trace
            dao.insertTransaction(trace)
            remoteTransactions += trace
            recordAudit(
                action = "EDIT",
                entityType = "investment",
                entityId = i.id,
                title = "Investment edited: ${i.name}",
                beforeValue = before?.let { "${it.name}:${it.invested}:current=${it.currentVal}:source=${it.fundingSource}" } ?: "",
                afterValue = "${i.name}:${i.invested}:current=${i.currentVal}:source=${i.fundingSource}",
                amountDelta = i.invested - (before?.invested ?: i.invested),
                accountName = i.fundingSource,
                projectId = projectId,
            )
        }
        sync {
            updatedInvestment?.let { setInvestment(it) }
            remoteTransactions.forEach { setTransaction(it) }
        }
        syncTouchedAccounts(touchedAccounts)
    }

    private fun addTag(existing: String, tag: String): String =
        (existing.split(",") + tag)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .joinToString(",")

    private fun removeTag(existing: String, tag: String): String =
        existing.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals(tag, ignoreCase = true) }
            .joinToString(",")

    suspend fun executeLinkedInvestment(
        investment: Investment,
        fundingSourceType: String, // "Account", "Debt", "Already Settled"
        sourceName: String,
        debtDetails: Debt?= null
    ) {
        validateInvestment(investment)
        debtDetails?.let { requirePositivePrincipal(it.amount) }
        requireOpenDate(investment.date, investment.projectId)
        debtDetails?.let { requireOpenDate(it.date, it.projectId.ifBlank { investment.projectId }) }
        val createdTransactions = mutableListOf<Transaction>()
        var createdDebt: Debt?= null
        db.withTransaction {
            if (dao.getInvestmentById(investment.id) != null) return@withTransaction
            val pid = investment.projectId

            // 1. Record Investment Asset
            dao.insertInvestment(investment)
            
            // 2. Handle Funding Source
            when (fundingSourceType) {
                "Account" -> {
                    // Deduct from existing bank/cash
                    val account = dao.requireAccount(sourceName, pid)
                    applyAccountDelta(account.id, sourceName, -investment.invested)
                    val t = Transaction(
                        id = app.fynlo.logic.Ids.newId(),
                        date = investment.date,
                        type = "Expense",
                        amount = investment.invested,
                        fromAcct = sourceName, fromAcctId = account.id,
                        category = "Investment",
                        desc = "Invested in ${investment.name}",
                        ref = investment.id,
                        projectId = pid,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.insertTransaction(t)
                    createdTransactions += t
                    sync { setTransaction(t) }
                    syncAccountByName(sourceName)
                }
                "Debt" -> {
                    // Record a new Debt liability
                    debtDetails?.let {
                        val d = it.copy(updatedAt = System.currentTimeMillis())
                        dao.insertDebt(d)
                        createdDebt = d
                        val t = Transaction(
                            id = app.fynlo.logic.Ids.newId(),
                            date = investment.date,
                            type = "Info",
                            amount = investment.invested,
                            category = "Debt",
                            desc = "Investment funded by loan from ${d.name}",
                            ref = d.id,
                            tags = "journal_only",
                            projectId = pid,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.insertTransaction(t)
                        createdTransactions += t
                        sync { 
                            setDebt(d)
                            setTransaction(t) 
                        }
                    }
                }
                "Already Settled" -> {
                    // Historical entry - just a journal record for traceability
                    val t = Transaction(
                        id = app.fynlo.logic.Ids.newId(),
                        date = investment.date,
                        type = "Info", 
                        amount = investment.invested,
                        category = "Historical Record",
                        desc = "Asset established long back",
                        ref = investment.id,
                        projectId = pid,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.insertTransaction(t)
                    createdTransactions += t
                    sync { setTransaction(t) }
                }
            }
            
            // 3. Initial Valuation
            val v = InvestmentValuation(
                id = app.fynlo.logic.Ids.newId(),
                investmentId = investment.id,
                date = investment.date,
                value = investment.invested,
                notes = "Initial purchase"
            )
            dao.insertValuation(v)
            
            sync { 
                setInvestment(investment)
                setValuation(v)
            }
            recordUndo(
                action = "CREATE",
                entityType = "investment",
                entityId = investment.id,
                title = "Create investment: ${investment.name}",
                afterJson = undoJson.encodeToString(
                    InvestmentUndoBundle(
                        investment = investment,
                        transactions = createdTransactions,
                        linkedDebt = createdDebt,
                    )
                ),
                projectId = pid,
            )
        }
    }

    suspend fun addValuation(v: InvestmentValuation) {
        val (row, updated) = db.withTransaction {
            val result = dao.postValuation(v)
            requireOpenDate(v.date, result.first.projectId)
            result
        }
        sync {
            setValuation(row)
            updated?.let { setInvestment(it) }
        }
    }

    fun getValuationsForInvestment(invId: String) = dao.getValuationsForInvestment(invId)

    suspend fun deleteInvestment(investment: Investment) {
        // Legacy shim — use deleteInvestmentOnly, deleteInvestmentAndReverseAccount,
        // or deleteInvestmentAndLinkedLoan from the ViewModel based on user choice.
        deleteInvestmentOnly(investment)
    }
    suspend fun insertDebtWithDestination(debt: Debt, destinationAccount: String, projectId: String = debt.projectId) {
        requirePositivePrincipal(debt.amount)
        requireOpenDate(debt.date, projectId)
        db.withTransaction {
            if (dao.getDebtById(debt.id) != null) return@withTransaction
            val now = System.currentTimeMillis()
            // C03b Stage #3: resolve peopleId for the lender, same dedup
            // spine borrowers use. Empty-phone debts (e.g. credit cards
            // with no human counterparty) stay unlinked — peopleId is
            // optional, not required.
            val resolvedPeopleId =
                if (debt.peopleId.isNotEmpty()) debt.peopleId
                else findOrCreatePersonId(debt.name, debt.phone, projectId)
            val d = debt.copy(
                projectId = projectId,
                peopleId  = resolvedPeopleId,
                updatedAt = now,
                createdAt = if (debt.createdAt == 0L) now else debt.createdAt,
            )
            dao.insertDebt(d)
            val destinationAccountId = dao.requireAccount(destinationAccount, projectId).id
            applyAccountDelta(destinationAccountId, destinationAccount, debt.amount)
            val t = Transaction(app.fynlo.logic.Ids.newId(), debt.date, "Income", debt.amount, toAcct = destinationAccount, toAcctId = destinationAccountId, category = "Debt Received", desc = "Loan received from ${debt.name}", ref = d.id, notes = debt.notes, projectId = projectId, updatedAt = now, createdAt = now)
            dao.insertTransaction(t)
            recordAudit(
                action = "CREATE",
                entityType = "debt",
                entityId = d.id,
                title = "Debt created: ${d.name}",
                afterValue = "borrowed=${d.amount}:to=$destinationAccount:txn=${t.id}",
                amountDelta = d.amount,
                accountName = destinationAccount,
                projectId = projectId,
            )
            recordUndo(
                action = "CREATE",
                entityType = "debt",
                entityId = d.id,
                title = "Create debt: ${d.name}",
                afterJson = undoJson.encodeToString(DebtUndoBundle(debt = d, transactions = listOf(t))),
                projectId = projectId,
            )
            sync { setDebt(d); setTransaction(t) }
        }
        syncAccountByName(destinationAccount)
    }
    suspend fun deleteDebt(debt: Debt) {
        requireOpenDate(debt.date, debt.projectId)
        var linkedTxns = emptyList<Transaction>()
        var linkedPayments = emptyList<DebtPayment>()
        var didDelete = false
        db.withTransaction {
            val current = dao.getDebtById(debt.id) ?: return@withTransaction
            linkedTxns = dao.getTransactionsByRef(current.id)
            linkedTxns.forEach { txn ->
                requireOpenDate(txn.date, txn.projectId)
                reverseTransactionBalance(txn)
                dao.deleteTransaction(txn)
                tombstoneRemoteDoc("transactions", txn.id)
            }
            linkedPayments = dao.getDebtPaymentsForDebtOnce(current.id)
            linkedPayments.forEach { p ->
                dao.deleteDebtPayment(p)
                tombstoneRemoteDoc("debt_payments", p.id)
            }
            recordUndo(
                action = "DELETE",
                entityType = "debt",
                entityId = current.id,
                title = "Delete debt: ${current.name}",
                beforeJson = undoJson.encodeToString(
                    DebtUndoBundle(
                        debt = current,
                        transactions = linkedTxns,
                        payments = linkedPayments,
                    )
                ),
                projectId = current.projectId,
            )
            dao.deleteDebt(current)
            tombstoneRemoteDoc("debts", current.id)
            recordAudit(
                action = "DELETE",
                entityType = "debt",
                entityId = current.id,
                title = "Debt deleted: ${current.name}",
                beforeValue = "borrowed=${current.amount}:paid=${current.paid}",
                amountDelta = -current.amount,
                accountName = linkedTxns.firstOrNull { it.type.equals("Income", ignoreCase = true) }?.toAcct ?: "",
                projectId = current.projectId,
            )
            didDelete = true
        }
        if (!didDelete) return
        linkedTxns.forEach { sync { deleteTransaction(it.id) } }
        linkedPayments.forEach { sync { deleteDebtPayment(it.id) } }
        sync { deleteDebt(debt.id) }
        linkedTxns.map { it.fromAcct }.filter { it.isNotBlank() }.distinct().forEach { syncAccountByName(it) }
        linkedTxns.map { it.toAcct }.filter { it.isNotBlank() }.distinct().forEach { syncAccountByName(it) }
    }
    /** v3.3.0 — explicit, auditable rounding entry (signed roundingPaise on the payment row). */
    private suspend fun recordRoundingAudit(
        entityType: String,
        entityId: String,
        name: String,
        paymentId: String,
        roundingPaise: Long,
        penaltyPaise: Long,
        projectId: String,
    ) {
        if (roundingPaise == 0L) return
        val fmt = app.fynlo.logic.InterestEngine.formatPaiseRupees(kotlin.math.abs(roundingPaise))
        recordAudit(
            action = if (roundingPaise < 0L) "ROUNDING_WRITE_OFF" else "ROUNDING_ADJUSTMENT",
            entityType = entityType,
            entityId = entityId,
            title = if (roundingPaise < 0L) "Rounding write-off $fmt: $name" else "Rounding gain $fmt: $name",
            afterValue = "payment=$paymentId:roundingPaise=$roundingPaise:penaltyPaise=$penaltyPaise",
            amountDelta = 0.0,
            projectId = projectId,
            reason = "Whole-rupee settlement rounding (under ₹1).",
        )
    }

    internal suspend fun previewSplitReceipt(first: Payment, second: Payment, destination: String, total: Double) {
        check(simulation)
        require(first.loanId != second.loanId && first.id != second.id && first.projectId == second.projectId)
        require(first.date == second.date) { "Both shares must use the same receipt date." }
        require((first.amount.toBigDecimal() + second.amount.toBigDecimal()).compareTo(total.toBigDecimal()) == 0) {
            "The shares must add up to the original receipt."
        }
        val group = app.fynlo.logic.Ids.newId()
        for (part in listOf(first, second)) {
            require(dao.getPaymentById(part.id) == null) { "This payment already exists." }
            val note = listOf(part.notes, "Split receipt #$group").filter { it.isNotBlank() }.joinToString(" | ")
            insertPaymentWithDest(part.copy(notes = note), destination)
        }
    }

    suspend fun insertPaymentWithDest(payment: Payment, destinationAccount: String, projectId: String = payment.projectId) {
        requireOpenDate(payment.date, projectId)
        db.withTransaction {
            if (dao.getPaymentById(payment.id) != null) return@withTransaction
            val now = System.currentTimeMillis()
            val borrowerBefore = requireNotNull(dao.getBorrowerById(payment.loanId)) { "The original loan is missing." }
            require(ProjectScope.belongsToSelectedProject(borrowerBefore.projectId, projectId) && payment.amount.isFinite() && payment.amount > 0) {
                "Check the payment amount and selected ledger."
            }
            val account = dao.requireAccount(destinationAccount, projectId)
            // v3.3.0 — reject payments dated before the loan start (future dates allowed).
            requireValidPaymentDate(borrowerBefore.date, payment.date)
            // Lean v1: post split must match InterestPolicy.previewBorrowerPaymentPaise
            val aligned = if (
                app.fynlo.logic.InterestPolicy.usesPaiseMethod(borrowerBefore.intType)
            ) {
                val prior = dao.getPaymentsForLoanOnce(payment.loanId)
                app.fynlo.logic.InterestPolicy.alignBorrowerPaymentToPaisePreview(
                    borrowerBefore, payment, priorPayments = prior,
                )
            } else payment
            val p = aligned.copy(projectId = projectId, updatedAt = now, createdAt = if (aligned.createdAt == 0L) now else aligned.createdAt)
            dao.insertPayment(p)
            if (!simulation) Analytics.paymentCollected()
            // v3.3.0 — a back-dated payment changes every later row's split.
            resplitBorrowerPaymentsInDb(payment.loanId)

            // Credit the destination account with full payment amount
            applyAccountDelta(account.id, destinationAccount, p.amount)

            // Derive paid / paidPrincipal / paidInterest from the payments
            // table (single source of truth per
            // decisions/2026-05-26-c01-fix-strategy.md Stage 2). The Payment
            // row was just inserted above, so the rebuild query picks it up.
            dao.rebuildBorrowerPaidFromPayments()

            // Main repayment transaction (full amount received)
            val t = Transaction(
                id = "loan-payment-${p.id}",
                date = payment.date,
                type = "Income",
                amount = payment.amount,
                toAcct = destinationAccount, toAcctId = account.id,
                category = "Loan Repayment",
                desc = "Received from ${payment.name}",
                ref = payment.loanId,
                notes = payment.notes,
                projectId = projectId,
                updatedAt = now,
                createdAt = now
            )
            require(dao.getTransactionById(t.id) == null) { "Payment link already exists." }
            dao.insertTransaction(t)

            // Sync the updated borrower too
            val updatedBorrower = dao.getBorrowerById(payment.loanId)
            recordRoundingAudit("loan", payment.loanId, p.name, p.id, p.roundingPaise, p.penaltyPaise, projectId)
            recordAudit(
                action = "PAYMENT",
                entityType = "loan",
                entityId = payment.loanId,
                title = "Loan payment received: ${payment.name}",
                afterValue = "amount=${p.amount}:to=$destinationAccount:payment=${p.id}:txn=${t.id}",
                amountDelta = p.amount,
                accountName = destinationAccount,
                projectId = projectId,
                reason = "Interest payments are tracked separately; loan date remains the accrual start.",
            )
            recordUndo(
                action = "CREATE",
                entityType = "payment",
                entityId = p.id,
                title = "Loan payment: ${p.name}",
                afterJson = undoJson.encodeToString(
                    PaymentUndoBundle(payment = p, transactions = listOf(t), borrowerBefore = borrowerBefore)
                ),
                projectId = projectId,
            )
            sync {
                setPayment(p)
                setTransaction(t)
                updatedBorrower?.let { setBorrower(it) }
            }
        }
        syncAccountByName(destinationAccount)
    }
    suspend fun insertDebtPaymentWithSource(payment: DebtPayment, sourceAccount: String, projectId: String = payment.projectId) {
        requireOpenDate(payment.date, projectId)
        db.withTransaction {
            if (dao.getDebtPaymentById(payment.id) != null) return@withTransaction
            val now = System.currentTimeMillis()
            val debtBefore = requireNotNull(dao.getDebtById(payment.debtId)) { "The original debt is missing." }
            require(ProjectScope.belongsToSelectedProject(debtBefore.projectId, projectId) && payment.amount.isFinite() && payment.amount > 0) {
                "Check the payment amount and selected ledger."
            }
            val account = dao.requireAccount(sourceAccount, projectId)
            // v3.3.0 — reject payments dated before the debt start (future dates allowed).
            requireValidPaymentDate(debtBefore.date, payment.date)
            // Lean v1: post split must match InterestPolicy.previewDebtPaymentPaise
            val aligned = if (
                app.fynlo.logic.InterestPolicy.usesPaiseMethod(debtBefore.intType)
            ) {
                val prior = dao.getDebtPaymentsForDebtOnce(payment.debtId)
                app.fynlo.logic.InterestPolicy.alignDebtPaymentToPaisePreview(
                    debtBefore, payment, priorPayments = prior,
                )
            } else payment
            val p = aligned.copy(projectId = projectId, updatedAt = now, createdAt = if (aligned.createdAt == 0L) now else aligned.createdAt)
            dao.insertDebtPayment(p)
            resplitDebtPaymentsInDb(payment.debtId)

            // Debit source account with full payment amount
            applyAccountDelta(account.id, sourceAccount, -p.amount)

            // Derive paid / paidPrincipal / paidInterest from debt_payments
            // (single source of truth per
            // decisions/2026-05-26-c01-fix-strategy.md Stage 2). The
            // DebtPayment row was just inserted above, so the rebuild picks
            // it up.
            dao.rebuildDebtPaidFromDebtPayments()

            // interestPaid is still needed below for the auto-split
            // "Interest Expense" Transaction (an interest-only debt payment
            // shows up in P&L as a cost-of-borrowing line).
            val interestPaid = p.interest.coerceAtLeast(0.0)

            // Main repayment transaction (full amount paid)
            val t = Transaction(
                id = "debt-payment-${p.id}",
                date = payment.date,
                type = "Expense",
                amount = payment.amount,
                fromAcct = sourceAccount, fromAcctId = account.id,
                category = "Debt Repayment",
                desc = "EMI/payment for ${payment.name}",
                ref = payment.debtId,
                notes = payment.notes,
                projectId = projectId,
                updatedAt = now,
                createdAt = now
            )
            require(dao.getTransactionById(t.id) == null) { "Payment link already exists." }
            dao.insertTransaction(t)
            val paymentTransactions = mutableListOf(t)

            // If there's an interest portion, also create a separate "Interest Expense" entry
            // so it shows in P&L as cost of borrowing
            if (interestPaid > 0.01) {
                val intTxn = Transaction(
                    id = "debt-interest-${p.id}",
                    date = payment.date,
                    type = "Expense",
                    amount = interestPaid,
                    fromAcct = sourceAccount,
                    category = "Interest Expense",
                    desc = "Interest paid on ${payment.name}",
                    ref = payment.debtId,
                    notes = "Auto-split from debt payment",
                    projectId = projectId,
                    updatedAt = now,
                    createdAt = now
                )
                // Note: we do NOT double-deduct account balance here —
                // the account was already debited by the full payment amount above.
                // This is a JOURNAL ENTRY for P&L tracking only, not a cash movement.
                // We mark it with a special tag so it's excluded from cash calculations.
                val journalTxn = intTxn.copy(tags = "journal_only")
                require(dao.getTransactionById(journalTxn.id) == null)
                dao.insertTransaction(journalTxn)
                paymentTransactions += journalTxn
                sync { setTransaction(journalTxn) }
            }

            val updatedDebt = dao.getDebtById(payment.debtId)
            recordRoundingAudit("debt", payment.debtId, p.name, p.id, p.roundingPaise, p.penaltyPaise, projectId)
            recordAudit(
                action = "PAYMENT",
                entityType = "debt",
                entityId = payment.debtId,
                title = "Debt payment made: ${payment.name}",
                afterValue = "amount=${p.amount}:from=$sourceAccount:payment=${p.id}:txn=${t.id}:interest=$interestPaid",
                amountDelta = -p.amount,
                accountName = sourceAccount,
                projectId = projectId,
                reason = "Interest payments are tracked separately; debt date remains the accrual start.",
            )
            recordUndo(
                action = "CREATE",
                entityType = "debt_payment",
                entityId = p.id,
                title = "Debt payment: ${p.name}",
                afterJson = undoJson.encodeToString(
                    DebtPaymentUndoBundle(payment = p, transactions = paymentTransactions, debtBefore = debtBefore)
                ),
                projectId = projectId,
            )
            sync {
                setDebtPayment(p)
                setTransaction(t)
                updatedDebt?.let { setDebt(it) }
            }
        }
        syncAccountByName(sourceAccount)
    }
    suspend fun insertPerson(person: Person) { val now = System.currentTimeMillis(); val p = person.copy(updatedAt = now, createdAt = if (person.createdAt == 0L) now else person.createdAt); dao.insertPerson(p); sync { setPerson(p) } }
    suspend fun deletePerson(person: Person) { dao.deletePerson(person); sync { deletePerson(person.id) } }
    suspend fun insertBudget(budget: Budget) { val now = System.currentTimeMillis(); val b = budget.copy(updatedAt = now, createdAt = if (budget.createdAt == 0L) now else budget.createdAt); dao.insertBudget(b); sync { setBudget(b) } }
    suspend fun deleteBudget(budget: Budget) { dao.deleteBudget(budget); sync { deleteBudget(budget.category) } }
    suspend fun insertGoal(goal: Goal) { val now = System.currentTimeMillis(); val g = goal.copy(updatedAt = now, createdAt = if (goal.createdAt == 0L) now else goal.createdAt); dao.insertGoal(g); sync { setGoal(g) } }
    suspend fun deleteGoal(goal: Goal) { dao.deleteGoal(goal); sync { deleteGoal(goal.id) } }

    // ─── Investment Withdrawal Engine ──────────────────────────────────────────
    // Called when an FD matures, stocks sold, MF redeemed etc.
    // withdrawAmount: how much to withdraw (can be partial)
    // toAccount: bank account that receives the money
    // Returns the realized gain/loss for this withdrawal
    suspend fun withdrawFromInvestment(
        investment: Investment, withdrawAmount: Double, toAccount: String, accountId: String = ""
    ): Double {
        val today = java.time.LocalDate.now().toString()
        val posted = db.withTransaction {
            requireOpenDate(today, investment.projectId)
            val result = dao.postWithdrawal(investment, withdrawAmount, toAccount, accountId, today)
            recordUndo(
                action = "EDIT", entityType = "investment", entityId = investment.id,
                title = "Investment withdrawal: ${investment.name}",
                beforeJson = undoJson.encodeToString(
                    InvestmentEditUndoBundle(before = investment, createdTransactions = listOf(result.receipt))
                ),
                projectId = investment.projectId,
            )
            result
        }
        sync {
            setInvestment(posted.holding)
            setTransaction(posted.receipt)
            setAccount(posted.account)
        }
        return posted.gain
    }

    // ─── Restore Defaulted Borrower back to Active ────────────────────────────
    suspend fun restoreBorrowerToActive(borrower: Borrower) {
        val updated = db.withTransaction {
            val current = dao.getBorrowerById(borrower.id) ?: return@withTransaction null
            if (current.status != "Defaulted") return@withTransaction null
            current.copy(status = "Active", defaultDate = "", frozenInterest = 0.0,
                updatedAt = System.currentTimeMillis()).also { dao.insertBorrower(it) }
        } ?: return
        sync { setBorrower(updated) }
    }

    suspend fun markBorrowerDefaulted(borrower: Borrower) {
        val today = LocalDate.now().toString()
        val updated = db.withTransaction {
            val current = dao.getBorrowerById(borrower.id) ?: return@withTransaction null
            if (current.status == "Defaulted" || current.status == "WrittenOff") return@withTransaction null
            requireOpenDate(today, current.projectId)
            val payments = dao.getPaymentsForLoanOnce(current.id)
            val frozen = app.fynlo.logic.InterestPolicy.borrowerSnapshot(current, payments, today).interestBreakdown.accrued
            current.copy(status = "Defaulted", defaultDate = today, frozenInterest = frozen,
                updatedAt = System.currentTimeMillis()).also { dao.insertBorrower(it) }
        } ?: return
        sync { setBorrower(updated) }
    }

    suspend fun writeOffBorrower(borrower: Borrower, fromAccount: String = "Personal Cash") {
        val today = LocalDate.now().toString()
        val (updated, journal) = db.withTransaction {
            val current = dao.getBorrowerById(borrower.id) ?: return@withTransaction null
            if (current.status == "WrittenOff") return@withTransaction null
            requireOpenDate(today, current.projectId)
            val payments = dao.getPaymentsForLoanOnce(current.id)
            val outstanding = app.fynlo.logic.InterestPolicy.borrowerSnapshot(current, payments, today).totalReceivable
            require(outstanding > 0) { "There is no remaining balance to write off." }
            val now = System.currentTimeMillis()
            val saved = current.copy(status = "WrittenOff", updatedAt = now)
            val entry = Transaction(
                id = app.fynlo.logic.Ids.newId(), date = today, type = "Expense", amount = outstanding,
                category = "Bad Debt", desc = "Write-off: ${current.name}", ref = current.id,
                tags = "journal_only", projectId = current.projectId, updatedAt = now, createdAt = now
            )
            dao.insertBorrower(saved)
            dao.insertTransaction(entry)
            saved to entry
        } ?: return
        sync { setBorrower(updated); setTransaction(journal) }
    }

    fun getPaymentsForLoan(loanId: String) = dao.getPaymentsForLoan(loanId)

    suspend fun waiveBorrowerInterest(borrower: Borrower, amount: Double, reason: String) {
        requireOpenDate(
            java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")),
            borrower.projectId,
        )
        val targetId = borrower.id
        var updated: Borrower?= null
        db.withTransaction {
            val current = dao.getBorrowerById(targetId) ?: return@withTransaction
            val payments = dao.getPaymentsForLoanOnce(current.id)
            val remainingInterest = app.fynlo.logic.InterestPolicy.borrowerSnapshot(current, payments).interestDue
            val waiver = amount.coerceIn(0.0, remainingInterest)
            if (waiver <= 0.0) return@withTransaction

            val next = current.copy(
                interestWaived = current.interestWaived + waiver,
                updatedAt = System.currentTimeMillis(),
            )
            dao.insertBorrower(next)
            recordAudit(
                action = "WAIVE_INTEREST",
                entityType = "loan",
                entityId = next.id,
                title = "Interest waived: ${next.name}",
                beforeValue = "waived=${current.interestWaived}:interestOutstanding=$remainingInterest",
                afterValue = "waived=${next.interestWaived}:interestOutstanding=${(remainingInterest - waiver).coerceAtLeast(0.0)}",
                amountDelta = 0.0,
                projectId = next.projectId,
                reason = reason.ifBlank { "Interest grace/waiver" },
            )
            updated = next
        }
        updated?.let { sync { setBorrower(it) } }
    }

    // Only the backed-up correction flow may persist this simulated settlement.
    internal suspend fun previewSettlement(
        debt: Debt, mode: SettlementMode, amount: Double, date: String, payer: String,
        interestOnly: Boolean, reimburse: Boolean,
    ) {
        check(simulation)
        require(dao.getDebtById(debt.id) == debt) { "Debt changed. Reopen its statement." }
        require(amount.isFinite() && amount > 0 && amount.toBigDecimal().stripTrailingZeros().scale() <= 2 &&
            payer.isNotBlank()) { "Enter an exact amount and payer." }
        require(java.time.LocalDate.parse(date) <= java.time.LocalDate.now()) { "Enter an actual payment date." }
        requireValidPaymentDate(debt.date, date)
        requireOpenDate(date, debt.projectId)
        require(!reimburse || mode.paid)
        val policy = app.fynlo.logic.InterestPolicy
        val rows = dao.getDebtPaymentsForDebtOnce(debt.id)
        val now = System.currentTimeMillis()
        val part = if (interestOnly) "Interest" else "Principal"
        val note = "${mode.label} | $date | ${payer.trim()} | $part $amount" +
            if (reimburse) " | Reimbursement owed" else ""
        val annotated = debt.copy(notes = listOf(debt.notes, note).filter { it.isNotBlank() }.joinToString("\n"), updatedAt = now)
        require(debt.notes.lines().none { it.substringBefore(" | Reimbursement owed") == note.substringBefore(" | Reimbursement owed") }) { "This settlement is already recorded." }
        if (mode == SettlementMode.UNCONFIRMED) {
            dao.insertDebt(annotated)
            return
        }
        val atDate = policy.debtSnapshot(debt, rows, date)
        val current = policy.debtSnapshot(debt, rows)
        val limit = if (interestOnly) minOf(atDate.interestDue, current.interestDue)
            else minOf(atDate.principalOutstanding, current.principalOutstanding)
        require(amount <= limit + 0.000001) { "Amount exceeds the unpaid $part. Check earlier payments." }
        if (mode == SettlementMode.WAIVER) {
            require(interestOnly)
            dao.insertDebt(annotated.copy(interestWaived = debt.interestWaived + amount))
            return
        }
        require(rows.none { it.date > date }) { "Later payments exist. Review their allocation before backdating." }
        val id = "external-" + app.fynlo.logic.Ids.newId()
        val allocation = if (interestOnly) policy.CURRENT_PERIOD_INTEREST else policy.PRINCIPAL_REPAYMENT
        val period = policy.periodRangeFor(allocation, policy.debtCurrentInterestStartDate(debt, rows), date)
        val payment = DebtPayment(id, debt.id, debt.name, date, "$part Only", amount,
            principal = if (interestOnly) 0.0 else amount, interest = if (interestOnly) amount else 0.0,
            interestPeriodStartDate = period.first, interestPeriodEndDate = period.second,
            interestAllocationType = allocation, mode = mode.label, notes = note,
            projectId = debt.projectId, createdAt = now, updatedAt = now)
        dao.insertDebtPayment(payment)
        dao.insertDebt(annotated.copy(paid = debt.paid + amount, paidPrincipal = debt.paidPrincipal + payment.principal,
            paidInterest = debt.paidInterest + payment.interest))
        if (reimburse) {
            dao.insertDebt(Debt("reimburse-$id", payer.trim(), amount = amount, rate = 0.0, date = date,
                notes = "Reimburse payment $id for ${debt.name} #${debt.id}", projectId = debt.projectId,
                createdAt = now, updatedAt = now))
        }
    }

    suspend fun waiveDebtInterest(debt: Debt, amount: Double, reason: String) {
        requireOpenDate(
            java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")),
            debt.projectId,
        )
        val targetId = debt.id
        var updated: Debt?= null
        db.withTransaction {
            val current = dao.getDebtById(targetId) ?: return@withTransaction
            val payments = dao.getDebtPaymentsForDebtOnce(current.id)
            val remainingInterest = app.fynlo.logic.InterestPolicy.debtSnapshot(current, payments).interestDue
            val waiver = amount.coerceIn(0.0, remainingInterest)
            if (waiver <= 0.0) return@withTransaction

            val next = current.copy(
                interestWaived = current.interestWaived + waiver,
                updatedAt = System.currentTimeMillis(),
            )
            dao.insertDebt(next)
            recordAudit(
                action = "WAIVE_INTEREST",
                entityType = "debt",
                entityId = next.id,
                title = "Debt interest waived: ${next.name}",
                beforeValue = "waived=${current.interestWaived}:interestOutstanding=$remainingInterest",
                afterValue = "waived=${next.interestWaived}:interestOutstanding=${(remainingInterest - waiver).coerceAtLeast(0.0)}",
                amountDelta = 0.0,
                projectId = next.projectId,
                reason = reason.ifBlank { "Interest grace/waiver" },
            )
            updated = next
        }
        updated?.let { sync { setDebt(it) } }
    }

    suspend fun resetCloudSyncToLocal() {
        val manager = syncManager
        check(!manager.quotaPaused) { app.fynlo.data.remote.QUOTA_MESSAGE }
        require(manager.userId.isNotBlank()) { "Sign in before resetting cloud records." }
        manager.stopListening()
        try {
            app.fynlo.data.remote.replaceLiveCloudRecords(
                uid = manager.userId,
                snapshot = { Json.decodeFromString<BackupData>(getAllDataAsJson(manager.userId)) },
                upload = { pushAllLocalToFirestore() },
                sameSession = { manager === syncManager },
            )
        } finally {
            if (manager === syncManager) manager.startListening()
        }
    }

    suspend fun pushAllLocalToFirestore() {
        val manager = syncManager
        val uid = manager.userId
        if (uid.isEmpty()) return
        val fs = firestore
        manager.trackUpload(full = true) {
            var failed = 0

            suspend fun push(label: String, block: suspend () -> Unit) {
                check(manager === syncManager)
                runCatching { block() }
                    .onFailure { e ->
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        if (manager.handleQuota(e)) throw e
                        failed++
                        android.util.Log.e("FynloSync", "Push failed [$label]: ${e.message}")
                    }
            }

            dao.getAllBorrowers().first().forEach    { push("borrower:${it.id}")    { fs.setBorrower(it) } }
            dao.getAllTransactions().first().forEach { push("txn:${it.id}")         { fs.setTransaction(it) } }
            dao.getAllAccounts().first().forEach     { push("account:${it.id}")     { fs.setAccount(it) } }
            dao.getAllInvestments().first().forEach  { push("investment:${it.id}")  { fs.setInvestment(it) } }
            dao.getAllDebts().first().forEach        { push("debt:${it.id}")        { fs.setDebt(it) } }
            dao.getAllPayments().first().forEach     { push("payment:${it.id}")     { fs.setPayment(it) } }
            dao.getAllDebtPayments().first().forEach { push("debtPay:${it.id}")     { fs.setDebtPayment(it) } }
            dao.getAllPeople().first().forEach       { push("person:${it.id}")      { fs.setPerson(it) } }
            dao.getAllBudgets().first().forEach      { push("budget:${it.category}") { fs.setBudget(it) } }
            dao.getAllGoals().first().forEach        { push("goal:${it.id}")        { fs.setGoal(it) } }
            dao.getAllProjects().first().forEach     { push("project:${it.id}")     { fs.setProject(it) } }
            dao.getAllRecurringTransactionsOnce().forEach { push("recurring:${it.id}") { fs.setRecurring(it) } }
            push("history") { fs.publishHistory(dao.getAllNetWorthSnapshotsList()) }
            dao.getAllValuationsOnce().forEach       { push("valuation:${it.id}")   { fs.setValuation(it) } }
            dao.getAllAuditEventsOnce().forEach      { push("audit:${it.id}")       { fs.setAuditEvent(it) } }
            dao.getAllMonthlyCloses().first().forEach { push("month") { fs.setMonthlyClose(it) } }
            dao.getAllProofAttachments().first().forEach { push("proof") { fs.setProofAttachment(it) } }
            check(failed == 0) { "Some records could not be uploaded." }
        }
    }

    /**
     * Normalizes all legacy records (empty or "personal" projectId) to the
     * real project UUID. Called once on startup after projects are loaded.
     */
    suspend fun normalizeLegacyProjectIds(realProjectId: String) {
        db.withTransaction {
            dao.normalizeAccountProjectIds(realProjectId)
            dao.normalizeTransactionProjectIds(realProjectId)
            dao.normalizeBorrowerProjectIds(realProjectId)
            dao.normalizeInvestmentProjectIds(realProjectId)
            dao.normalizeDebtProjectIds(realProjectId)
            dao.normalizePeopleProjectIds(realProjectId)
            dao.normalizePaymentProjectIds(realProjectId)
            dao.normalizeDebtPaymentProjectIds(realProjectId)
            dao.normalizeBudgetProjectIds(realProjectId)
            dao.normalizeGoalProjectIds(realProjectId)
        }
    }

    /**
     * Push all local accounts to Firestore — fixes accounts missing from cloud.
     */
    suspend fun pushAllAccountsToFirestore() {
        val accounts = dao.getAllAccounts().first()
        accounts.forEach { account ->
            runCatching { firestore.setAccount(account) }
        }
    }

    /**
     * After normalizeLegacyProjectIds runs, push ALL collections to Firestore
     * so every device gets correct projectIds, not the legacy empty/"personal" ones.
     */
    fun getNetWorthSnapshots(pid: String) = dao.getNetWorthSnapshots(pid).map {
        app.fynlo.logic.NetWorthHistoryPolicy.trusted(it)
    }
    fun getAllNetWorthHistory(pid: String) = dao.getNetWorthSnapshots(pid)
    suspend fun recoverNetWorthHistory(projectId: String, repairs: List<NetWorthHistoryRepair>) = db.withTransaction {
        require(repairs.map { it.recovered.date }.distinct().size == repairs.size)
        for (repair in repairs) {
            val recovered = repair.recovered
            require(recovered.projectId == projectId &&
                recovered.captureSource == app.fynlo.logic.NetWorthHistoryPolicy.RECOVERED &&
                app.fynlo.logic.NetWorthHistoryPolicy.isTrusted(recovered))
            require(!java.time.LocalDate.parse(recovered.date).isAfter(java.time.LocalDate.now()))
            val old = dao.getNetWorthSnapshotForDate(recovered.date)
            val original = old?.originalSnapshotJson?.takeIf { it.isNotBlank() }
                ?: old?.let { Json.encodeToString(it) }.orEmpty()
            val replacement = recovered.copy(originalSnapshotJson = original)
            if (old == replacement) continue
            require(old == repair.expectedOriginal) { "Saved history changed. Review the recovery again." }
            require(old == null || (old.projectId == projectId && !app.fynlo.logic.NetWorthHistoryPolicy.isTrusted(old))) {
                "A complete total or another ledger's history must not be replaced."
            }
            dao.insertNetWorthSnapshot(replacement)
        }
    }
    suspend fun captureNetWorthSnapshot(projectId: String, date: String): NetWorthSnapshot = db.withTransaction {
        val pid = projectId.ifBlank { "personal" }
        val previous = dao.getNetWorthSnapshotForDate(date)
        // The legacy table keys by date alone. Never replace another project's history.
        require(previous == null || ProjectScope.belongsToSelectedProject(previous.projectId, pid)) {
            "Today's history belongs to another ledger. Its saved history has been kept."
        }
        fun belongs(id: String) = ProjectScope.belongsToSelectedProject(id, pid)
        val totals = app.fynlo.logic.NetWorthTotals.calculate(
            accounts = dao.getAllAccountsList().filter { belongs(it.projectId) },
            investments = dao.getSnapshotInvestments().filter { belongs(it.projectId) },
            borrowers = dao.getSnapshotBorrowers().filter { belongs(it.projectId) },
            debts = dao.getSnapshotDebts().filter { belongs(it.projectId) },
            payments = dao.getSnapshotPayments(),
            debtPayments = dao.getSnapshotDebtPayments(),
            asOf = date,
        )
        require(listOf(totals.netWorth, totals.totalAssets, totals.totalDebtPrincipal, totals.totalDebtInterest).all { it.isFinite() }) {
            "History could not be saved because a total needs review."
        }
        if (previous != null && previous.captureSource == app.fynlo.logic.NetWorthHistoryPolicy.LIVE &&
            app.fynlo.logic.NetWorthHistoryPolicy.isTrusted(previous) &&
            previous.netWorth == totals.netWorth && previous.totalAssets == totals.totalAssets &&
            previous.totalLiabilities == totals.totalDebtPrincipal + totals.totalDebtInterest
        ) return@withTransaction previous

        NetWorthSnapshot(date = date, netWorth = totals.netWorth, totalAssets = totals.totalAssets,
            totalLiabilities = totals.totalDebtPrincipal + totals.totalDebtInterest, projectId = pid,
            createdAt = System.currentTimeMillis(),
            captureSource = app.fynlo.logic.NetWorthHistoryPolicy.LIVE,
            sourceReference = "Complete local ledger; app ${app.fynlo.BuildConfig.VERSION_NAME}",
            originalSnapshotJson = previous?.originalSnapshotJson?.takeIf { it.isNotEmpty() }
                ?: previous?.takeUnless { app.fynlo.logic.NetWorthHistoryPolicy.isTrusted(it) }
                    ?.let { Json.encodeToString(it) }.orEmpty(),
        ).also { dao.insertNetWorthSnapshot(it) }
    }
    suspend fun deleteEmptyNetWorthSnapshots(pid: String): Int = dao.deleteEmptyNetWorthSnapshots(pid)

    /** Claim the day, post both sides and advance the schedule atomically, including on worker retries. */
    internal suspend fun postScheduledEntry(template: RecurringTransaction, date: String): Boolean {
        val posted = db.withTransaction {
            val current = dao.recurringById(template.id) ?: return@withTransaction null
            if (current != template || !app.fynlo.logic.RecurringSchedule.due(current, LocalDate.parse(date))) {
                return@withTransaction null
            }
            requireOpenDate(date, current.projectId)
            val now = System.currentTimeMillis()
            val id = java.util.UUID.nameUUIDFromBytes("recurring:${current.id}:$date".toByteArray()).toString()
            if (dao.getTransactionById(id) != null || dao.isRemoteDocDeleted("transactions", id)) return@withTransaction null
            val txn = TransactionValidator.sanitize(Transaction(
                id = id, date = date, type = current.type, amount = current.amount,
                fromAcct = current.fromAcct, toAcct = current.toAcct, fromAcctId = current.fromAcctId,
                toAcctId = current.toAcctId, category = current.category.ifBlank { current.type },
                desc = current.name, notes = "Auto-logged by recurring schedule",
                projectId = current.projectId, updatedAt = now, createdAt = now
            )).withResolvedAccountIds()
            val next = current.copy(lastRun = date, updatedAt = now)
            dao.insertTransaction(txn)
            applyTransactionBalance(txn)
            dao.insertRecurringTransaction(next)
            txn to next
        } ?: return false
        sync { setTransaction(posted.first); setRecurring(posted.second) }
        syncTouchedAccounts(listOf(posted.first))
        return true
    }

    fun getAllRecurringTransactions() = dao.getAllRecurringTransactions()
    suspend fun insertRecurringTransaction(r: app.fynlo.data.model.RecurringTransaction) {
        // C03b Stage #1c (3.2.89) — resolve account names to ids at write
        // time, mirroring the Transaction insertTransaction path. Future
        // RecurringWorker auto-fires will use the stored ids for
        // rename-safe balance updates.
        // An account name is only unique within its ledger. Keep explicit IDs
        // across renames and reject mismatched or ambiguous account references.
        suspend fun resolve(name: String, id: String): String =
            if (name.isBlank() && id.isBlank()) "" else dao.requireAccount(name, r.projectId, id).id
        val resolved = r.copy(
            fromAcctId = resolve(r.fromAcct, r.fromAcctId),
            toAcctId = resolve(r.toAcct, r.toAcctId),
        )
        val rec = resolved.copy(updatedAt = System.currentTimeMillis())
        dao.insertRecurringTransaction(rec); sync { setRecurring(rec) }
    }
    suspend fun deleteRecurringTransaction(r: app.fynlo.data.model.RecurringTransaction) {
        dao.deleteRecurringTransaction(r); sync { deleteRecurring(r.id) }
    }

    suspend fun pushAllCollectionsToFirestore() {
        val accounts      = dao.getAllAccounts().first()
        val transactions  = dao.getAllTransactions().first()
        val borrowers     = dao.getAllBorrowers().first()
        val investments   = dao.getAllInvestments().first()
        val debts         = dao.getAllDebts().first()
        val people        = dao.getAllPeople().first()
        accounts.forEach     { runCatching { firestore.setAccount(it) } }
        transactions.forEach { runCatching { firestore.setTransaction(it) } }
        borrowers.forEach    { runCatching { firestore.setBorrower(it) } }
        investments.forEach  { runCatching { firestore.setInvestment(it) } }
        debts.forEach        { runCatching { firestore.setDebt(it) } }
        people.forEach       { runCatching { firestore.setPerson(it) } }
    }

    /**
     * After normalization, push ONLY projectId-changed records back.
     * Safer than a full push — only updates what normalization changed.
     */
    suspend fun pushNormalizedProjectIds() {
        val accounts     = dao.getAllAccounts().first()
        val borrowers    = dao.getAllBorrowers().first()
        val transactions = dao.getAllTransactions().first()
        val debts        = dao.getAllDebts().first()
        val investments  = dao.getAllInvestments().first()
        // Only push records that have a non-personal projectId (actually normalized)
        accounts.filter    { it.projectId != "personal" }.forEach { runCatching { firestore.setAccount(it) } }
        borrowers.filter   { it.projectId != "personal" }.forEach { runCatching { firestore.setBorrower(it) } }
        transactions.filter{ it.projectId != "personal" }.forEach { runCatching { firestore.setTransaction(it) } }
        debts.filter       { it.projectId != "personal" }.forEach { runCatching { firestore.setDebt(it) } }
        investments.filter { it.projectId != "personal" }.forEach { runCatching { firestore.setInvestment(it) } }
    }

    /**
     * Takes a daily backup snapshot to Firestore.
     * Never backs up if accounts are empty. Runs silently once per day.
     */
    suspend fun takeBackupIfNeeded(uid: String) {
        val manager = syncManager
        if (uid.isBlank() || manager.userId != uid || manager.quotaPaused) return
        try {
            val today   = java.time.LocalDate.now().toString()
            val fs      = com.google.firebase.firestore.FirebaseFirestore.getInstance()
            val metaRef = fs.collection("users").document(uid)
                           .collection("backup_meta").document("last_backup")

            val lastBackup = metaRef.get().await().getString("date").orEmpty()
            if (lastBackup == today) return

            val summary = db.withTransaction { dao.dailyBackupSummary(today) } ?: return

            val backupRef = fs.collection("users").document(uid)
                             .collection("backups").document(today)

            // Write ONLY the summary document — no sub-collections
            // Sub-collections with dynamic IDs risk empty-ID crashes
            // The real data is already safe in Firestore main collections
            backupRef.set(summary).await()

            // Mark as backed up
            metaRef.set(mapOf("date" to today)).await()

        } catch (e: Exception) {
            if (manager === syncManager) manager.handleQuota(e)
            android.util.Log.e("Backup", "takeBackupIfNeeded failed: ${e.message}", e)
        }
    }

    /**
     * Permanent Wipe: Deletes ALL data for this user from both Room and Firestore.
     * This ensures a completely clean state for testing.
     */
    suspend fun wipeAllData() {
        check(syncManager.userId.isNotBlank()) { "Sign in before deleting your account." }
        clearLedger()
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun resetAllData(context: android.content.Context) = clearLedger()

    private suspend fun clearLedger() {
        val manager = syncManager
        val uid = manager.userId
        manager.stopListening()
        try {
            if (uid.isNotBlank()) {
                deleteFirestoreUserTree(com.google.firebase.firestore.FirebaseFirestore.getInstance(), uid)
            }
            check(manager === syncManager)
            db.withTransaction {
                dao.deleteAllAccounts()
                dao.deleteAllTransactions()
                dao.deleteAllBorrowers()
                dao.deleteAllPayments()
                dao.deleteAllInvestments()
                dao.deleteAllDebts()
                dao.deleteAllDebtPayments()
                dao.deleteAllPeople()
                dao.deleteAllProjects()
                dao.deleteAllBudgets()
                dao.deleteAllGoals()
                dao.deleteAllAuditEvents()
                dao.deleteAllDeletedRemoteDocs()
                dao.deleteAllMonthlyCloses()
                dao.deleteAllProofAttachments()
                dao.deleteAllUndoActions()
                dao.deleteAllSyncConflicts()
                dao.deleteAllValuations()
                dao.deleteAllRecurringTransactions()
                dao.deleteAllNetWorthSnapshots()
                dao.deleteAllFlowTemplates()
            }
        } catch (e: Exception) {
            if (manager === syncManager) manager.startListening()
            throw e
        }
    }

    suspend fun getAllDataAsJson(userId: String = ""): String {
        val draft = db.withTransaction {
            BackupData(
                schemaVersion = BackupIntegrity.CURRENT_SCHEMA_VERSION,
                appVersion    = app.fynlo.BuildConfig.VERSION_NAME,
                exportedAt    = java.time.Instant.now().toString(),
                userId        = userId,
                deviceName    = android.os.Build.MODEL ?: "",
                contentHash   = "",   // populated below after canonical-form hash
                accounts              = dao.getAllAccounts().first(),
                transactions          = dao.getAllTransactions().first(),
                borrowers             = dao.getAllBorrowers().first(),
                investments           = dao.getAllInvestments().first(),
                debts                 = dao.getAllDebts().first(),
                people                = dao.getAllPeople().first(),
                projects              = dao.getAllProjects().first(),
                payments              = dao.getAllPayments().first(),
                debtPayments          = dao.getAllDebtPayments().first(),
                budgets               = dao.getAllBudgets().first(),
                goals                 = dao.getAllGoals().first(),
                recurringTransactions = dao.getAllRecurringTransactionsOnce(),
                monthlyCloses         = dao.getAllMonthlyCloses().first(),
                proofAttachments      = dao.getAllProofAttachments().first(),
                netWorthSnapshots     = dao.getAllNetWorthSnapshotsList(),
                valuations = dao.getAllValuationsOnce(),
                auditEvents = dao.getAllAuditEventsOnce(),
            )
        }
        val hash = BackupIntegrity.computeHash(draft)
        return BackupIntegrity.exportJson.encodeToString(draft.copy(contentHash = hash))
    }

    /**
     * Restores from a v1 or v2 backup. Throws on:
     *  - `IllegalStateException` for an unsupported (newer) backup format
     *    — caller should surface "please update Fynlo Ledger".
     *  - `IllegalStateException` for a hash mismatch on a v2 backup
     *    — file is corrupted or modified; do not restore.
     *
     * If the integrity check passes, the existing data is wiped and the
     * backup is loaded atomically inside `db.withTransaction`.
     */
    suspend fun restoreDataFromJson(json: String) {
        val raw = Json.decodeFromString<BackupData>(json)
        when (val verdict = BackupIntegrity.check(raw)) {
            is BackupIntegrity.Check.Ok -> { /* fall through to restore */ }
            is BackupIntegrity.Check.UnsupportedVersion ->
                throw IllegalStateException(
                    "Backup format v${verdict.version} is newer than this " +
                    "app supports (max v${BackupIntegrity.CURRENT_SCHEMA_VERSION}). " +
                    "Update Fynlo Ledger and try again."
                )
            is BackupIntegrity.Check.HashMismatch ->
                throw IllegalStateException(
                    "Backup integrity check failed (SHA-256 hash mismatch). " +
                    "The file may be corrupted or modified — not restoring."
                )
        }
        // 3.2.77 — same sweep the v20→v21 / v21→v22 migrations apply to the
        // live DB, but at the restore boundary. A user importing a backup
        // exported before 3.2.75 would otherwise re-introduce "Cash in Hand"
        // and un-do the rename — the migration only fires on schema version
        // bump, not on restore-replace.
        require(BackupRestorePreviewer.hasRecords(raw)) { "This backup is empty. Your ledger has been kept." }
        val data = sanitizeLegacyCashName(raw)
        db.withTransaction {
            dao.deleteAllRecurringTransactions()
            dao.deleteAllValuations()
            dao.deleteAllNetWorthSnapshots()
            data.netWorthSnapshots.forEach { dao.insertNetWorthSnapshot(it) }
            // Clear everything first so a restore is a true replace, not a merge.
            dao.deleteAllAccounts(); dao.deleteAllTransactions(); dao.deleteAllBorrowers()
            dao.deleteAllInvestments(); dao.deleteAllDebts(); dao.deleteAllPeople(); dao.deleteAllProjects()
            dao.deleteAllPayments(); dao.deleteAllDebtPayments(); dao.deleteAllBudgets(); dao.deleteAllGoals()
            dao.deleteAllAuditEvents()
            dao.deleteAllMonthlyCloses(); dao.deleteAllProofAttachments(); dao.deleteAllUndoActions(); dao.deleteAllSyncConflicts()
            data.accounts.forEach { dao.insertAccount(it) }; data.transactions.forEach { dao.insertTransaction(it) }
            data.borrowers.forEach { dao.insertBorrower(it) }; data.investments.forEach { dao.insertInvestment(it) }
            data.debts.forEach { dao.insertDebt(it) }; data.people.forEach { dao.insertPerson(it) }
            data.projects.forEach { dao.insertProject(it) }
            data.payments.forEach { dao.insertPayment(it) }; data.debtPayments.forEach { dao.insertDebtPayment(it) }
            data.budgets.forEach { dao.insertBudget(it) }; data.goals.forEach { dao.insertGoal(it) }
            data.valuations.forEach { dao.insertValuation(it) }
            data.auditEvents.forEach { dao.insertAuditEvent(it) }
            data.recurringTransactions.forEach { dao.insertRecurringTransaction(it) }
            data.monthlyCloses.forEach { dao.insertMonthlyClose(it) }
            data.proofAttachments.forEach { dao.insertProofAttachment(it) }
            recordAudit(
                action = "RESTORE",
                entityType = "backup",
                entityId = "restore",
                title = "Backup restored",
                afterValue = "accounts=${data.accounts.size}:transactions=${data.transactions.size}:loans=${data.borrowers.size}:debts=${data.debts.size}:investments=${data.investments.size}",
                projectId = data.projects.firstOrNull()?.id ?: "personal",
            )
        }
    }

    /**
     * 3.2.77 — rewrite the legacy "Cash in Hand" string to "Personal Cash"
     * everywhere it appears as an account-name key inside a [BackupData].
     * Mirrors [app.fynlo.data.local.MIGRATION_21_22]'s field set so backup
     * restore stays consistent with the live-DB rename.
     *
     * Pure function on a value type — no DAO calls — easy to unit-test
     * if we want. Idempotent.
     */
    private fun sanitizeLegacyCashName(input: BackupData): BackupData {
        val OLD = "Cash in Hand"
        val NEW = "Personal Cash"
        if (!input.accounts.any { it.name == OLD } &&
            !input.transactions.any { it.fromAcct == OLD || it.toAcct == OLD } &&
            !input.borrowers.any { it.sourceAccount == OLD } &&
            !input.recurringTransactions.any { it.fromAcct == OLD || it.toAcct == OLD }) {
            return input  // fast-path no-op for post-3.2.75 backups
        }
        return input.copy(
            accounts              = input.accounts.map { if (it.name == OLD) it.copy(name = NEW) else it },
            transactions          = input.transactions.map { t ->
                t.copy(
                    fromAcct = if (t.fromAcct == OLD) NEW else t.fromAcct,
                    toAcct   = if (t.toAcct   == OLD) NEW else t.toAcct,
                )
            },
            borrowers             = input.borrowers.map { if (it.sourceAccount == OLD) it.copy(sourceAccount = NEW) else it },
            recurringTransactions = input.recurringTransactions.map { r ->
                r.copy(
                    fromAcct = if (r.fromAcct == OLD) NEW else r.fromAcct,
                    toAcct   = if (r.toAcct   == OLD) NEW else r.toAcct,
                )
            },
        )
    }
}

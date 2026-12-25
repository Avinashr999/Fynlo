package app.fynlo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fynlo.data.FinanceRepository
import app.fynlo.data.ProjectScope
import app.fynlo.data.RecalcCoordinator
import app.fynlo.data.RecentlyUsedTracker
import app.fynlo.data.RepositoryHelper
import app.fynlo.data.SyncStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import app.fynlo.data.model.*
import app.fynlo.logic.LedgerAccountability
import app.fynlo.logic.LedgerAccountabilityReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import app.fynlo.delegate.*

@HiltViewModel
class FinanceViewModel @Inject constructor(
    private val repository: FinanceRepository,
    private val recalcCoordinator: RecalcCoordinator,
    private val recentlyUsedTracker: RecentlyUsedTracker,
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Initial)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    // No replay on rotation, resume, sync, restore or sign-in.
    private val _entries = MutableSharedFlow<EntrySaved>(extraBufferCapacity = 32)
    internal val entries = _entries.asSharedFlow()
    private fun publishEntry(event: EntrySaved) {
        if (event.visibleIn(pid, isPrivacyMode.value)) _entries.tryEmit(event)
    }

    private val _feedbackEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val feedbackEvents: SharedFlow<String> = _feedbackEvents.asSharedFlow()

    fun showFeedback(message: String) {
        _feedbackEvents.tryEmit(message)
    }

    val syncStatus: StateFlow<SyncStatus>
        get() = repository.syncStatus
    val pendingCorrections get() = repository.pendingCorrections
    val cloudProgress get() = repository.cloudProgress

    // Local lists are ready after Room emits, even when cloud sign-in is unused.
    val localDataReady: StateFlow<Boolean> = combine(
        repository.allBorrowers,
        repository.allTransactions,
        repository.allAccounts,
        repository.allInvestments,
        repository.allDebts,
    ) { _, _, _, _, _ -> true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private fun runMoneyAction(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { block() }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    val message = if (e is FinanceRepository.ClosedPeriodException || e is RepositoryHelper.ClosedPeriodException) {
                        e.message ?: "This month is closed. Reopen it before editing."
                    } else {
                        e.message ?: "Action could not be completed."
                    }
                    _feedbackEvents.tryEmit(message)
                }
        }
    }

    val projectSyncDelegate = ProjectSyncDelegate(
        ViewModelContext(
            repository = repository, recalcCoordinator = recalcCoordinator, recentlyUsedTracker = recentlyUsedTracker, context = context,
            scope = viewModelScope, showFeedback = ::showFeedback, runMoneyAction = ::runMoneyAction, onEntry = ::publishEntry,
            currentProjectId = { "" }, today = { LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")) }
        )
    )

    private val pid get() = projectSyncDelegate.currentProjectId.value.ifEmpty { "personal" }
    private val today get() = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
    
    // Core context with properly resolved pid
    private val ctx = ViewModelContext(
        repository = repository, recalcCoordinator = recalcCoordinator, recentlyUsedTracker = recentlyUsedTracker, context = context,
        scope = viewModelScope, showFeedback = ::showFeedback, runMoneyAction = ::runMoneyAction, onEntry = ::publishEntry,
        currentProjectId = ::pid, today = ::today
    )

    internal val collectionStarts = app.fynlo.data.UserPreferences.collectionStarts(context)
        .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    internal fun setCollectionStart(loan: Borrower, start: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                app.fynlo.data.UserPreferences.setCollectionStart(context, loan, start)
                publishEntry(EntrySaved("Collection period saved", ledger = loan.projectId))
            } catch (error: java.io.IOException) {
                showFeedback("Could not save the collection view. Try again.")
            } catch (error: IllegalArgumentException) {
                showFeedback("Choose today or an earlier date.")
            }
        }
    }

    val isPrivacyMode = projectSyncDelegate.isPrivacyMode
    fun togglePrivacyMode() = projectSyncDelegate.togglePrivacyMode()
    val currentProjectId = projectSyncDelegate.currentProjectId
    val projects = projectSyncDelegate.projects
    val isSyncReady = combine(localDataReady, projectSyncDelegate.isSyncReady) { local, cloud ->
        local && (cloud || (context.applicationContext as? FynloApplication)?.authManager?.isSignedIn == false)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val currentProject = projectSyncDelegate.currentProject
    fun switchProject(projectId: String) = projectSyncDelegate.switchProject(projectId)
    fun createProject(project: Project, activate: Boolean = false) = projectSyncDelegate.createProject(project, activate)
    fun deleteProject(project: Project) = projectSyncDelegate.deleteProject(project)
    fun refresh(onComplete: () -> Unit) = projectSyncDelegate.refresh(onComplete)
    fun resetCloudSyncToLocal(onComplete: (Boolean) -> Unit) = projectSyncDelegate.resetCloudSyncToLocal(onComplete)
    fun resetAllData(context: android.content.Context, authManager: app.fynlo.data.AuthManager, onComplete: (Boolean) -> Unit) = projectSyncDelegate.resetAllData(context, authManager, onComplete)
    fun deleteAccountPermanently(authManager: app.fynlo.data.AuthManager, onResult: (Boolean) -> Unit) = projectSyncDelegate.deleteAccountPermanently(authManager, onResult)

    val borrowers: StateFlow<List<Borrower>> = combine(repository.allBorrowers, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val transactions: StateFlow<List<Transaction>> = combine(repository.allTransactions, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val allAccountsUnfiltered: StateFlow<List<Account>> = repository.allAccounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val accounts: StateFlow<List<Account>> = combine(repository.allAccounts, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val investments: StateFlow<List<Investment>> = combine(repository.allInvestments, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val debts: StateFlow<List<Debt>> = combine(repository.allDebts, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val payments: StateFlow<List<Payment>> = combine(repository.allPayments, borrowers) { rows, parents ->
        val ids = parents.mapTo(hashSetOf()) { it.id }
        rows.filter { it.loanId in ids }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val debtPayments: StateFlow<List<DebtPayment>> = combine(repository.allDebtPayments, debts) { rows, parents ->
        val ids = parents.mapTo(hashSetOf()) { it.id }
        rows.filter { it.debtId in ids }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val people: StateFlow<List<Person>> = combine(repository.allPeople, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val budgets: StateFlow<List<Budget>> = combine(repository.allBudgets, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val goals: StateFlow<List<Goal>> = combine(repository.allGoals, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val valuations: StateFlow<List<InvestmentValuation>> = combine(repository.allValuations, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val auditEvents: StateFlow<List<AuditEvent>> = combine(repository.allAuditEvents, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val monthlyCloses: StateFlow<List<MonthlyClose>> = combine(repository.allMonthlyCloses, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val openSyncConflicts: StateFlow<List<SyncConflict>> = combine(repository.openSyncConflicts, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val proofAttachments: StateFlow<List<ProofAttachment>> = combine(repository.allProofAttachments, currentProjectId) { list, pid ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, pid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val duplicatePrefs = context.getSharedPreferences("duplicate_review", android.content.Context.MODE_PRIVATE)
    private val decisions = MutableStateFlow(duplicatePrefs.getStringSet("separate", emptySet()).orEmpty().toSet())
    internal val separatePurchases = decisions.asStateFlow()

    @Synchronized
    internal fun markSeparate(keys: Set<String>) {
        if (keys.isEmpty()) return
        val updated = decisions.value + keys
        duplicatePrefs.edit().putStringSet("separate", updated).apply()
        decisions.value = updated
    }

    // Standalone duplicate decisions get a receipt. Approvals inside another form share its receipt.
    internal fun keepBothPurchases(key: String) {
        ctx.record("Both entries kept") {
            synchronized(this@FinanceViewModel) {
                val next = decisions.value + key
                check(duplicatePrefs.edit().putStringSet("separate", next).commit()) { "Could not save the decision." }
                decisions.value = next
            }
        }
    }

    internal fun addReviewedTransaction(
        transaction: Transaction, approved: Set<String>, repeatMonthly: Boolean,
        completed: (String?) -> Unit,
    ) {
        viewModelScope.launch {
            val error = try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    check(transaction.projectId == pid) { "Project changed. Reopen the transaction." }
                    repository.insertReviewedTransaction(transaction, approved)
                }
                null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                e.message ?: "Couldn’t save entry. Try again."
            }
            completed(error)
            if (error != null) return@launch
            publishEntry(EntrySaved(entryLabel(transaction.type), transaction.amount, transaction.projectId))
            // The original is committed. Retrying it if an optional follow-up fails could post it twice.
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    markSeparate(approved)
                    if (repeatMonthly) repository.insertRecurringTransaction(app.fynlo.logic.toRecurringTemplate(transaction))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showFeedback("Entry saved. Check duplicate decisions and any monthly schedule separately.")
            }
        }
    }

    internal suspend fun importReviewed(rows: List<app.fynlo.logic.BankStatementImport.RowResult.Ok>): Int {
        var count = 0
        for (row in rows) {
            if (row.transaction.projectId != pid) break
            val approved = row.matches.mapTo(mutableSetOf()) { it.key }
            try {
                repository.insertReviewedTransaction(row.transaction, approved)
                markSeparate(approved)
                count++
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                break
            }
        }
        if (count > 0) publishEntry(EntrySaved("$count imported", ledger = rows.first().transaction.projectId))
        return count
    }

    internal fun verifyWaiver(review: app.fynlo.logic.WaiverReview) = runMoneyAction {
        check(review.project == pid) { "Ledger changed. Review the waiver again." }
        repository.verifyWaiver(review)
        publishEntry(EntrySaved("Waiver verified. Balances unchanged.", ledger = review.project))
    }

    val financialAnalyticsDelegate = FinancialAnalyticsDelegate(ctx, transactions, accounts, investments, borrowers, debts, valuations, payments, debtPayments)
    private val reminderPrefs = context.getSharedPreferences("loan_review_choices", android.content.Context.MODE_PRIVATE)
    private val localReminders = MutableStateFlow(app.fynlo.data.remote.ReminderFields.read(reminderPrefs.all))
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val reminderChoices = repository.reminderSession.flatMapLatest { it?.values ?: localReminders }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val reminderStatus = repository.reminderSession.flatMapLatest {
        it?.status ?: flowOf("Reminders saved on this phone")
    }

    internal fun reconcile(account: Account, check: app.fynlo.logic.StatementCheck, completed: EntryResult) {
        ctx.record("Statement check saved", completed = completed) {
            require(account.projectId == pid) { "Reopen the account in the correct ledger." }
            app.fynlo.data.UserPreferences.saveStatementCheck(context, account, check)
        }
    }

    internal fun setAvailability(key: String, status: String, done: EntryResult) {
        ctx.record("Availability saved", completed = done) {
            check(context.getSharedPreferences("liquidity_review", 0).edit().putString(key, status).commit())
        }
    }

    internal fun checkSource(key: String, checked: Boolean, done: EntryResult) {
        ctx.record(if (checked) "Source checked" else "Returned to review", completed = done) {
            val edit = context.getSharedPreferences("receipt_review", 0).edit()
            check((if (checked) edit.putBoolean(key, true) else edit.remove(key)).commit())
        }
    }

    internal fun setReminder(row: app.fynlo.logic.LoanReminder, choice: String?) {
        if (row !in ledgerAccountabilityReport.value.reminders) return
        val sync = repository.syncManager.reminders
        if (sync != null) {
            sync.set(row.key,choice)
        } else {
            val project = pid
            viewModelScope.launch(Dispatchers.IO) {
                if (project != pid) return@launch
                if (reminderPrefs.edit().putString(row.key, choice).commit()) {
                    localReminders.value = app.fynlo.data.remote.ReminderFields.read(reminderPrefs.all)
                    publishEntry(EntrySaved(if (choice == null) "Reminder cleared" else "Reminder saved", ledger = project))
                } else showFeedback("Could not save the reminder. Try again.")
            }
        }
    }

    val ledgerAccountabilityReport: StateFlow<LedgerAccountabilityReport> = combine(
        combine(accounts, transactions, borrowers) { accts, txns, loans -> Triple(accts, txns, loans) },
        combine(debts, investments, payments) { debtRows, investmentRows, loanPayments -> Triple(debtRows, investmentRows, loanPayments) },
        combine(debtPayments, syncStatus) { debtPaymentRows, sync -> debtPaymentRows to sync },
        decisions, combine(auditEvents, financialAnalyticsDelegate.ledgerDay, reminderChoices) { events, day, prefs ->
            Triple(events, day, prefs)
        },
    ) { left, middle, right, separate, history ->
        LedgerAccountability.inspect(
            accounts = left.first, transactions = left.second, borrowers = left.third,
            debts = middle.first, investments = middle.second, payments = middle.third,
            debtPayments = right.first, syncStatus = right.second, separate = separate, auditEvents = history.first,
            today = history.second, reminderChoices = history.third,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LedgerAccountability.inspect(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), SyncStatus.Initialising))

    // Delegates
    val transactionDelegate = TransactionDelegate(ctx, transactions)
    val searchQuery = transactionDelegate.searchQuery
    val filteredTransactions = transactionDelegate.filteredTransactions
    fun updateSearchQuery(query: String) = transactionDelegate.updateSearchQuery(query)
    fun addTransaction(transaction: Transaction) = transactionDelegate.addTransaction(transaction)
    fun updateTransaction(transaction: Transaction) = bookRepairDelegate.preview("Edit transaction") {
        editTransaction(requireNotNull(dao.getTransactionById(transaction.id)), transaction)
    }
    fun editTransaction(old: Transaction, new: Transaction) = bookRepairDelegate.preview("Edit transaction") { editTransaction(old, new) }
    fun deleteTransaction(transaction: Transaction) = transactionDelegate.deleteTransaction(transaction)
    fun deleteTransactions(transactions: List<Transaction>) = transactionDelegate.deleteTransactions(transactions)
    fun executeFlow(result: FlowResult) = transactionDelegate.executeFlow(result)

    val lendingDelegate = LendingDelegate(ctx)
    fun addBorrowerWithSource(borrower: Borrower, source: String, completed: EntryResult) = lendingDelegate.addBorrowerWithSource(borrower, source, completed)
    fun deleteBorrower(borrower: Borrower) = lendingDelegate.deleteBorrower(borrower)
    fun updateBorrower(borrower: Borrower) = lendingDelegate.updateBorrower(borrower)
    fun updateBorrowerWithSource(borrower: Borrower, source: String, completed: EntryResult) = lendingDelegate.updateBorrowerWithSource(borrower, source, completed)
    fun restoreBorrowerToActive(borrower: Borrower) = lendingDelegate.restoreBorrowerToActive(borrower)
    fun markBorrowerDefaulted(borrower: Borrower) = lendingDelegate.markBorrowerDefaulted(borrower)
    fun writeOffBorrower(borrower: Borrower) = lendingDelegate.writeOffBorrower(borrower)
    fun collectLoanPayment(payment: Payment, destination: String, completed: EntryResult) = lendingDelegate.collectLoanPayment(payment, destination, completed)
    fun waiveBorrowerInterest(borrower: Borrower, amount: Double, reason: String) = lendingDelegate.waiveBorrowerInterest(borrower, amount, reason)

    val debtDelegate = DebtDelegate(ctx)
    fun updateDebt(debt: Debt) = debtDelegate.updateDebt(debt)
    fun updateDebtWithDestination(debt: Debt, destination: String, completed: EntryResult) = debtDelegate.updateDebtWithDestination(debt, destination, completed)
    fun addDebtWithDestination(debt: Debt, destination: String, completed: EntryResult) = debtDelegate.addDebtWithDestination(debt, destination, completed)
    fun deleteDebt(debt: Debt) = debtDelegate.deleteDebt(debt)
    fun payDebt(payment: DebtPayment, source: String, completed: EntryResult) = debtDelegate.payDebt(payment, source, completed)
    fun waiveDebtInterest(debt: Debt, amount: Double, reason: String) = debtDelegate.waiveDebtInterest(debt, amount, reason)

    val investmentDelegate = InvestmentDelegate(ctx)
    fun withdrawFromInvestment(investment: Investment, amount: Double, toAccount: String, accountId: String) =
        investmentDelegate.withdrawFromInvestment(investment, amount, toAccount, accountId)
    fun addInvestmentFundedByAccount(investment: Investment, accountName: String, accountId: String = "", completed: EntryResult? = null) = investmentDelegate.addInvestmentFundedByAccount(investment, accountName, accountId, completed)
    fun addInvestmentFundedByExistingDebt(investment: Investment, debt: Debt, completed: EntryResult? = null) = investmentDelegate.addInvestmentFundedByExistingDebt(investment, debt, completed)
    fun addInvestmentFundedByNewLoan(investment: Investment, newDebt: Debt, completed: EntryResult? = null) = investmentDelegate.addInvestmentFundedByNewLoan(investment, newDebt, completed)
    fun addInvestmentWithSource(investment: Investment, source: String, completed: EntryResult? = null) = investmentDelegate.addInvestmentWithSource(investment, source, completed)
    fun updateInvestmentValue(investment: Investment, newCurrentVal: Double) = investmentDelegate.updateInvestmentValue(investment, newCurrentVal)
    fun updateInvestment(investment: Investment, completed: EntryResult? = null) = investmentDelegate.updateInvestment(investment, completed)
    fun updateInvestmentFundedByAccount(investment: Investment, accountName: String, accountId: String = "", completed: EntryResult? = null) = investmentDelegate.updateInvestmentFundedByAccount(investment, accountName, accountId, completed)
    fun updateInvestmentFundedByExistingDebt(investment: Investment, debt: Debt, completed: EntryResult? = null) = investmentDelegate.updateInvestmentFundedByExistingDebt(investment, debt, completed)
    fun executeLinkedInvestment(investment: Investment, fundingSourceType: String, sourceName: String, debtDetails: Debt?= null) = investmentDelegate.executeLinkedInvestment(investment, fundingSourceType, sourceName, debtDetails)
    fun addValuation(v: InvestmentValuation, completed: EntryResult? = null) = investmentDelegate.addValuation(v, completed)
    fun getValuationsForInvestment(invId: String) = investmentDelegate.getValuationsForInvestment(invId)
    fun deleteInvestment(investment: Investment) = investmentDelegate.deleteInvestment(investment)
    fun deleteInvestmentAndReverseAccount(investment: Investment) = investmentDelegate.deleteInvestmentAndReverseAccount(investment)
    fun deleteInvestmentAndLinkedLoan(investment: Investment) = investmentDelegate.deleteInvestmentAndLinkedLoan(investment)

    val accountDelegate = AccountDelegate(ctx)
    fun quickEditBalance(accountName: String, newBalance: Double, oldBalance: Double, accountId: String = "") = bookRepairDelegate.preview("Correct account balance") { quickEditBalance(accountName, newBalance, oldBalance, accountId) }
    fun saveAccountFromDialog(previous: Account?, account: Account) {
        if (previous != null && kotlin.math.abs(previous.balance - account.balance) > 0.005) {
            bookRepairDelegate.previewAccount(previous, account, false)
        } else accountDelegate.saveAccountFromDialog(previous, account)
    }
    fun saveAccount(account: Account) = accountDelegate.saveAccount(account)
    fun transferOnDate(from: Account, to: Account, amount: Double, date: String, completed: EntryResult) =
        accountDelegate.transferBetweenAccounts(from, to, amount, completed, date)
    fun transferBetweenAccounts(from: Account, to: Account, amount: Double, completed: EntryResult) = accountDelegate.transferBetweenAccounts(from, to, amount, completed)
    fun closeAccount(account: Account) = accountDelegate.closeAccount(account)
    fun saveAndCloseAccountFromDialog(previous: Account?, account: Account) {
        if (previous != null && kotlin.math.abs(previous.balance - account.balance) > 0.005) {
            bookRepairDelegate.previewAccount(previous, account, true)
        } else accountDelegate.saveAndCloseAccountFromDialog(previous, account)
    }
    fun deleteUnusedAccount(account: Account) = accountDelegate.deleteUnusedAccount(account)

    val planningDelegate = PlanningDelegate(ctx)
    fun addPerson(person: Person, completed: EntryResult? = null) = planningDelegate.addPerson(person, completed)
    fun updatePerson(person: Person, completed: EntryResult? = null) = planningDelegate.updatePerson(person, completed)
    fun deletePerson(person: Person) = planningDelegate.deletePerson(person)
    fun addBudget(budget: Budget, completed: EntryResult? = null) = planningDelegate.addBudget(budget, completed)
    fun deleteBudget(budget: Budget) = planningDelegate.deleteBudget(budget)
    fun addGoal(goal: Goal, completed: EntryResult? = null) = planningDelegate.addGoal(goal, completed)
    fun deleteGoal(goal: Goal) = planningDelegate.deleteGoal(goal)
    val recurringTransactions = combine(ctx.repository.getAllRecurringTransactions(), currentProjectId) { list, project ->
        list.filter { ProjectScope.belongsToSelectedProject(it.projectId, project) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    fun addRecurringTransaction(r: RecurringTransaction, completed: EntryResult? = null) = planningDelegate.addRecurringTransaction(r, completed)
    fun deleteRecurringTransaction(r: RecurringTransaction) = planningDelegate.deleteRecurringTransaction(r)
    fun triggerDueRecurring(automatic: Boolean = false) = planningDelegate.triggerDueRecurring(automatic)

    val expenseAnalytics = financialAnalyticsDelegate.expenseAnalytics
    val financialSummary = financialAnalyticsDelegate.financialSummary
    fun getNetWorthSnapshots() = financialAnalyticsDelegate.getNetWorthSnapshots()
    fun getAllNetWorthHistory() = financialAnalyticsDelegate.getAllNetWorthHistory()
    fun saveSnapshotNow() {
        if (currentProjectId.value.isNotBlank()) financialAnalyticsDelegate.saveSnapshotNow()
    }

    val exportDelegate = ExportDelegate(ctx, accounts, transactions, borrowers, debts, investments, people, budgets, goals, payments, debtPayments, financialSummary, auditEvents, currentProject)
    fun exportAuditTrailCsv() = exportDelegate.exportAuditTrailCsv()
    suspend fun exportAllData() = exportDelegate.exportAllData()
    fun restoreData(json: String) = exportDelegate.restoreData(json)
    suspend fun restoreDataNow(json: String) = exportDelegate.restoreDataNow(json)
    suspend fun exportToCSV() = exportDelegate.exportToCSV()
    suspend fun exportDataToCSV(scope: String) = exportDelegate.exportDataToCSV(scope)
    suspend fun exportToPDF(outputStream: java.io.OutputStream, dateFormat: String = app.fynlo.logic.DateUtils.DEFAULT_COMPACT_PATTERN) = exportDelegate.exportToPDF(outputStream, dateFormat)
    suspend fun exportDataToPDF(outputStream: java.io.OutputStream, scope: String, dateFormat: String = app.fynlo.logic.DateUtils.DEFAULT_COMPACT_PATTERN) = exportDelegate.exportDataToPDF(outputStream, scope, dateFormat)
    suspend fun exportToXLSX(outputStream: java.io.OutputStream, dateFormat: String = app.fynlo.logic.DateUtils.DEFAULT_COMPACT_PATTERN) = exportDelegate.exportToXLSX(outputStream, dateFormat)

    val bookRepairDelegate = BookRepairDelegate(ctx)
    fun closeMonth(month: String, note: String = "") = bookRepairDelegate.closeMonth(month, note)
    fun reopenMonth(month: String, note: String = "") = bookRepairDelegate.reopenMonth(month, note)
    fun undoLastMoneyAction() = bookRepairDelegate.undoLastMoneyAction()
    /** A local review exercise. Never write a user account or create a remote operation. */
    internal fun showSampleConflict() {
        if (context.packageName != "app.fynlo.preview.light6proof" || isPrivacyMode.value) return
        val ledger = pid
        runMoneyAction {
            repository.dao.insertSyncConflict(SyncConflict("preview-review-$ledger", "accounts",
                "preview-only-$ledger", "Example only · Different account names",
                """{"name":"Travel cash"}""", """{"name":"Trip cash"}""", projectId = ledger))
        }
    }

    fun resolveSyncConflict(id: String, resolution: String) = bookRepairDelegate.resolveSyncConflict(id, resolution)
    fun addProofAttachment(ownerType: String, ownerId: String, displayName: String, mimeType: String, localUri: String, note: String = "") = bookRepairDelegate.addProofAttachment(ownerType, ownerId, displayName, mimeType, localUri, note)
    fun deleteProofAttachment(id: String) = bookRepairDelegate.deleteProofAttachment(id)

    val smartPrefillDelegate = SmartPrefillDelegate(ctx, expenseAnalytics, budgets)
    suspend fun rememberLastTransactionCategory(isIncome: Boolean) = smartPrefillDelegate.rememberLastTransactionCategory(isIncome)
    fun recordTransactionCategory(isIncome: Boolean, category: String) = smartPrefillDelegate.recordTransactionCategory(isIncome, category)
    suspend fun rememberLastRecurringCategory(isIncome: Boolean) = smartPrefillDelegate.rememberLastRecurringCategory(isIncome)
    fun recordRecurringCategory(isIncome: Boolean, category: String) = smartPrefillDelegate.recordRecurringCategory(isIncome, category)
    fun suggestBudgetCategory() = smartPrefillDelegate.suggestBudgetCategory()
    suspend fun rememberLastBudgetCategory() = smartPrefillDelegate.rememberLastBudgetCategory()
    fun recordBudgetCategory(category: String) = smartPrefillDelegate.recordBudgetCategory(category)
    suspend fun rememberLastCurrencyOrLocale(locale: java.util.Locale = java.util.Locale.getDefault()) = smartPrefillDelegate.rememberLastCurrencyOrLocale(locale)
    fun recordCurrency(code: String) = smartPrefillDelegate.recordCurrency(code)
    fun observeRecentCurrencies(n: Int = 5) = smartPrefillDelegate.observeRecentCurrencies(n)
}

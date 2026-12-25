package app.fynlo.ui.screens
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fynlo.FinanceViewModel
import app.fynlo.data.SyncStatus
import app.fynlo.data.model.Account
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.ui.dashboardRecentActivity
import app.fynlo.ui.components.LedgerDashboardSummary
import app.fynlo.ui.components.LedgerInterestToday
import app.fynlo.logic.isGeneratedJournalEntry
import app.fynlo.logic.isSpendingExpense
import app.fynlo.logic.LedgerAccountabilityReport
import app.fynlo.ui.components.AddTransactionDialog
import app.fynlo.ui.components.PortfolioBreakdownSheet
import app.fynlo.ui.theme.*
import java.util.Locale

/**
 * Modern neo-bank styled dashboard (prototype).
 * Airy layout, big hero number on a clean surface, soft cards, restrained
 * color. Reuses the exact data bindings and interactions of HomeScreen.
 */
@Composable
fun HomeScreenModern(viewModel: FinanceViewModel, onAdd: () -> Unit, accountsOnly: Boolean = false, onNavigateToScreen: (String) -> Unit = {}) {
    LaunchedEffect(accountsOnly) { app.fynlo.data.Analytics.screenView(if (accountsOnly) "Accounts" else "Home") }
    val haptic            = LocalHapticFeedback.current
    val summary           by viewModel.financialSummary.collectAsState()
    val accounts          by viewModel.accounts.collectAsState()
    val ledgerReport      by viewModel.ledgerAccountabilityReport.collectAsState()
    val syncStatus        by viewModel.syncStatus.collectAsState()
    val currentProjectId  by viewModel.currentProjectId.collectAsState()
    val currentProject    by viewModel.currentProject.collectAsState()
    val isSyncReady       by viewModel.isSyncReady.collectAsState()
    val isPrivacy         by viewModel.isPrivacyMode.collectAsState()
    val locale            = LocalLocale.current.platformLocale
    val currencyCode      = currentProject?.currency ?: "INR"
    var showAddTxn        by remember { mutableStateOf(false) }
    var addTxnIncome      by remember { mutableStateOf(false) }
    var accountDialogInitial by remember { mutableStateOf<Account?>(null) }
    var accountDialogDefaultType by remember { mutableStateOf("Bank") }
    var showAccountDialog by remember { mutableStateOf(false) }
    var transferFromAccount by remember { mutableStateOf<Account?>(null) }
    var showTransferDialog by remember { mutableStateOf(false) }
    var activeBreakdownType by remember { mutableStateOf<BreakdownType?>(null) }

    // C02 step 3: surface lastRecalcAt as a small "Last updated X ago"
    // subtitle below the hero net-worth number. Tells the user the figures
    // are fresh; reassures them the auto-recalc-on-launch (Stage 1) actually
    // ran. 0L means "no recalc has ever run" - rendered as "Not recalculated yet".
    val context = LocalContext.current
    val lastRecalcAt by app.fynlo.data.UserPreferences
        .lastRecalcAt(context).collectAsState(initial = 0L)

    fun fmt(v: Double) = if (isPrivacy) "Hidden" else CurrencyFormatter.exact(v, currencyCode, locale)

    // Map account name -> an icon based on its type (Bank/Cash/UPI/Trading)
    val typeByName = remember(accounts) { accounts.associate { it.name to it.type.lowercase() } }
    val iconFor: (String) -> ImageVector = { name ->
        when (typeByName[name]) {
            "cash"    -> Icons.Default.Payments
            "bank"    -> Icons.Default.AccountBalance
            "upi"     -> Icons.Default.Smartphone
            "trading" -> Icons.AutoMirrored.Filled.TrendingUp
            else      -> Icons.Default.AccountBalanceWallet
        }
    }

    // 3.2.59 - collect account/transaction lists once for both AddTxn dialog
    // and the orphan-repair banner.
    val allInvestmentsHome by viewModel.investments.collectAsState()
    val allDebtsHome by viewModel.debts.collectAsState()
    val allBorrowersHome by viewModel.borrowers.collectAsState()
    val allTransactionsHome by viewModel.transactions.collectAsState()
    val activeAccounts = remember(accounts) { accounts.filterNot { it.isClosedAccount() } }
    val activeAccountNames = remember(activeAccounts) { activeAccounts.map { it.name } }
    val cashInHandBreakdown = remember(activeAccounts) {
        activeAccounts
            .filter { it.isCashInHandAccount() }
            .associate { it.name to it.balance }
    }
    val bankCashBreakdown = remember(activeAccounts, cashInHandBreakdown) {
        val cashAccountIds = activeAccounts
            .filter { it.isCashInHandAccount() }
            .map { it.id }
            .toSet()
        activeAccounts
            .filterNot { it.id in cashAccountIds || it.type == app.fynlo.data.BUSINESS_PROFIT }
            .associate { it.name to it.balance }
    }
    val cashInHandTotal = remember(cashInHandBreakdown) { cashInHandBreakdown.values.sum() }
    val bankCashTotal = remember(bankCashBreakdown) { bankCashBreakdown.values.sum() }
    val accountNames = activeAccountNames
    val orphans = remember(allTransactionsHome, accountNames) {
        app.fynlo.logic.OrphanTransactionsScanner.scan(allTransactionsHome, accountNames)
    }
    val isFreshBook = activeAccounts.isEmpty() &&
        allTransactionsHome.isEmpty() &&
        allInvestmentsHome.isEmpty() &&
        allDebtsHome.isEmpty() &&
        allBorrowersHome.isEmpty()
    val latestMoneyActivityAt = remember(
        accounts,
        allTransactionsHome,
        allInvestmentsHome,
        allDebtsHome,
        allBorrowersHome,
        lastRecalcAt,
    ) {
        listOf(
            lastRecalcAt,
            accounts.maxOfOrNull { maxOf(it.createdAt, it.updatedAt) } ?: 0L,
            allTransactionsHome.maxOfOrNull { maxOf(it.createdAt, it.updatedAt) } ?: 0L,
            allInvestmentsHome.maxOfOrNull { maxOf(it.createdAt, it.updatedAt) } ?: 0L,
            allDebtsHome.maxOfOrNull { maxOf(it.createdAt, it.updatedAt) } ?: 0L,
            allBorrowersHome.maxOfOrNull { maxOf(it.createdAt, it.updatedAt) } ?: 0L,
        ).maxOrNull() ?: 0L
    }
    var showOrphanDialog by remember { mutableStateOf(false) }

    if (!isPrivacy) {
    if (showAddTxn) {
        AddTransactionDialog(
            onDismiss = { showAddTxn = false },
            projectId = viewModel.currentProjectId.collectAsState().value.ifBlank { "personal" },
            accountIds = accounts.groupBy { it.name }.mapValues { it.value.singleOrNull()?.id.orEmpty() },
            balances = accounts.groupBy { it.name }.mapNotNull { (name, rows) ->
                rows.singleOrNull()?.let { name to it.balance }
            }.toMap(),
            attach = { id, name, mime, uri -> viewModel.addProofAttachment("transaction", id, name, mime, uri) },
            onConfirm = viewModel::addReviewedTransaction,
            rememberLastCategory = { isIncome -> viewModel.rememberLastTransactionCategory(isIncome) },
            onRecordCategory = { isIncome, cat -> viewModel.recordTransactionCategory(isIncome, cat) },
            currencyCode    = currencyCode,
            initialIsIncome = addTxnIncome,
            cashAccounts    = accounts.filter { it.type.equals("Cash", ignoreCase = true) }.map { it.name },
            bankAccounts    = activeAccountNames,
            investmentNames = allInvestmentsHome.map { it.name },
            debtNames       = allDebtsHome.map { it.name },
            existingTransactions = allTransactionsHome,
        )
    }

    if (showAccountDialog) {
        val initial = accountDialogInitial
        val linkedCount = remember(initial, allTransactionsHome) {
            initial?.let { account ->
                allTransactionsHome.count { it.linksAccount(account) }
            } ?: 0
        }
        val canClose = initial != null && kotlin.math.abs(initial.balance) <= 0.005
        val canDelete = initial != null && linkedCount == 0
        AccountManageDialog(
            initial = initial,
            defaultType = accountDialogDefaultType,
            currencyCode = currencyCode,
            linkedTransactionCount = linkedCount,
            canTransfer = initial != null && activeAccounts.any { it.id != initial.id },
            canClose = canClose,
            canDelete = canDelete,
            onDismiss = { showAccountDialog = false },
            onConfirm = { account ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel.saveAccountFromDialog(initial, account)

                showAccountDialog = false
            },
            onTransfer = initial?.let { account ->
                {
                    transferFromAccount = account
                    showAccountDialog = false
                    showTransferDialog = true
                }
            },
            onClose = initial?.let { account ->
                { updatedAccount ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.saveAndCloseAccountFromDialog(account, updatedAccount)

                    showAccountDialog = false
                }
            },
            onDelete = initial?.let { account ->
                {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.deleteUnusedAccount(account)

                    showAccountDialog = false
                }
            },
        )
    }

    if (showTransferDialog) {
        AccountTransferDialog(
            from = transferFromAccount,
            accounts = activeAccounts,
            currencyCode = currencyCode,
            onDismiss = { showTransferDialog = false },
            onConfirm = viewModel::transferOnDate,
        )
    }

    if (showOrphanDialog) {
        app.fynlo.ui.components.OrphanRepairDialog(
            orphans      = orphans,
            accounts     = accountNames,
            currencyCode = currencyCode,
            onFix        = { old, new -> viewModel.editTransaction(old, new) },
            onDismiss    = { showOrphanDialog = false },
        )
    }

    if (activeBreakdownType != null) {
        val title = when (activeBreakdownType) {
            BreakdownType.IDLE_CASH -> "Office & Petty Cash Breakdown"
            BreakdownType.BANK_CASH -> "Bank and other accounts"
            BreakdownType.CASH_IN_HAND -> "Cash in Hand Breakdown"
            BreakdownType.GROWING_ASSETS -> "Growing Assets Breakdown"
            BreakdownType.HAND_LOANS -> "Hand Loans Breakdown"
            else -> ""
        }
        val icon = when (activeBreakdownType) {
            BreakdownType.IDLE_CASH -> Icons.Default.AccountBalance
            BreakdownType.BANK_CASH -> Icons.Default.AccountBalance
            BreakdownType.CASH_IN_HAND -> Icons.Default.Payments
            BreakdownType.GROWING_ASSETS -> Icons.AutoMirrored.Filled.TrendingUp
            BreakdownType.HAND_LOANS -> Icons.Default.Handshake
            else -> Icons.Default.Info
        }
        // 3.2.65 - fallback was Color.Gray; theme-aware now.
        val unknownTypeTint = MaterialTheme.colorScheme.onSurfaceVariant
        val color = when (activeBreakdownType) {
            BreakdownType.IDLE_CASH -> SemanticBlue
            BreakdownType.BANK_CASH -> SemanticBlue
            BreakdownType.CASH_IN_HAND -> Emerald500
            BreakdownType.GROWING_ASSETS -> SemanticAmber
            BreakdownType.HAND_LOANS -> Carbon500
            else -> unknownTypeTint
        }
        val data = when (activeBreakdownType) {
            BreakdownType.IDLE_CASH -> summary.accountBreakdown
            BreakdownType.BANK_CASH -> bankCashBreakdown
            BreakdownType.CASH_IN_HAND -> cashInHandBreakdown
            BreakdownType.GROWING_ASSETS -> {
                val combined = mutableMapOf<String, Double>()
                summary.investmentTypeBreakdown.forEach { (k, v) -> combined["$k (Invest)"] = v }
                summary.interestLendingBreakdown.forEach { (k, v) -> combined["$k (Loan)"] = v }
                combined
            }
            BreakdownType.HAND_LOANS -> summary.handLendingBreakdown
            else -> emptyMap()
        }
        PortfolioBreakdownSheet(title, data, icon, color, { activeBreakdownType = null }, currencyCode = currencyCode)
    }
    }

    if (!isSyncReady) {
        DashboardLoadingSkeleton()
        return
    }

    app.fynlo.ui.components.PullRefresh(viewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = TemplateScreenPadding)
    ) {
        Spacer(Modifier.height(8.dp))

        // 3.2.59 - orphan-transaction banner. Pre-3.2.59 the AddTransaction
        // dialog accepted free-text bank names that could miss the
        // canonical account row; surface the count + a one-tap repair
        // action so users can re-attach orphans to real accounts (which
        // then reflects in balances + net worth on next recalc).
        if (!isPrivacy && orphans.isNotEmpty()) {
            Surface(
                onClick = { showOrphanDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = SemanticAmber.copy(alpha = 0.12f),
                border = BorderStroke(0.5.dp, SemanticAmber.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Default.WarningAmber, null, tint = SemanticAmber, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${orphans.size} transaction${if (orphans.size == 1) "" else "s"} not linked to any account",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = SemanticAmber,
                        )
                        Text(
                            "Tap to re-point them so your balances reflect the spend.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Default.ArrowForward, null, tint = SemanticAmber, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (!accountsOnly) {
            val day by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
            val history = remember(currentProjectId) { viewModel.getAllNetWorthHistory() }
            val records by history.collectAsState(initial = emptyList())
            val trend = remember(records, currentProjectId, day, isPrivacy) {
                if (isPrivacy) emptyList() else app.fynlo.logic.NetWorthTimeline.from(records, day).days
                    .filter { it.projectId == currentProjectId && it.date >= day.minusMonths(6).toString() && it.netWorth.isFinite() }
                    .asReversed()
            }
            val lastUpdatedLabel = dashboardFreshnessLabel(latestMoneyActivityAt, isFreshBook, locale)
            var showBalanceBreakdown by rememberSaveable { mutableStateOf(false) }
            var explain by remember(currentProjectId) { mutableStateOf(false) }
            if (explain && !isPrivacy) WorthDetails(viewModel, onNavigateToScreen, { explain = false })
            LedgerDashboardSummary(
                netWorth = fmt(summary.netWorth),
                assets = fmt(summary.totalAssets),
                debts = fmt(summary.totalDebtPrincipal + summary.totalDebtInterest),
                freshness = lastUpdatedLabel,
                trend = trend,
                onNetWorth = { onNavigateToScreen("net_worth_hist") },
                onExplain = { if (!isPrivacy) explain = true },
                onAssets = { showBalanceBreakdown = !showBalanceBreakdown },
                onDebts = { onNavigateToScreen("loans_hub?tab=1") },
            )
            if (!isPrivacy && showBalanceBreakdown) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    val profits = activeAccounts.filter { it.type == app.fynlo.data.BUSINESS_PROFIT }
                    if (profits.isNotEmpty()) NeoInsightRow("Business profit accounts", fmt(profits.sumOf { it.balance }),
                        MaterialTheme.colorScheme.onSurface) { explain = true }
                    NeoInsightRow("Bank and other accounts", fmt(bankCashTotal), MaterialTheme.colorScheme.onSurface) { activeBreakdownType = BreakdownType.BANK_CASH }
                    NeoInsightRow("Cash in hand", fmt(cashInHandTotal), MaterialTheme.colorScheme.onSurface) { activeBreakdownType = BreakdownType.CASH_IN_HAND }
                    NeoInsightRow("Investments", fmt(summary.totalInvestments), MaterialTheme.colorScheme.onSurface) { onNavigateToScreen("invest") }
                    NeoInsightRow("Interest-bearing loans", fmt(summary.totalInterestLoans), MaterialTheme.colorScheme.onSurface) { explain = true }
                    TextButton({ explain = true }) { Text("Explain net worth and recent changes") }
                    NeoInsightRow("Interest-free loans", fmt(summary.totalHandLoans), MaterialTheme.colorScheme.onSurface) { activeBreakdownType = BreakdownType.HAND_LOANS }
                }
            }

            Spacer(Modifier.height(8.dp))

            val bookNeedsAttention = ledgerReport.criticalCount > 0
            if (!isPrivacy && bookNeedsAttention) {
                DashboardConfidenceCard(
                    report = ledgerReport,
                    syncStatus = syncStatus,
                    updatedAt = latestMoneyActivityAt,
                    isFreshBook = isFreshBook,
                    onOpenBookCheck = { onNavigateToScreen("book_check") },
                )
                Spacer(Modifier.height(12.dp))
            }

            if (isPrivacy) {
                app.fynlo.ui.components.LightGroup {
                    Text("Balances are hidden", style = MaterialTheme.typography.titleMedium)
                    Text("Show balances to add an entry or transfer money.", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { viewModel.togglePrivacyMode() }) { Text("Show balances") }
                }
            } else {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    NeoAction("Add", Icons.Default.Add, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) { onAdd() }
                    NeoAction("Expense", Icons.Default.NorthEast, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) { addTxnIncome = false; showAddTxn = true }
                    NeoAction("Transfer", Icons.Default.SwapHoriz, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) {
                        transferFromAccount = null
                        showTransferDialog = true
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            if (!isPrivacy && !isFreshBook) {
                DueToday(viewModel, day, ::fmt, onNavigateToScreen)
                Spacer(Modifier.height(12.dp))
            }
        } else if (!isPrivacy) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("All accounts", style = MaterialTheme.typography.titleMedium)
                    Text(fmt(activeAccounts.sumOf { it.balance }), style = MaterialTheme.typography.displaySmall)
                    Text("Cash, bank & other   " + fmt(activeAccounts.filterNot { it.type == app.fynlo.data.BUSINESS_PROFIT }.sumOf { it.balance }))
                    Text("Business profit   " + fmt(activeAccounts.filter { it.type == app.fynlo.data.BUSINESS_PROFIT }.sumOf { it.balance }))
                }
            }
        }
        val (profits, ordinary) = activeAccounts.partition { it.type == app.fynlo.data.BUSINESS_PROFIT }
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(if (accountsOnly) "By account" else "Accounts", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(fmt(activeAccounts.sumOf { it.balance }), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                if (!isPrivacy) TextButton(onClick = {
                    accountDialogInitial = null
                    accountDialogDefaultType = "Bank"
                    showAccountDialog = true
                }) {
                    Text(if (accountsOnly) "Add account" else "+", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { contentDescription = "Add Account" })
                }
            }
            if (activeAccounts.isEmpty()) {
                if (!isPrivacy) EmptyAccountsCard(
                    onAddAccount = {
                        accountDialogInitial = null
                        accountDialogDefaultType = "Bank"
                        showAccountDialog = true
                    },
                    onAddCash = {
                        accountDialogInitial = null
                        accountDialogDefaultType = "Cash"
                        showAccountDialog = true
                    },
                )
            } else {
                listOf(ordinary, profits).forEachIndexed { index, group ->
                    if (group.isEmpty()) return@forEachIndexed
                    val business = index == 1
                    var expanded by remember(group.first().projectId, business) { mutableStateOf(!business) }
                    if (profits.isNotEmpty()) {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(if (business) "Profit held in businesses" else "Cash, bank & other accounts",
                                Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            if (ordinary.isNotEmpty()) Text(fmt(group.sumOf { it.balance }), style = MaterialTheme.typography.titleSmall)
                            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                if (expanded) "Collapse" else "Expand")
                        }
                    }
                    if (expanded || profits.isEmpty()) group.forEach { account ->
                        NeoAccountRow(
                            name = account.name,
                            balance = fmt(account.balance),
                            icon = iconFor(account.name),
                            businessHeld = business,
                            onClick = { onNavigateToScreen("statement/${android.net.Uri.encode(account.name)}") },
                            onEdit = if (isPrivacy) null else ({
                                accountDialogInitial = account
                                showAccountDialog = true
                            }),
                        )
                    }
                }
            }
        }
        }
        if (accountsOnly && !isPrivacy) {
            if (activeAccounts.isNotEmpty()) TextButton(onClick = { onNavigateToScreen("statement_import") },
                modifier = Modifier.fillMaxWidth()) { Text("Import bank statement") }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                NeoAction("Transfer", Icons.Default.SwapHoriz, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) {
                    transferFromAccount = null
                    showTransferDialog = true
                }
                NeoAction("History", Icons.Default.History, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) {
                    viewModel.updateSearchQuery("")
                    onNavigateToScreen("history")
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Spacer(Modifier.height(12.dp))
        if (!accountsOnly && !isPrivacy && !isFreshBook) {
            val homePayments by viewModel.payments.collectAsState()
            val lentParts = remember(allBorrowersHome, homePayments, summary) {
                val rows = homePayments.groupBy { it.loanId }
                allBorrowersHome.filter { it.status !in listOf("Settled", "WrittenOff") }.map { borrower ->
                    app.fynlo.logic.InterestPolicy.borrowerSnapshot(borrower, rows[borrower.id].orEmpty())
                }.filter { it.principalOutstanding > 0.01 }
            }
            val lentPrincipal = lentParts.sumOf { it.principalOutstanding }
            val lentInterest = lentParts.sumOf { it.interestDue }
            app.fynlo.ui.components.LightGroup {
                app.fynlo.ui.components.LightDisclosure("Lent   " + fmt(lentPrincipal + lentInterest)) {
                    app.fynlo.ui.components.LightPair("Principal", fmt(lentPrincipal))
                    app.fynlo.ui.components.LightPair("Interest due", fmt(lentInterest))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                app.fynlo.ui.components.LightDisclosure("Owed   " + fmt(summary.totalDebtPrincipal + summary.totalDebtInterest)) {
                    app.fynlo.ui.components.LightPair("Principal", fmt(summary.totalDebtPrincipal))
                    app.fynlo.ui.components.LightPair("Interest payable", fmt(summary.totalDebtInterest))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (!accountsOnly) FinancialReview(viewModel, currencyCode)
        Spacer(Modifier.height(10.dp))

        // -- Insights ----------------------------------------------------------
        val hasDailyInterest =
            summary.dailyBorrowerInterestAccrued > 0.005 || summary.dailyDebtInterestAccrued > 0.005
        if (!isFreshBook && hasDailyInterest) {
            LedgerInterestToday(
                earned = fmt(summary.dailyBorrowerInterestAccrued),
                owed = fmt(summary.dailyDebtInterestAccrued),
                net = fmt(summary.dailyNetWorthInterestEffect),
            )
            Spacer(Modifier.height(8.dp))
        }

        if (isPrivacy) return@Column
        val recentTransactions = remember(allTransactionsHome) {
            dashboardRecentActivity(allTransactionsHome)
        }
        val accountIdToName = remember(accounts) { accounts.associate { it.id to it.name } }
        val recentImpacts = remember(allTransactionsHome, accounts) {
            buildBalanceImpactsByTransaction(allTransactionsHome, accounts)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Recent activity", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { viewModel.updateSearchQuery(""); onNavigateToScreen("history") }) {
                Text("History")
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.padding(start = 6.dp).size(16.dp))
            }
        }
        if (recentTransactions.isEmpty()) {
            Text("No transactions yet", Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        recentTransactions.forEach { txn ->
            key(txn.id) {
                TransactionItem(
                    txn = txn,
                    currencyCode = currencyCode,
                    isPrivacy = isPrivacy,
                    accountIdToName = accountIdToName,
                    bankAccounts = activeAccountNames,
                    balanceImpacts = recentImpacts[txn.id].orEmpty(),
                    showTimestamp = true,
                    compact = true,
                    onEdit = { updated -> viewModel.editTransaction(txn, updated) },
                    onDelete = { viewModel.deleteTransactions(listOf(txn)) },
                )
            }
        }

        Spacer(Modifier.height(32.dp))
    }
    }
}
private const val CLOSED_ACCOUNT_MARKER = "[fynlo:closed-account]"

internal fun Account.isClosedAccount(): Boolean = notes.contains(CLOSED_ACCOUNT_MARKER)

private fun Account.isCashInHandAccount(): Boolean {
    val normalizedType = type.trim().lowercase()
    val normalizedName = name.trim().lowercase()
    if (type == app.fynlo.data.BUSINESS_PROFIT) return false
    return normalizedType == "cash" ||
        "cash in hand" in normalizedName ||
        "personal cash" in normalizedName ||
        "petty cash" in normalizedName
}

private fun app.fynlo.data.model.Transaction.linksAccount(account: Account): Boolean =
    fromAcctId == account.id ||
        toAcctId == account.id ||
        (fromAcctId.isBlank() && fromAcct == account.name) ||
        (toAcctId.isBlank() && toAcct == account.name)

private data class MoneyMovementSummary(
    val income: Double,
    val expense: Double,
    val transfers: Double,
    val entries: Int,
) {
    val netFlow: Double get() = income - expense
}

private data class AutomationSummary(
    val recurringDue: Int,
    val budgetAlerts: Int,
    val recentLargeEntriesWithoutProof: Int,
) {
    val needsAttention: Int get() = recurringDue + budgetAlerts + recentLargeEntriesWithoutProof
}

private fun buildAutomationSummary(
    transactions: List<app.fynlo.data.model.Transaction>,
    budgets: List<app.fynlo.data.model.Budget>,
    recurring: List<app.fynlo.data.model.RecurringTransaction>,
    proofs: List<app.fynlo.data.model.ProofAttachment>,
    today: java.time.LocalDate,
): AutomationSummary {
    val recurringDue = recurring.count { app.fynlo.logic.RecurringSchedule.due(it, today) }
    val currentMonth = java.time.YearMonth.from(today)
    val monthlyExpenseByCategory = transactions
        .filter { it.isSpendingExpense() }
        .filter { txn -> runCatching { java.time.YearMonth.from(java.time.LocalDate.parse(txn.date)) }.getOrNull() == currentMonth }
        .groupBy { it.category.trim().lowercase() }
        .mapValues { (_, rows) -> rows.sumOf { it.amount } }
    val budgetAlerts = budgets.count { budget ->
        val spent = monthlyExpenseByCategory[budget.category.trim().lowercase()] ?: 0.0
        budget.limitAmount > 0.0 && spent / budget.limitAmount * 100.0 >= budget.alertThresholdPct
    }
    val proofOwnerIds = proofs.map { it.ownerId }.toSet()
    val recentProofWindowStart = today.minusDays(45)
    val recentLargeEntriesWithoutProof = transactions.count { txn ->
        val txnDate = runCatching { java.time.LocalDate.parse(txn.date) }.getOrNull()
        txn.amount >= 50_000.0 &&
            !txn.isGeneratedJournalEntry() &&
            txn.id !in proofOwnerIds &&
            txnDate != null &&
            !txnDate.isBefore(recentProofWindowStart)
    }
    return AutomationSummary(
        recurringDue = recurringDue,
        budgetAlerts = budgetAlerts,
        recentLargeEntriesWithoutProof = recentLargeEntriesWithoutProof,
    )
}

private fun List<app.fynlo.data.model.Transaction>.moneyMovementForDate(
    date: java.time.LocalDate,
): MoneyMovementSummary = moneyMovement { txn ->
    runCatching { java.time.LocalDate.parse(txn.date) }.getOrNull() == date
}

private fun List<app.fynlo.data.model.Transaction>.moneyMovementForMonth(
    month: java.time.YearMonth,
): MoneyMovementSummary = moneyMovement { txn ->
    runCatching { java.time.YearMonth.from(java.time.LocalDate.parse(txn.date)) }.getOrNull() == month
}

private fun List<app.fynlo.data.model.Transaction>.moneyMovement(
    include: (app.fynlo.data.model.Transaction) -> Boolean,
): MoneyMovementSummary {
    val scoped = filter(include)
    val income = scoped
        .filter { it.type.equals("Income", ignoreCase = true) }
        .sumOf { it.amount }
    val expense = scoped
        .filter { it.type.equals("Expense", ignoreCase = true) }
        .sumOf { it.amount }
    val transfers = scoped
        .filter { it.type.equals("Transfer", ignoreCase = true) }
        .sumOf { it.amount }
    return MoneyMovementSummary(
        income = income,
        expense = expense,
        transfers = transfers,
        entries = scoped.size,
    )
}

@Composable
private fun DashboardMovementStrip(
    todayMovement: MoneyMovementSummary,
    monthMovement: MoneyMovementSummary,
    dailyBorrowerInterest: Double,
    dailyDebtInterest: Double,
    dailyNetInterest: Double,
    currencyCode: String,
    locale: Locale,
    isPrivacy: Boolean,
    onOpenHistory: () -> Unit,
    onOpenMonthly: () -> Unit,
) {
    LedgerPanel {
        LedgerSectionTitle("Money movement", count = "${monthMovement.entries} this month")
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MovementMiniCard(
                title = "Today net",
                value = if (isPrivacy) "Hidden" else CurrencyFormatter.listRow(todayMovement.netFlow, currencyCode, locale),
                detail = "${todayMovement.entries} entries",
                color = if (todayMovement.netFlow < 0) SemanticRed else Emerald500,
                modifier = Modifier.weight(1f),
                onClick = onOpenHistory,
            )
            MovementMiniCard(
                title = "Month net",
                value = if (isPrivacy) "Hidden" else CurrencyFormatter.listRow(monthMovement.netFlow, currencyCode, locale),
                detail = if (isPrivacy) {
                    "Hidden"
                } else {
                    "In ${CurrencyFormatter.listRow(monthMovement.income, currencyCode, locale)} / Out ${CurrencyFormatter.listRow(monthMovement.expense, currencyCode, locale)}"
                },
                color = if (monthMovement.netFlow < 0) SemanticRed else Emerald500,
                modifier = Modifier.weight(1f),
                onClick = onOpenMonthly,
            )
        }
        if (dailyBorrowerInterest > 0.005 || dailyDebtInterest > 0.005) {
            Spacer(Modifier.height(8.dp))
            MovementMiniCard(
                title = "Daily interest",
                value = if (isPrivacy) "Hidden" else CurrencyFormatter.listRow(dailyNetInterest, currencyCode, locale),
                detail = if (isPrivacy) {
                    "Hidden"
                } else {
                    "Receivable ${CurrencyFormatter.listRow(dailyBorrowerInterest, currencyCode, locale)} / Payable ${CurrencyFormatter.listRow(dailyDebtInterest, currencyCode, locale)}"
                },
                color = if (dailyNetInterest < 0) SemanticRed else Emerald500,
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenMonthly,
            )
            Spacer(Modifier.height(4.dp))
            DashboardCaption("Live estimate only. Saved entries still control account balances.")
        }
    }
}

@Composable
private fun DashboardLoadingSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = TemplateScreenPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            "Opening your ledger…",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PremiumSkeletonBlock(height = 150.dp, radius = TemplateHeroRadius)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PremiumSkeletonBlock(Modifier.weight(1f), height = 72.dp)
            PremiumSkeletonBlock(Modifier.weight(1f), height = 72.dp)
        }
        PremiumSkeletonBlock(height = 116.dp, radius = TemplatePanelRadius)
        PremiumSkeletonBlock(height = 92.dp, radius = TemplateCardRadius)
    }
}

@Composable
private fun MovementMiniCard(
    title: String,
    value: String,
    detail: String,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = color.copy(alpha = 0.08f),
        border = BorderStroke(0.5.dp, color.copy(alpha = 0.20f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            DashboardCaption(title)
            Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold), color = color, maxLines = 1)
            DashboardCaption(detail, maxLines = 1)
        }
    }
}

@Composable
private fun DashboardCaption(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
        color = color.copy(alpha = 0.86f),
        maxLines = maxLines,
    )
}

@Composable
private fun TodayNetWorthMovementCard(
    movement: MoneyMovementSummary,
    currencyCode: String,
    locale: Locale,
    isPrivacy: Boolean,
    onOpenHistory: () -> Unit,
) {
    val netText = if (isPrivacy) "Hidden" else CurrencyFormatter.listRow(movement.netFlow, currencyCode, locale)
    val title = when {
        movement.entries == 0 -> "No money changes today"
        movement.netFlow > 0.005 -> "Net worth moved up today"
        movement.netFlow < -0.005 -> "Net worth moved down today"
        else -> "Net worth is steady today"
    }
    val detail = when {
        movement.entries == 0 -> "Add income, expense, loans, debts, or transfers and the reason will appear here."
        movement.transfers > 0.0 -> "Income and expenses changed by $netText. Transfers are tracked separately because they move money between accounts."
        else -> "Income minus expenses changed by $netText across ${movement.entries} entry${if (movement.entries == 1) "" else "ies"}."
    }
    Surface(
        onClick = onOpenHistory,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Emerald500.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Insights, null, tint = Emerald500)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                )
                DashboardCaption(detail)
            }
            Icon(Icons.AutoMirrored.Default.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MonthlyReviewCard(
    movement: MoneyMovementSummary,
    currencyCode: String,
    locale: Locale,
    isPrivacy: Boolean,
    onOpenMonthly: () -> Unit,
) {
    fun money(value: Double): String =
        if (isPrivacy) "Hidden" else CurrencyFormatter.listRow(value, currencyCode, locale)

    Surface(
        onClick = onOpenMonthly,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        "Review this month",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                    )
                    DashboardCaption("${movement.entries} ledger entries recorded")
                }
                Icon(Icons.AutoMirrored.Default.ArrowForward, null, tint = Emerald500)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MonthlyReviewMetric("Income", money(movement.income), Emerald500, Modifier.weight(1f))
                MonthlyReviewMetric("Expense", money(movement.expense), SemanticRed, Modifier.weight(1f))
                MonthlyReviewMetric("Net", money(movement.netFlow), if (movement.netFlow < 0) SemanticRed else Emerald500, Modifier.weight(1f))
            }
        }
    }
}
@Composable
private fun MonthlyReviewMetric(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = color.copy(alpha = 0.10f),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DashboardCaption(label, maxLines = 1)
            Text(value, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = color, maxLines = 1)
        }
    }
}

@Composable
private fun AutomationAssistantCard(
    summary: AutomationSummary,
    onOpenRecurring: () -> Unit,
    onOpenBudgets: () -> Unit,
    onOpenProofRecords: () -> Unit,
) {
    val needsAttention = summary.needsAttention > 0
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = if (needsAttention) SemanticAmber.copy(alpha = 0.10f) else Emerald500.copy(alpha = 0.08f),
        border = BorderStroke(
            0.5.dp,
            if (needsAttention) SemanticAmber.copy(alpha = 0.30f) else Emerald500.copy(alpha = 0.22f),
        ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        if (needsAttention) "Automation needs review" else "Automation is quiet",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (needsAttention) "${summary.needsAttention} useful check${if (summary.needsAttention == 1) "" else "s"} waiting"
                        else "Recurring, budgets, and proof reminders are clear",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (needsAttention) Icons.Default.NotificationsActive else Icons.Default.TaskAlt,
                    contentDescription = null,
                    tint = if (needsAttention) SemanticAmber else Emerald500,
                )
            }

            AutomationSignalRow(
                icon = Icons.Default.Repeat,
                title = "Recurring entries",
                value = summary.recurringDue,
                clearText = "No entries due",
                alertText = "due now",
                color = Emerald500,
                onClick = onOpenRecurring,
            )
            AutomationSignalRow(
                icon = Icons.Default.PieChart,
                title = "Budget watch",
                value = summary.budgetAlerts,
                clearText = "Budgets on track",
                alertText = "limit alerts",
                color = SemanticAmber,
                onClick = onOpenBudgets,
            )
            AutomationSignalRow(
                icon = Icons.Default.Description,
                title = "Proof reminders",
                value = summary.recentLargeEntriesWithoutProof,
                clearText = "Recent entries covered",
                alertText = "recent large entries",
                color = SemanticBlue,
                onClick = onOpenProofRecords,
            )
        }
    }
}

@Composable
private fun AutomationSignalRow(
    icon: ImageVector,
    title: String,
    value: Int,
    clearText: String,
    alertText: String,
    color: Color,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = RoundedCornerShape(12.dp), color = color.copy(alpha = 0.12f)) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.padding(8.dp).size(18.dp),
                    tint = color,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    if (value == 0) clearText else "$value $alertText",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (value == 0) MaterialTheme.colorScheme.onSurfaceVariant else color,
                )
            }
            Icon(Icons.AutoMirrored.Default.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun dashboardFreshnessLabel(
    updatedAt: Long,
    isFreshBook: Boolean,
    locale: Locale,
): String {
    if (isFreshBook) return "Ready for first entry"
    if (updatedAt <= 0L) return "Waiting for first update"
    if (System.currentTimeMillis() - updatedAt in 0L..59999L) return "Records updated just now"
    val label = android.text.format.DateUtils
        .getRelativeTimeSpanString(
            updatedAt,
            System.currentTimeMillis(),
            android.text.format.DateUtils.MINUTE_IN_MILLIS,
        )
        .toString()
        .replaceFirstChar { it.lowercase(locale) }
    return "Records updated $label"
}

@Composable
private fun DashboardConfidenceCard(
    report: LedgerAccountabilityReport,
    syncStatus: SyncStatus,
    updatedAt: Long,
    isFreshBook: Boolean,
    onOpenBookCheck: () -> Unit,
) {
    val statusColor = when {
        report.criticalCount > 0 -> SemanticRed
        report.warningCount > 0 -> SemanticAmber
        else -> Emerald500
    }
    val title = when {
        report.criticalCount > 0 -> "Book check needs attention"
        report.warningCount > 0 -> "Review available in Settings"
        else -> "Books checked"
    }
    val syncLabel = when (syncStatus) {
        SyncStatus.Synced -> "Cloud backup synced"
        SyncStatus.Syncing -> "Cloud backup saving"
        SyncStatus.Offline -> "Cloud backup waiting for network"
        SyncStatus.Initialising -> "Cloud backup getting ready"
        is SyncStatus.Error -> if (syncStatus.message == app.fynlo.data.remote.QUOTA_MESSAGE)
            "Cloud quota reached · Automatic retry" else "Cloud backup needs attention"
    }
    val freshness = if (updatedAt > 0L) {
        android.text.format.DateUtils.getRelativeTimeSpanString(
            updatedAt,
            System.currentTimeMillis(),
            android.text.format.DateUtils.MINUTE_IN_MILLIS,
        ).toString()
    } else {
        "No entries yet"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenBookCheck),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(statusColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (report.criticalCount > 0) Icons.Default.Warning else Icons.Default.Verified,
                    contentDescription = null,
                    tint = statusColor,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                DashboardCaption("$syncLabel - Last activity $freshness", maxLines = 1)
            }
            Text(
                "${report.score}/100",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = statusColor,
            )
        }
    }
}

@Composable
private fun FreshStartCard(
    projectName: String,
    onAddAccount: () -> Unit,
    onAddTransaction: () -> Unit,
    onCreateProject: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Emerald500.copy(alpha = 0.10f),
        border = BorderStroke(0.5.dp, Emerald500.copy(alpha = 0.24f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                app.fynlo.ui.components.FynloBrandMark(size = 44.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        "$projectName is ready",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    )
                    Text(
                        "Start with one account, then log the first money move.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GuidedActionChip("Account", Icons.Default.AccountBalance, Emerald500, Modifier.weight(1f), onAddAccount)
                GuidedActionChip("Transaction", Icons.AutoMirrored.Filled.ReceiptLong, SemanticBlue, Modifier.weight(1f), onAddTransaction)
                GuidedActionChip("Project", Icons.Default.Folder, SemanticAmber, Modifier.weight(1f), onCreateProject)
            }
        }
    }
}

@Composable
private fun DashboardNudges(
    dueSoonCount: Int,
    recentActivityCount: Int,
    onOpenDues: () -> Unit,
    onAddTransaction: () -> Unit,
) {
    val items = buildList {
        if (dueSoonCount > 0) {
            add(
                NudgeItem(
                    title = "$dueSoonCount due soon",
                    subtitle = "Review loans and debts due in 7 days",
                    icon = Icons.Default.Event,
                    color = SemanticAmber,
                    onClick = onOpenDues,
                )
            )
        }
        if (recentActivityCount == 0) {
            add(
                NudgeItem(
                    title = "No activity this week",
                    subtitle = "Log one entry to keep this book fresh",
                    icon = Icons.Default.Edit,
                    color = SemanticBlue,
                    onClick = onAddTransaction,
                )
            )
        }
    }.take(2)

    if (items.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            SmartNudgeCard(item)
        }
    }
}

private data class NudgeItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val color: Color,
    val onClick: () -> Unit,
)

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SmartNudgeCard(item: NudgeItem) {
    Surface(
        onClick = item.onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(item.color.copy(alpha = 0.12f)), Alignment.Center) {
                Icon(item.icon, null, Modifier.size(20.dp), tint = item.color)
            }
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                Text(item.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Default.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FirstRunChecklistCard(
    onAddAccount: () -> Unit,
    onAddExpense: () -> Unit,
    onGoLoans: () -> Unit,
    onGoInvest: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Emerald500.copy(alpha = 0.10f),
        border = BorderStroke(0.5.dp, Emerald500.copy(alpha = 0.28f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(Emerald500.copy(alpha = 0.16f)), Alignment.Center) {
                    Icon(Icons.Default.CheckCircle, null, Modifier.size(22.dp), tint = Emerald600)
                }
                Column(Modifier.weight(1f)) {
                    Text("Start your book", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Text("Add one account first, then record money movement from the right screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GuidedActionChip("Account", Icons.Default.AccountBalanceWallet, Emerald500, Modifier.weight(1f), onAddAccount)
                GuidedActionChip("Expense", Icons.Default.RemoveCircleOutline, SemanticRed, Modifier.weight(1f), onAddExpense)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GuidedActionChip("Loans", Icons.Default.Handshake, SemanticBlue, Modifier.weight(1f), onGoLoans)
                GuidedActionChip("Invest", Icons.AutoMirrored.Filled.TrendingUp, SemanticAmber, Modifier.weight(1f), onGoInvest)
            }
        }
    }
}

@Composable
private fun EmptyAccountsCard(
    onAddAccount: () -> Unit,
    onAddCash: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(Emerald500.copy(alpha = 0.12f)), Alignment.Center) {
                    Icon(Icons.Default.AccountBalanceWallet, null, Modifier.size(22.dp), tint = Emerald500)
                }
                Column(Modifier.weight(1f)) {
                    Text("No accounts yet", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    DashboardCaption("Add cash or a bank account to start tracking balances.")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GuidedActionChip("Cash", Icons.Default.Payments, Emerald500, Modifier.weight(1f), onAddCash)
                GuidedActionChip("Bank", Icons.Default.AccountBalance, SemanticBlue, Modifier.weight(1f), onAddAccount)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun GuidedActionChip(
    label: String,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 42.dp),
        shape = RoundedCornerShape(14.dp),
        color = color.copy(alpha = 0.12f),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, null, Modifier.size(17.dp), tint = color)
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = color, maxLines = 1)
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
}

@Composable
private fun NeoAction(label: String, icon: ImageVector, color: Color, modifier: Modifier, onClick: () -> Unit) {
    val primary = icon == Icons.Default.Add
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(15.dp),
        color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        contentColor = if (primary) MaterialTheme.colorScheme.onPrimary else color) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(10.sp, 15.sp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NeoAccountRow(
    businessHeld: Boolean,
    name: String,
    balance: String,
    icon: ImageVector,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?= null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                onClick = onClick,
                onLongClick = onEdit,
                )
                .heightIn(min = 52.dp)
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (businessHeld) Text("Business profit held externally",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                balance,
                modifier = Modifier.widthIn(max = 160.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(11.sp, 15.sp),
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
            Icon(Icons.Default.ChevronRight, null, Modifier.padding(start = 8.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider(modifier = Modifier.padding(start = 48.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountManageDialog(
    initial: Account?,
    defaultType: String,
    currencyCode: String,
    linkedTransactionCount: Int,
    canTransfer: Boolean,
    canClose: Boolean,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Account) -> Unit,
    onTransfer: (() -> Unit)?,
    onClose: ((Account) -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var type by remember(initial, defaultType) { mutableStateOf(initial?.type ?: defaultType) }
    var balance by remember(initial) {
        mutableStateOf(initial?.balance?.toBigDecimal()?.stripTrailingZeros()?.toPlainString() ?: "")
    }
    var expanded by remember { mutableStateOf(false) }
    var showCloseConfirm by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showBalanceConfirm by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<Account?>(null) }
    val accountTypes = listOf("Bank", "Cash", "UPI", "Trading", app.fynlo.data.BUSINESS_PROFIT)
    val amount = balance.toDoubleOrNull()
    val isValid = name.isNotBlank() && amount != null
    val balanceChanged = initial != null && amount != null && kotlin.math.abs(amount - initial.balance) > 0.005
    val canCloseEnteredAccount = initial != null && amount != null && kotlin.math.abs(amount) <= 0.005

    fun buildAccount(): Account = Account(
        id = initial?.id?.takeIf { it.isNotBlank() } ?: app.fynlo.logic.Ids.newId(),
        name = name.trim(),
        type = type,
        balance = amount ?: 0.0,
        icon = initial?.icon ?: "",
        color = initial?.color ?: "#3b82f6",
        notes = initial?.notes ?: "",
        projectId = initial?.projectId ?: "personal",
        createdAt = initial?.createdAt ?: 0L,
    )

    if (showCloseConfirm && initial != null) {
        app.fynlo.ui.components.FynloConfirmDialog(
            title = "Close account?",
            message = "${initial.name} will be hidden from new entries. Its old transactions stay in history.",
            confirmText = "Close account",
            onDismiss = { showCloseConfirm = false },
            onConfirm = {
                showCloseConfirm = false
                onClose?.invoke(buildAccount())
            },
        )
    }
    if (showDeleteConfirm && initial != null) {
        app.fynlo.ui.components.FynloConfirmDialog(
            title = "Delete account?",
            message = "${initial.name} has no linked transactions, so it can be removed. This cannot be undone.",
            confirmText = "Delete",
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                showDeleteConfirm = false
                onDelete?.invoke()
            },
        )
    }
    if (showBalanceConfirm) {
        app.fynlo.ui.components.FynloConfirmDialog(
            title = "Save balance change?",
            message = "This will add a balance correction so the account total matches your entry. Transaction history stays intact.",
            confirmText = "Save",
            onDismiss = {
                showBalanceConfirm = false
                pendingSave = null
            },
            onConfirm = {
                val account = pendingSave
                showBalanceConfirm = false
                pendingSave = null
                if (account != null) onConfirm(account)
            },
        )
    }

    app.fynlo.ui.components.FormDialog(
        title = if (initial == null) "Add Account" else "Edit Account",
        onDismiss = onDismiss,
        footer = {
            Column {
                TemplatePrimaryButton(
                    text = "Save Account",
                    enabled = isValid,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val account = buildAccount()
                        if (balanceChanged) {
                            pendingSave = account
                            showBalanceConfirm = true
                        } else {
                            onConfirm(account)
                        }
                    },
                )
                app.fynlo.ui.components.DisabledButtonHint(
                    when {
                        name.isBlank() -> "Enter an account name to continue"
                        amount == null -> "Enter a valid balance to continue"
                        else -> null
                    }
                )
            }
        },
    ) {
        app.fynlo.ui.components.LightAmount(balance, currencyCode, if (initial == null) "Opening balance" else "Balance", signed = true) {
            balance = it.filter { ch -> ch.isDigit() || ch == '.' || ch == '-' }
        }
        app.fynlo.ui.components.LightGroup {
        app.fynlo.ui.components.FormSectionLabel("Account details")
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = { Text("Account name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )
        Spacer(Modifier.height(12.dp))
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = !expanded },
        ) {
            OutlinedTextField(
                value = type,
                onValueChange = {},
                readOnly = true,
                label = { Text("Type") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                colors = app.fynlo.ui.components.lightFieldColors()
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                accountTypes.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = {
                            type = option
                            expanded = false
                        },
                    )
                }
            }
        }
        }
        Text(
            if (type == app.fynlo.data.BUSINESS_PROFIT && initial == null)
                "For profit already in Investments, use Move to profit account there to avoid counting it twice."
            else if (initial == null) "Opening balance for this account."
            else "Changing this creates a balance correction entry.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (initial != null) {
            Spacer(Modifier.height(18.dp))
            HorizontalDivider(color = TemplateBorder)
            Spacer(Modifier.height(14.dp))
            app.fynlo.ui.components.FormSectionLabel("Account actions")
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                enabled = canTransfer && onTransfer != null,
                onClick = { onTransfer?.invoke() },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.8.dp, TemplateBorder),
            ) {
                Icon(Icons.Default.SwapHoriz, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Transfer balance")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                enabled = canCloseEnteredAccount && onClose != null,
                onClick = { showCloseConfirm = true },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.8.dp, TemplateBorder),
            ) {
                Icon(Icons.Default.Block, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Close account")
            }
            Text(
                when {
                    canCloseEnteredAccount && balanceChanged -> "This will save the zero balance correction, then hide the account from new entries."
                    canCloseEnteredAccount -> "Closed accounts are hidden from new entries but history stays intact."
                    else -> "Set the balance to 0 or transfer the remaining balance before closing."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            OutlinedButton(
                enabled = canDelete && onDelete != null,
                onClick = { showDeleteConfirm = true },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.8.dp, SemanticRed.copy(alpha = 0.28f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = SemanticRed),
            ) {
                Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Delete account")
            }
            Text(
                if (canDelete) "Delete is available because this account has no transactions."
                else "$linkedTransactionCount linked transaction${if (linkedTransactionCount == 1) "" else "s"} found. Close it instead.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountTransferDialog(
    from: Account?,
    accounts: List<Account>,
    currencyCode: String,
    onDismiss: () -> Unit,
    onConfirm: (Account, Account, Double, String, app.fynlo.delegate.EntryResult) -> Unit,
) {
    var source by remember(from, accounts) { mutableStateOf(from ?: accounts.firstOrNull()) }
    var target by remember(from, accounts) { mutableStateOf(accounts.firstOrNull { it.id != source?.id }) }
    var amountText by remember(from) {
        mutableStateOf(from?.balance?.let { kotlin.math.abs(it).toBigDecimal().stripTrailingZeros().toPlainString() } ?: "")
    }
    var sourceExpanded by remember { mutableStateOf(false) }
    var targetExpanded by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val amount = amountText.toDoubleOrNull()
    val dateFormat = java.time.format.DateTimeFormatter.ofPattern("dd-MM-uuuu", java.util.Locale.ROOT)
        .withResolverStyle(java.time.format.ResolverStyle.STRICT)
    var dateText by remember { mutableStateOf(java.time.LocalDate.now().format(dateFormat)) }
    val date = runCatching { java.time.LocalDate.parse(dateText, dateFormat) }.getOrNull()
    val transferTargets = remember(accounts, source) { accounts.filter { it.id != source?.id } }
    val isValid = date != null && source != null && target != null && source?.id != target?.id && amount != null && amount.isFinite() && amount > 0.0

    LaunchedEffect(source?.id, accounts) {
        if (target == null || target?.id == source?.id) {
            target = accounts.firstOrNull { it.id != source?.id }
        }
    }

    app.fynlo.ui.components.FormDialog(
        title = "Transfer",
        onDismiss = onDismiss, saving = submitting,
        footer = {
            Column {
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                app.fynlo.ui.components.FormPrimaryButton(
                    saving = submitting,
                    review = app.fynlo.ui.components.EntryReview("Review transfer",
                        CurrencyFormatter.exact(amount ?: 0.0, currencyCode),
                        listOf("From" to source?.name.orEmpty(), "To" to target?.name.orEmpty(),
                            "Transfer date" to dateText,
                            "From balance after" to CurrencyFormatter.exact((source?.balance ?: 0.0) - (amount ?: 0.0), currencyCode),
                            "To balance after" to CurrencyFormatter.exact((target?.balance ?: 0.0) + (amount ?: 0.0), currencyCode)),
                        "Confirm transfer", "Your net worth stays the same. Transfers stay out of income and expenses."),
                    text = if (submitting) "Saving…" else "Transfer balance",
                    enabled = isValid && !submitting,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (!submitting) {
                            submitting = true
                            val selectedSource = source
                            val selectedTarget = target
                            if (selectedSource != null && selectedTarget != null) {
                                saveError = null
                                onConfirm(selectedSource, selectedTarget, amount ?: 0.0, requireNotNull(date).toString()) { error ->
                                    if (error == null) onDismiss() else {
                                        submitting = false
                                        saveError = error
                                    }
                                }
                            }
                        }
                    },
                )
                app.fynlo.ui.components.DisabledButtonHint(
                    when {
                        source == null -> "Choose the account to transfer from"
                        target == null -> "Choose an account to receive the balance"
                        source?.id == target?.id -> "Choose two different accounts"
                        amount == null || amount <= 0.0 -> "Enter a positive amount to continue"
                        else -> null
                    }
                )
            }
        },
    ) {
        app.fynlo.ui.components.LightAmount(amountText, currencyCode, "Amount") {
            amountText = it.filter { ch -> ch.isDigit() || ch == '.' }
        }
        app.fynlo.ui.components.LightGroup {
        if (from != null) app.fynlo.ui.components.FormSectionLabel("From")
        if (from != null) {
            Text(
                from.name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                CurrencyFormatter.exact(from.balance, currencyCode, LocalLocale.current.platformLocale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ExposedDropdownMenuBox(
                expanded = sourceExpanded,
                onExpandedChange = { sourceExpanded = !sourceExpanded },
            ) {
                OutlinedTextField(
                    value = source?.name ?: "",
                    label = { Text("From") },
                    onValueChange = {},
                    readOnly = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(sourceExpanded) },
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    colors = app.fynlo.ui.components.lightFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = sourceExpanded,
                    onDismissRequest = { sourceExpanded = false },
                ) {
                    accounts.forEach { account ->
                        DropdownMenuItem(
                            text = { Text("${account.name} - ${CurrencyFormatter.exact(account.balance, currencyCode, LocalLocale.current.platformLocale)}") },
                            onClick = {
                                source = account
                                sourceExpanded = false
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        ExposedDropdownMenuBox(
            expanded = targetExpanded,
            onExpandedChange = { targetExpanded = !targetExpanded },
        ) {
            OutlinedTextField(
                value = target?.name ?: "",
                label = { Text("To") },
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(targetExpanded) },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                colors = app.fynlo.ui.components.lightFieldColors()
            )
            ExposedDropdownMenu(
                expanded = targetExpanded,
                onDismissRequest = { targetExpanded = false },
            ) {
                transferTargets.forEach { account ->
                    DropdownMenuItem(
                        text = { Text("${account.name} - ${CurrencyFormatter.exact(account.balance, currencyCode, LocalLocale.current.platformLocale)}") },
                        onClick = {
                            target = account
                            targetExpanded = false
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        app.fynlo.ui.components.DatePickerField(dateText, { dateText = it }, "Transfer date", Modifier.fillMaxWidth())
        if (date == null) Text("Choose a valid date", color = MaterialTheme.colorScheme.error)
        }
        if (isValid) {
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().detailTile().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Balances after transfer", style = MaterialTheme.typography.titleMedium)
                val debit = requireNotNull(source)
                val credit = requireNotNull(target)
                val value = requireNotNull(amount)
                StatementLine(debit.name, CurrencyFormatter.exact(debit.balance - value, currencyCode))
                StatementLine(credit.name, CurrencyFormatter.exact(credit.balance + value, currencyCode))
                Text("Net worth stays the same", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun NeoInsightRow(
    label: String,
    value: String,
    color: Color,
    subtitle: String?= null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            Column {
                Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Text(value, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun NetWorthTrendCard(
    snaps: List<app.fynlo.data.model.NetWorthSnapshot>,
    cs: String,
    locale: Locale,
    isPrivacy: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.padding(16.dp)) {
            LedgerSectionTitle("Net worth trend", count = if (snaps.size >= 2) "30d" else null)
            Spacer(Modifier.height(10.dp))
            if (snaps.size < 2) {
                Box(Modifier.fillMaxWidth().height(80.dp), Alignment.Center) {
                    Text("Your trend appears as your balances change over time",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                val pts = snaps.takeLast(30)
                val minV = pts.minOf { it.netWorth }.toFloat()
                val maxV = pts.maxOf { it.netWorth }.toFloat()
                val range = (maxV - minV).takeIf { it > 0f } ?: 1f
                val up = pts.last().netWorth >= pts.first().netWorth
                val lineColor = if (up) Emerald500 else SemanticRed
                Canvas(Modifier.fillMaxWidth().height(82.dp)) {
                    val offs = pts.mapIndexed { i, s ->
                        val x = i * size.width / (pts.size - 1)
                        val y = size.height - ((s.netWorth.toFloat() - minV) / range) * size.height * 0.9f - size.height * 0.05f
                        Offset(x, y)
                    }
                    // filled area under the line
                    val area = androidx.compose.ui.graphics.Path().apply {
                        moveTo(offs.first().x, size.height)
                        offs.forEach { lineTo(it.x, it.y) }
                        lineTo(offs.last().x, size.height)
                        close()
                    }
                    drawPath(area, androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(lineColor.copy(alpha = 0.22f), lineColor.copy(alpha = 0f))))
                    for (i in 0 until offs.size - 1) {
                        drawLine(lineColor, offs[i], offs[i + 1], strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    }
                    drawCircle(lineColor, radius = 4.dp.toPx(), center = offs.last())
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    val startText = if (isPrivacy) "••••" else "$cs${String.format(locale, "%,.0f", pts.first().netWorth)}"
                    val endText   = if (isPrivacy) "••••" else "$cs${String.format(locale, "%,.0f", pts.last().netWorth)}"
                    Text(startText,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(endText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = lineColor)
                }
            }
        }
    }
}

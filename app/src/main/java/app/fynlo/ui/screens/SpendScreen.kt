package app.fynlo.ui.screens

import app.fynlo.logic.displayFromAcct
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import app.fynlo.logic.TransactionOrdering
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.Transaction
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.isGeneratedJournalEntry
import app.fynlo.logic.isSpendingExpense
import app.fynlo.ui.components.AddTransactionDialog
import app.fynlo.ui.components.FynloConfirmDialog
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import app.fynlo.ui.theme.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale




internal fun expenseDays(expenses: List<Transaction>): Map<String, List<Transaction>> =
    TransactionOrdering.newestFirst(expenses).groupBy { it.date }


@Composable
fun SpendScreen(viewModel: FinanceViewModel, navigate: (app.fynlo.ui.Screen) -> Unit) {
    LaunchedEffect(Unit) { app.fynlo.data.Analytics.screenView("Expenses") }
        val haptic = LocalHapticFeedback.current
val transactions by viewModel.transactions.collectAsState()
    val budgets      by viewModel.budgets.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val syncStatus by viewModel.syncStatus.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val locale       = LocalLocale.current.platformLocale
    var showDialog   by remember { mutableStateOf(false) }
    var showCategories by rememberSaveable { mutableStateOf(true) }

    // Month navigation
    var selectedMonth by remember { mutableStateOf(YearMonth.now()) }
    val monthFmt      = remember { DateTimeFormatter.ofPattern("MMMM yyyy") }
    val keyFmt        = remember { DateTimeFormatter.ofPattern("yyyy-MM") }
    val monthKey      = selectedMonth.format(keyFmt)
    val isCurrentMonth = selectedMonth == YearMonth.now()

    val allExpenses = remember(transactions) {
        transactions.filter { it.isSpendingExpense() }
    }
    val localDataReady by viewModel.localDataReady.collectAsState()
    val isInitialLoading = !localDataReady &&
        allExpenses.isEmpty()
    val expenses = remember(allExpenses, monthKey) {
        allExpenses.filter { it.date.startsWith(monthKey) }
    }
    val total    = remember(expenses) { expenses.sumOf { it.amount } }
    val byCat    = remember(expenses) {
        expenses.groupBy { it.category }
            .mapValues { e -> e.value.sumOf { it.amount } }
            .entries.sortedByDescending { it.value }
    }

    // C13 (3.2.23) - Home archetype: MoM delta on the hero so the user
    // sees "RsX this month, down Rs500 vs last month" at a glance per audit
    // acceptance ("1-second readability"). Previous month's total is
    // computed from the same `allExpenses` Flow - no extra fetch.
    val previousMonthKey = remember(selectedMonth) {
        selectedMonth.minusMonths(1).format(keyFmt)
    }
    val previousMonthTotal = remember(allExpenses, previousMonthKey) {
        allExpenses.filter { it.date.startsWith(previousMonthKey) }.sumOf { it.amount }
    }


    // 3.2.81 - hoisted from inside the dialog scope so ExpenseRow can
    // pass it to the edit dialog too.
    val allAccounts by viewModel.accounts.collectAsState()

    if (showDialog) {
        // 3.2.59 - wire real account / investment / debt names so the
        // source picker is a dropdown of existing entities.
        val allInvestments by viewModel.investments.collectAsState()
        val allDebts by viewModel.debts.collectAsState()
        AddTransactionDialog(
            onDismiss = { showDialog = false },
            projectId = viewModel.currentProjectId.collectAsState().value.ifBlank { "personal" },
            accountIds = allAccounts.groupBy { it.name }.mapValues { it.value.singleOrNull()?.id.orEmpty() },
            balances = allAccounts.groupBy { it.name }.mapNotNull { (name, rows) ->
                rows.singleOrNull()?.let { name to it.balance }
            }.toMap(),
            attach = { id, name, mime, uri -> viewModel.addProofAttachment("transaction", id, name, mime, uri) },
            onConfirm = viewModel::addReviewedTransaction,
            initialIsIncome = false,
            allowTypeSwitch = false,
            rememberLastCategory = { isIncome -> viewModel.rememberLastTransactionCategory(isIncome) },
            onRecordCategory = { isIncome, cat -> viewModel.recordTransactionCategory(isIncome, cat) },
            // also create a RecurringTransaction template alongside the
            currencyCode    = currencyCode,
            cashAccounts    = allAccounts.filter { it.type.equals("Cash", ignoreCase = true) }.map { it.name },
            bankAccounts    = allAccounts.map { it.name },
            investmentNames = allInvestments.map { it.name },
            debtNames       = allDebts.map { it.name },
            existingTransactions = transactions,
        )
    }

    val hidden by viewModel.isPrivacyMode.collectAsState()
    val today by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
    fun amount(value: Double) = if (hidden) "Hidden" else CurrencyFormatter.exact(value, currencyCode, locale)
    val days = remember(expenses) { expenseDays(expenses) }
    val names = remember(allAccounts) { allAccounts.map { it.name } }
    val accountsById = remember(allAccounts) { allAccounts.associate { it.id to it.name } }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        item(key = "overview") {
            LedgerPanel {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    IconButton(onClick = { selectedMonth = selectedMonth.minusMonths(1) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Previous month", tint = MaterialTheme.colorScheme.onSurface)
                    }
                    Text(selectedMonth.format(monthFmt),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                    IconButton(onClick = { if (!isCurrentMonth) selectedMonth = selectedMonth.plusMonths(1) },
                        enabled = !isCurrentMonth) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, "Next month",
                            tint = if (!isCurrentMonth) MaterialTheme.colorScheme.primary
                                   else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f))
                    }
                }

                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Total spent", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { showDialog = true }) {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                            Text("Add expense")
                        }
                    }
                    Text(amount(total), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                    Text(app.fynlo.logic.pluralize(expenses.size, "transaction"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!hidden && (previousMonthTotal > 0 || total > 0)) {
                        val delta = total - previousMonthTotal
                        val comparison = when {
                            delta > 0 -> "${amount(delta)} more"
                            delta < 0 -> "${amount(-delta)} less"
                            else -> "No change"
                        }
                        Text("${selectedMonth.minusMonths(1).format(monthFmt)}: ${amount(previousMonthTotal)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (isCurrentMonth) "So far, $comparison than last month" else comparison,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Category breakdown with FIXED budget %
                if (!hidden && byCat.isNotEmpty()) {
                    val colors = MaterialTheme.colorScheme
                    val segments = byCat.take(3).map { it.value } + byCat.drop(3).sumOf { it.value }
                    if (total > 0) Row(Modifier.fillMaxWidth().height(8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        segments.forEachIndexed { i, part ->
                            val fraction = (part / total).toFloat()
                            if (fraction > 0f && fraction.isFinite()) {
                                Spacer(Modifier.weight(fraction).fillMaxHeight().background(
                                    colors.primary.copy(alpha = 1f - i * .24f), RoundedCornerShape(4.dp)))
                            }
                        }
                    }
                    TextButton(onClick = { showCategories = !showCategories }, modifier = Modifier.fillMaxWidth()) {
                        Text("By category", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        Icon(if (showCategories) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                    }
                    if (showCategories) Column(Modifier.padding(bottom = 12.dp)) {
                        byCat.forEach { (category, spent) ->
                            val limit = budgets.find { it.category.equals(category, ignoreCase = true) }?.limitAmount
                            StatementLine(category, amount(spent))
                            if (limit != null && limit > 0) {
                                Text("${(spent / limit * 100).toInt()}% of ${amount(limit)} budget",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (spent > limit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

            }
        }

        item(key = "recentHeader") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent expenses", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = {
                    viewModel.updateSearchQuery("")
                    navigate(app.fynlo.ui.Screen.History)
                }) { Text("History") }
            }
        }
        days.forEach { (date, txns) ->
            item(key = "day:$date") {
                val day = runCatching { LocalDate.parse(date) }.getOrNull()
                val label = when (day) {
                    today -> "Today"
                    today.minusDays(1) -> "Yesterday"
                    else -> day?.format(DateTimeFormatter.ofPattern("EEE, d MMM", locale)) ?: date
                }
                Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(amount(txns.sumOf { it.amount }), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(txns, key = { "expense:" + it.id }) { txn ->
                ExpenseRow(txn, currencyCode, locale, hidden,
                    onDelete = {
                        viewModel.deleteTransaction(txn)

                    },
                    onEdit   = {
                        viewModel.editTransaction(txn, it)

                    },
                    bankAccounts = names,
                    accountIdToName = accountsById,
                )
                Spacer(Modifier.height(6.dp))
            }
        }
        item(key = "shortcuts") {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(app.fynlo.ui.Screen.Budgets to "Budgets", app.fynlo.ui.Screen.Recurring to "Recurring").forEach { (page, label) ->
                    Surface(onClick = { navigate(page) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.heightIn(min = 48.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(page.icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(label, Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        if (expenses.isEmpty()) item {
            Column {
                if (isInitialLoading) {
                    Text("Loading expenses",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    Spacer(Modifier.height(8.dp))
                    PremiumSkeletonList(rows = 4)
                } else {
                    app.fynlo.ui.components.EmptyStateIllustration(
                        type        = app.fynlo.ui.components.EmptyStateType.SPENDING,
                        onAction    = null,
                        actionLabel = "Add First Expense"
                    )
                }
            }
        }
        item { Spacer(Modifier.height(FabBottomPadding)) }
            }
    }

@Composable
private fun ExpenseRow(
    txn: Transaction,
    currencyCode: String,
    locale: Locale,
    hidden: Boolean,
    onDelete: () -> Unit = {},
    onEdit: (app.fynlo.data.model.Transaction) -> Unit = {},
    // 3.2.81 - propagate account names so EditTransactionDialog's new
    // Account picker (C13 #9) has real options instead of free-text.
    bankAccounts: List<String> = emptyList(),
    // C03b Stage #1b-2 (3.2.88) - id -> current Account.name lookup so
    // the row's sub-label reflects renames immediately.
    accountIdToName: Map<String, String> = emptyMap(),
) {
    val haptic = LocalHapticFeedback.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showEditDialog    by remember { mutableStateOf(false) }
    var showManagedEntry  by remember { mutableStateOf(false) }
    var menuOpen          by remember { mutableStateOf(false) }
    var deleteInProgress  by remember(txn.id) { mutableStateOf(false) }
    val isManagedEntry = txn.isGeneratedJournalEntry()

    if (showManagedEntry) {
        FynloConfirmDialog(
            title = "Managed entry",
            message = "This is generated from a loan or debt action. Edit or delete the original loan/debt payment to keep the ledger balanced.",
            confirmText = "OK",
            showDismissButton = false,
            onDismiss = { showManagedEntry = false },
            onConfirm = { showManagedEntry = false },
        )
    }
    if (showDeleteConfirm && !isManagedEntry) {
        FynloConfirmDialog(
            title = "Delete expense?",
            message = "Delete ${CurrencyFormatter.detail(txn.amount, currencyCode, locale)} ${txn.category}? This will reverse the account balance.",
            confirmText = "Delete",
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                if (!deleteInProgress) {
                    deleteInProgress = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onDelete()
                    showDeleteConfirm = false
                }
            },
        )
    }
    if (showEditDialog && !isManagedEntry) {
        app.fynlo.ui.components.EditTransactionDialog(
            transaction  = txn,
            bankAccounts = bankAccounts,
            currencyCode = currencyCode,
            onDismiss    = { showEditDialog = false },
            onConfirm    = { updated -> onEdit(updated); showEditDialog = false }
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(getCategoryIcon(txn.category), null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(txn.category, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                // C03b Stage #1b-2: resolve via id; falls back to stored name.
                Text(txn.desc.ifBlank { txn.displayFromAcct(accountIdToName) }.ifBlank { txn.date },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(if (hidden) "Hidden" else CurrencyFormatter.negativeExact(txn.amount, currencyCode, locale),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (hidden) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.MoreVert, "More", Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (isManagedEntry) {
                        DropdownMenuItem(
                            text = { Text("Managed by ledger") },
                            onClick = { menuOpen = false; showManagedEntry = true }
                        )
                    } else {
                        DropdownMenuItem(text = { Text("Edit") }, onClick = { menuOpen = false; showEditDialog = true })
                        DropdownMenuItem(text = { Text("Delete", color = SemanticRed) }, onClick = { menuOpen = false; showDeleteConfirm = true })
                    }
                }
            }
        }
    }
}

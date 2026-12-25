package app.fynlo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLocale
import app.fynlo.FinanceViewModel
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.MoneyTrail
import app.fynlo.logic.TransactionOrdering
import app.fynlo.logic.isCashMovementFor
import java.util.Locale
import app.fynlo.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountStatementScreen(
    accountName: String,
    viewModel: FinanceViewModel,
    onNavigateBack: () -> Unit
) {
    val transactions by viewModel.transactions.collectAsState()
    val accounts     by viewModel.accounts.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val currencySymbol = app.fynlo.logic.CurrencyUtils.symbolFor(currencyCode)
    val account      = accounts.singleOrNull { it.name == accountName }
    val locale       = LocalLocale.current.platformLocale
    val hidden by viewModel.isPrivacyMode.collectAsState()
    fun money(value: Double) = if (hidden) "Hidden" else CurrencyFormatter.exact(value, currencyCode, locale)

    // C03b Stage #1b-2 (3.2.88) — match by immutable account id first
    // (rename-safe), fall back to stored name for legacy orphan rows.
    val accountTransactions = transactions
        .filter { account != null && it.isCashMovementFor(account) }
        .let(TransactionOrdering::newestFirst)
    val balanceImpactsByTransaction = remember(transactions, accounts) {
        buildBalanceImpactsByTransaction(transactions, accounts)
    }
    val accountTrail = remember(account, transactions) {
        account?.let { MoneyTrail.account(it, transactions) }
    }

    var showEditDialog by remember { mutableStateOf(false) }
    var transfer by remember(account?.id) { mutableStateOf(false) }
    var month by remember(account?.id) { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val months = remember(accountTransactions) { accountTransactions.map { it.date.take(7) }.distinct().sortedDescending() }
    fun displayMonth(key: String) = runCatching {
        java.time.YearMonth.parse(key).format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy"))
    }.getOrDefault(key)
    val visible = accountTransactions.filter { month == null || it.date.take(7) == month }
    if (transfer && !hidden && account != null) AccountTransferDialog(
        null, listOf(account) + accounts.filter { it.id != account.id && !it.isClosedAccount() },
        currencyCode, { transfer = false }, viewModel::transferOnDate)

    if (showEditDialog && account != null) {
        QuickBalanceEditDialog(
            accountName    = accountName,
            currentBalance = account.balance,
            currencySymbol = currencySymbol,
            currencyCode   = currencyCode,
            onDismiss      = { showEditDialog = false },
            onConfirm      = { newBalance ->
                viewModel.quickEditBalance(accountName, newBalance, account.balance, account.id)
                showEditDialog = false
            }
        )
    }

    Scaffold(
        topBar = {
            LedgerDetailTopBar(
                title = accountName,
                subtitle = "Account statement · ${currentProject?.name ?: "Personal"}",
                onNavigateBack = onNavigateBack,
            ) {

            }
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(8.dp))
            // Balance and reconciliation stay together.
            if (account != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Current balance", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        DetailAmount(money(account.balance), if (!hidden && account.balance < 0) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface)
                        if (!hidden) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!account.isClosedAccount()) FilledTonalButton({ transfer = true }, Modifier.weight(1f)) { Text("Transfer") }
                            TextButton({ showEditDialog = true }, Modifier.weight(1f)) { Text("Edit balance") }
                        }
                        accountTrail?.let { trail ->
                            StatementLine("Inferred opening", money(trail.openingBalance))
                            AmountPair("Money in", money(trail.moneyIn), "Money out", money(trail.moneyOut),
                                app.fynlo.ui.theme.LedgerIncome, MaterialTheme.colorScheme.error)
                            if (!hidden) key(account.id) {
                                ReconcilePanel(viewModel, account, accountTransactions, currencyCode)
                            }
                        }
                    }
                }
            }

            if (accountTransactions.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No transactions for this account yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DetailHeading("Money movement", Modifier.weight(1f))
                    Box {
                        TextButton({ choosing = true }) { Text((month?.let { displayMonth(it) } ?: "All dates") + " · " + visible.size) }
                        DropdownMenu(choosing, { choosing = false }) {
                            DropdownMenuItem(text = { Text("All dates") }, onClick = { month = null; choosing = false })
                            months.forEach { item ->
                                DropdownMenuItem(text = { Text(displayMonth(item)) }, onClick = { month = item; choosing = false })
                            }
                        }
                    }
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                    contentPadding = PaddingValues(bottom = FabBottomPadding),
                ) {
                    items(visible, key = { it.id }) { txn ->
                        val focusedImpacts = balanceImpactsByTransaction[txn.id]
                            .orEmpty()
                            .filter { it.accountName == accountName }
                            .ifEmpty { balanceImpactsByTransaction[txn.id].orEmpty() }
                        TransactionItem(
                            txn            = txn,
                            currencyCode   = currencyCode,
                            isPrivacy      = hidden,
                            onEdit         = {
                                viewModel.editTransaction(txn, it)

                            },
                            onDelete       = {
                                viewModel.deleteTransaction(txn)

                            },
                            // 3.2.81 — propagate account names so the edit
                            // dialog's new Account picker shows real options.
                            bankAccounts   = accounts.map { it.name },
                            // C03b Stage #1b-2 (3.2.88) — id → current name
                            // for rename-reflective sub-label.
                            accountIdToName = accounts.associate { it.id to it.name },
                            balanceImpacts = focusedImpacts,
                            showTimestamp = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickBalanceEditDialog(
    accountName: String,
    currentBalance: Double,
    currencySymbol: String,
    currencyCode: String,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit
) {
    var input by remember { mutableStateOf(currentBalance.toBigDecimal().stripTrailingZeros().toPlainString()) }
    val newBalance = input.toDoubleOrNull()

    // C22 dialog universalization (3.2.53) — migrated from AlertDialog to
    // the canonical FormDialog pattern.
    app.fynlo.ui.components.FormDialog(
        title = "Edit Balance",
        onDismiss = onDismiss,
    ) {
        Text(
            "Set the correct balance for $accountName.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("New balance ($currencySymbol)")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value         = input,
            onValueChange = { input = it },
            placeholder   = { Text("0") },
            singleLine    = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier      = Modifier.fillMaxWidth(),
            shape         = RoundedCornerShape(12.dp),
        )
        if (newBalance != null) {
            Spacer(Modifier.height(8.dp))
            val diff = newBalance - currentBalance
            Text(
                if (diff >= 0) "+ ${CurrencyFormatter.exact(diff, currencyCode)} will be added"
                else "${CurrencyFormatter.negativeExact(diff, currencyCode)} will be deducted",
                style = MaterialTheme.typography.bodySmall,
                color = if (diff >= 0) Emerald500 else SemanticRed,
            )
        }

        Spacer(Modifier.height(20.dp))
        TemplatePrimaryButton(
            text = "Update Balance",
            onClick = { newBalance?.let { onConfirm(it) } },
            enabled = newBalance != null,
            modifier = Modifier.fillMaxWidth(),
        )
        app.fynlo.ui.components.DisabledButtonHint(
            if (newBalance == null) "Enter a valid amount to continue" else null
        )
    }
}

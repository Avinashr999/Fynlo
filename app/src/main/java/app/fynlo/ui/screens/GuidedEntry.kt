package app.fynlo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.*
import app.fynlo.data.model.*
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.Ids
import app.fynlo.ui.components.*

@Composable
internal fun GuidedEntry(vm: FinanceViewModel, close: () -> Unit, action: (String) -> Unit) {
    val active by vm.currentProject.collectAsState()
    val ledger = active?.name ?: "Personal"
    val code = active?.currency ?: "INR"
    val allAccounts by vm.accounts.collectAsState()
    val accounts = allAccounts.filterNot { it.isClosedAccount() }
    val borrowers by vm.borrowers.collectAsState()
    val debts by vm.debts.collectAsState()
    val investments by vm.investments.collectAsState()
    val transactions by vm.transactions.collectAsState()
    val payments by vm.payments.collectAsState()
    val debtPayments by vm.debtPayments.collectAsState()
    var step by remember(active?.id) { mutableStateOf("start") }
    var target by remember(step) { mutableStateOf("") }
    fun money(value: Double) = CurrencyFormatter.exact(value, code)
    val loan = borrowers.singleOrNull { it.id == target }
    val debt = debts.singleOrNull { it.id == target }
    val fund = investments.singleOrNull { it.id == target }
    when {
        step == "sentence" -> PlainEntry(vm, accounts, code, { step = "start" }, close)
        step == "transfer" -> AccountTransferDialog(null, accounts, code, close, vm::transferOnDate)
        step == "collect" && loan != null -> CollectPaymentDialog(loan, payments.filter { it.loanId == loan.id },
            accounts, close, vm::collectLoanPayment, code)
        step == "repay" && debt != null -> PayDebtDialog(debt, debtPayments.filter { it.debtId == debt.id },
            accounts, close, vm::payDebt, code)
        step == "withdraw" && fund != null -> ReturnDialog(vm, fund, accounts, transactions, code, close)
        step in setOf("cash", "support", "outside") -> OwnershipForm(vm, step, ledger, accounts, borrowers, close, action)
        else -> FormDialog(if (step == "start") "Add" else "Choose the record", close, "Active ledger · $ledger") {
            if (step == "start") {
                val groups = listOf(
                    "Quick entry" to listOf(Triple("sentence", "Type an entry · తెలుగు / English", Icons.Outlined.Edit)),
                    "Money" to listOf(Triple("income", "I earned", Icons.Outlined.ArrowDownward),
                        Triple("expense", "I spent", Icons.Outlined.ArrowUpward),
                        Triple("transfer", "I moved my money", Icons.Outlined.SwapHoriz),
                        Triple("cash", "I already owned this cash", Icons.Outlined.AccountBalanceWallet)),
                    "Loans" to listOf(Triple("lending", "I lent", Icons.Outlined.PersonAdd),
                        Triple("collect", "Someone paid me back", Icons.Outlined.CallReceived),
                        Triple("debt", "I borrowed", Icons.Outlined.AccountBalance),
                        Triple("repay", "I repaid", Icons.Outlined.CallMade)),
                    "Invest and manage" to listOf(Triple("invest", "I invested", Icons.Outlined.TrendingUp),
                        Triple("withdraw", "I withdrew an investment", Icons.Outlined.Payments),
                        Triple("owner", "Family money and ownership", Icons.Outlined.Group),
                        Triple("wizard", "Smart Flow Wizard", Icons.Outlined.AutoAwesome))
                )
                groups.forEach { (section, choices) ->
                    if (section != "Quick entry") Text(section, Modifier.padding(top = 16.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleMedium)
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.background) {
                        Column {
                            choices.forEachIndexed { index, (key, label, icon) ->
                                if (index > 0) HorizontalDivider(Modifier.padding(start = 52.dp), thickness = .5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                                Surface(onClick = {
                                    if (key in setOf("income", "expense", "lending", "debt", "invest", "wizard")) action(key)
                                    else step = key
                                }, color = MaterialTheme.colorScheme.background) {
                                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                when (step) {
                    "collect" -> Pick("Loan", borrowers.filter { it.status != "WrittenOff" }, loan,
                        { "${it.name} · ${it.date} · ${money(it.amount)} · ${it.sourceAccount} #${it.id.takeLast(6)}" }) { target = it.id }
                    "repay" -> {
                        Text("For a payment outside Fynlo, open the debt statement and choose External payment or waiver.")
                        Pick("Debt", debts, debt, { "${it.name} · ${it.date} · ${money(it.amount)} #${it.id.takeLast(6)}" }) { target = it.id }
                    }
                    "withdraw" -> Pick("Holding", investments.filter { it.currentVal > 0 && !it.archived }, fund,
                        { "${it.name} · ${it.date} · ${money(it.currentVal)} #${it.id.takeLast(6)}" }) { target = it.id }
                    "owner" -> {
                        Text("Who owns the money?")
                        TextButton({ step = "held" }) { Text("Still mine") }
                        TextButton({ step = "support" }) { Text("Given away") }
                        TextButton({ step = "outside" }) { Text("Tracking for someone else") }
                    }
                    "held" -> {
                        Text("Keep it in this ledger. Add an account for the person holding your money with zero opening balance, then transfer from your account. Net worth stays the same.")
                        TextButton({ step = "transfer" }) { Text("Transfer between my accounts") }
                    }
                }
                TextButton({ step = "start" }) { Text("Back to actions") }
            }
        }
    }
}

@Composable
private fun OwnershipForm(vm: FinanceViewModel, mode: String, ledger: String, accounts: List<Account>,
    loans: List<Borrower>, close: () -> Unit, action: (String) -> Unit) {
    val projects by vm.projects.collectAsState()
    val current by vm.currentProjectId.collectAsState()
    val others = projects.filter { it.id != current.ifBlank { "personal" } }
    val support = mode == "support"
    val outside = mode == "outside"
    var opening by remember { mutableStateOf<Boolean?>(null) }
    var amount by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(todayText()) }
    var name by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf("") }
    var ownerId by remember { mutableStateOf("") }
    var loanId by remember(accountId) { mutableStateOf("") }
    var included by remember(accountId) { mutableStateOf<Boolean?>(null) }
    val account = accounts.singleOrNull { it.id == accountId }
    val owner = others.singleOrNull { it.id == ownerId }
    val loan = loans.singleOrNull { it.id == loanId && included == true }
    val total = amount.toDoubleOrNull() ?: 0.0
    val day = iso(date)
    val ready = day.isNotEmpty() && name.isNotBlank() && total.isFinite() && total > 0 && when {
        outside -> owner != null && rate.toDoubleOrNull()?.let { it.isFinite() && it >= 0 } == true
        support -> account != null && (included == false || (loan != null && owner != null && total >= loan.amount))
        else -> opening == false && account != null
    }
    FormDialog(when { outside -> "Track a family loan"; support -> "Money given away"; else -> "Previously owned cash" },
        close, "Active ledger · $ledger") {
        if (!support && !outside) {
            Text("Is this cash already in your opening balance or any current account?")
            Row {
                FilterChip(opening == true, { opening = true }, { Text("Yes") })
                Spacer(Modifier.width(12.dp))
                FilterChip(opening == false, { opening = false }, { Text("No") })
            }
            if (opening == true) Text("Already counted. Use a transfer if you moved it.")
            if (opening != false) return@FormDialog
            Text("This increases cash and net worth as a balance correction. Earnings stay unchanged.")
        }
        if (!outside) Pick("Account", accounts, account, { it.pickerName(accounts) }) { accountId = it.id }
        if (outside || included == true) {
            Pick("Owner ledger", others, owner, { "${it.name} · ${it.currency}" }) { ownerId = it.id }
            TextButton({ action("projects") }) { Text("Manage ledgers") }
        }
        if (outside) Text("Only for a loan the other person funded outside the app. The selected ledger gains a receivable. No account is debited. For tracked cash, switch ledgers and choose I lent.")
        OutlinedTextField(name, { name = it }, label = { Text(when { outside -> "Borrower"; support -> "Recipient"; else -> "Where the cash came from" }) })
        if (support) Text("Enter the full support amount, including any part already lent.")
        AmountInput(amount) { amount = it }
        if (outside) OutlinedTextField(rate, { rate = it }, label = { Text("Annual simple interest % (0 if none)") })
        DatePickerField(date, { date = it }, if (support) "Date of remaining handover" else "Date")
        if (support) {
            Text("Does this include a loan already debited here that belongs to the recipient?")
            Row {
                FilterChip(included == true, { included = true }, { Text("Yes") })
                Spacer(Modifier.width(12.dp))
                FilterChip(included == false, { included = false }, { Text("No") })
            }
            if (included == true) {
                Pick("Original loan", loans.filter { it.sourceAccount == account?.name && it.status == "Active" }, loan,
                    { "${it.name} · ${it.date} · ${it.amount} #${it.id.takeLast(6)}" }) { loanId = it.id }
                if (loan != null) Text("Move this loan to the recipient’s ledger. Convert the old debit to support. Additional debit · ${CurrencyFormatter.exact((total - loan.amount).coerceAtLeast(0.0), owner?.currency ?: "INR")}")
            }
        }
        Button(onClick = {
            vm.bookRepairDelegate.preview(if (outside) "Track loan in ${owner?.name}" else "Review ${name.trim()} · $ledger") {
                if (outside) previewOutsideLoan(requireNotNull(owner), Borrower(Ids.newId(), name.trim(), amount = total, rate = rate.toDouble(), date = day))
                else previewHandover(requireNotNull(account), day, total, name.trim(), mode == "cash", loan, owner)
            }
            close()
        }, enabled = ready) { Text("Preview impact") }
    }
}

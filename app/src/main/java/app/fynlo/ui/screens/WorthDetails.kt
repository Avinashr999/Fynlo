package app.fynlo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.logic.*
import app.fynlo.ui.components.FormDialog

private data class WorthRecord(val label: String, val amount: Double, val route: String)

@Composable
internal fun WorthDetails(vm: FinanceViewModel, navigate: (String) -> Unit, close: () -> Unit, showHistory: Boolean = true) {
    val project by vm.currentProject.collectAsState()
    val projectId by vm.currentProjectId.collectAsState()
    val history by remember(projectId) { vm.getNetWorthSnapshots() }.collectAsState(initial = emptyList())
    val today by vm.financialAnalyticsDelegate.ledgerDay.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val holdings by vm.investments.collectAsState()
    val loans by vm.borrowers.collectAsState()
    val receipts by vm.payments.collectAsState()
    val debts by vm.debts.collectAsState()
    val payments by vm.debtPayments.collectAsState()
    val rows by vm.transactions.collectAsState()
    val current = remember(accounts, holdings, loans, debts, receipts, payments, today) {
        NetWorthTotals.calculate(accounts, holdings, loans, debts, receipts, payments, today.toString())
    }
    val assets = remember(loans, receipts, today) {
        loans.filter { it.status != "WrittenOff" }.map { it to InterestPolicy.borrowerSnapshot(it, receipts, today.toString()) }
    }
    val owed = remember(debts, payments, today) {
        debts.map { it to InterestPolicy.debtSnapshot(it, payments, today.toString()) }
    }
    val previous = history.filter { it.projectId == projectId.ifBlank { "personal" } && it.date < today.toString() }.maxByOrNull { it.date }
    var expanded by remember(projectId) { mutableStateOf("") }
    fun money(x: Double) = CurrencyFormatter.exact(x, project?.currency ?: "INR")
    fun open(route: String) { close(); navigate(route) }

    @Composable fun section(label: String, list: List<WorthRecord>, total: Double = list.sumOf { it.amount }) {
        TextButton({ expanded = if (expanded == label) "" else label }, Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f))
            Text(money(total))
        }
        if (expanded == label) {
            if (list.isEmpty()) Text("No records")
            list.forEach { item ->
                TextButton({ open(item.route) }, Modifier.fillMaxWidth()) {
                    Text(item.label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                    Text(money(item.amount))
                }
            }
        }
    }
    FormDialog("Net worth explained", close, "${project?.name ?: "Personal"} · $today") {
        DetailAmount(money(current.netWorth))
        AmountPair("Assets", money(current.totalAssets), "Liabilities", money(current.totalDebtPrincipal + current.totalDebtInterest))
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        Text("Tap a total for the records behind it. Only account balances are cash.")
        section("Account balances", accounts.map { WorthRecord(it.name, it.balance, "statement/${android.net.Uri.encode(it.name)}") })
        section("Investments", holdings.filter { it.currentVal != 0.0 }.map {
            WorthRecord("${it.name} · ${it.date} · Cost ${money(it.invested)} · Lifetime gain/loss ${money(it.totalGain)}", it.currentVal, "invest")
        })
        Text("Unrealized gains are included in investment value. Lifetime gain also includes past withdrawals. Accrued loan interest is still to collect.", style = MaterialTheme.typography.bodySmall)
        section("Principal due back", assets.filter { it.second.principalOutstanding > 0 }.map { (b, s) ->
            WorthRecord("${b.name} · ${b.date}", s.principalOutstanding, "customer/${b.id}") })
        section("Accrued interest due back", assets.filter { it.first.rate > 0 && it.second.interestDue > 0 }.map { (b, s) ->
            WorthRecord("${b.name} · ${b.date}", s.interestDue, "customer/${b.id}") })
        section("Principal owed", owed.filter { it.second.principalOutstanding > 0 }.map { (d, s) ->
            WorthRecord("${d.name} · ${d.date}", s.principalOutstanding, "debt/${d.id}") })
        section("Interest owed", owed.filter { it.second.interestDue > 0 }.map { (d, s) ->
            WorthRecord("${d.name} · ${d.date}", s.interestDue, "debt/${d.id}") })
        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        if (previous == null) Text("No earlier verified snapshot for this ledger.") else {
            val change = changeSince(previous, current, rows)
            Text("Since ${previous.date} · ${money(change.net)}", style = MaterialTheme.typography.titleMedium)
            Text("Assets changed by ${money(change.assetChange)}. Liabilities changed by ${money(change.liabilityChange)}.")
            Text("Cash activity dated after that day is shown separately. Transfers move cash. Corrections can change net worth without being earnings or spending. Valuations and interest can change it without moving cash.")
            fun activity(entries: List<app.fynlo.data.model.Transaction>) = entries.map { t ->
                    WorthRecord("${t.date} · ${t.desc.ifBlank { t.category }}", if (t.type.equals("Expense", true)) -t.amount else t.amount, "history")
                }
            val cash = change.movements
            section("Earnings", activity(cash.filter { it.isOperatingCashEntry() && it.type.equals("Income", true) }), change.earned)
            section("Spending", activity(cash.filter { it.isSpendingExpense() }), -change.spent)
            section("Balance corrections", activity(cash.filter { it.category.equals("Balance Correction", true) }), change.corrections)
            val other = cash.filter { !it.isOperatingCashEntry() && !it.category.equals("Balance Correction", true) }
            TextButton({ expanded = if (expanded == "other") "" else "other" }) { Text("Transfers, loans and investments (${other.size})") }
            if (expanded == "other") other.forEach {
                TextButton({ open("history") }) { Text("${it.date} · ${it.category} · ${it.fromAcct} → ${it.toAcct} · ${money(it.amount)}") }
            }
        }
        if (showHistory) TextButton({ open("net_worth_hist") }) { Text("View net worth history") }
    }
}

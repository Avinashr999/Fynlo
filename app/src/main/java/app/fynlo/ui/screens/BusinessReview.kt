package app.fynlo.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.FinanceViewModel
import app.fynlo.data.*
import app.fynlo.data.model.*
import app.fynlo.logic.*
import java.time.LocalDate
import java.time.YearMonth

@Composable internal fun BusinessReview(
    vm: FinanceViewModel, project: String, accounts: List<Account>, lots: List<Investment>, debts: List<Debt>,
    paid: List<DebtPayment>, entries: List<Transaction>, day: LocalDate, currency: String, money: (Double) -> String,
) {
    var funding by remember { mutableStateOf(false) }
    if (funding) FundingDialog(vm, project, accounts, debts, lots, entries, currency) { funding = false }
    OutlinedButton({ funding = true }) { Text("New investment with multiple sources") }
    val today = day.toString()
    val groups = lots.filter { it.date <= today }.groupBy { it.name.trim().lowercase().ifBlank { it.id } }
    var choice by remember { mutableStateOf("") }
    val name = choice.takeIf { it in groups } ?: groups.keys.firstOrNull()
    Pick("Business", groups.keys.toList(), name, { groups.getValue(it).first().name }) { choice = it }
    val rows = groups[name] ?: return
    key(rows) {
        val result = businessTotals(rows, debts, paid, entries, today)
        Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
            ReviewTitle("Capital and returns")
            Figure("Original investment",money(result.invested))
            Figure("Cost recovered",money(result.recovered))
            Figure("Realized gain or loss",money(result.realized))
            Figure("Profit moved to accounts",money(result.moved))
            Figure("Current investment value",money(result.current))
            Figure("Lifetime gain including retained profit",money(result.gain))
        }
        Text("Same-name holdings are combined for this report only. Profit moved is historical and is already included in lifetime gain.",
            style = MaterialTheme.typography.bodySmall)
        val profitIds = rows.filter { it.profitMoved > 0 }.map {
            it.subtype.removePrefix(Investment.PROFIT_ARCHIVE).substringAfter(':').substringBefore(':')
        }.distinct()
        accounts.filter { it.id in profitIds }.forEach { Figure("Account today · " + it.name, money(it.balance)) }
        ReviewTitle("Funding history")
        for (lot in rows.sortedBy { it.date }) {
            val loan = debts.find { it.id == lot.linkedDebtId }
            val accountName = entries.firstOrNull { it.ref == lot.id && it.category.equals("Investment", true) }?.fromAcct.orEmpty()
            Figure(lot.date + " · " + (loan?.name ?: lot.fundingSource.ifBlank { accountName.ifBlank { "Source unconfirmed" } }), money(lot.invested))
        }
        val linked = debts.filter { loan -> rows.any { it.linkedDebtId == loan.id } }
        var owed = 0.0
        linked.forEach { loan ->
            val balance = InterestPolicy.debtSnapshot(loan, paid.filter { it.debtId == loan.id && it.date <= today }, today)
            owed += balance.totalPayable
            Figure(loan.name + " · full debt outstanding", if (balance.totalPayable < .005) "Cleared" else money(balance.totalPayable))
        }
        Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
            ReviewTitle("Return after recorded costs")
            Figure("Allocated paid interest",money(result.paidInterest))
            Figure("Linked expenses",money(result.expenses))
        }
        if (result.sharedFunding) Text("Shared interest is estimated in proportion to original principal funded.")
        if (result.missingFunding) Text("Check the debt links. Unverified costs are excluded.", color = MaterialTheme.colorScheme.error)
        var other by remember { mutableStateOf("") }
        OutlinedTextField(other, { other = it }, label = { Text("Other costs to simulate") }, singleLine = true)
        val amount = other.ifBlank { "0" }.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it.toBigDecimal().stripTrailingZeros().scale() <= 2 }
        if (amount != null) Figure("Estimated net gain", money(result.net - amount)) else Text("Enter a nonnegative amount with at most two decimals.")
        Text("Include only costs not already deducted from valuations or listed above. Estimates do not change your ledger.",style=MaterialTheme.typography.bodySmall)
        ReviewTitle("Exit simulation")
        Text("Assumes full payoff of each linked debt, even if shared. Profit accounts stay separate.")
        var proceeds by remember { mutableStateOf(result.current.toBigDecimal().stripTrailingZeros().toPlainString()) }
        OutlinedTextField(proceeds, { proceeds = it }, label = { Text("Expected proceeds after fees and tax") }, singleLine = true)
        val sale = proceeds.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it.toBigDecimal().stripTrailingZeros().scale() <= 2 }
        if (sale != null && !result.missingFunding) {
            val cash = historyDifference(sale,owed)
            Figure("Debt payoff", money(owed))
            Figure(if (cash < 0) "Additional cash needed" else "Cash left from sale",money(kotlin.math.abs(cash)))
            Figure("Net worth change",money(historyDifference(sale,result.current)))
            Text("Principal repayment reduces cash and liabilities equally. Only the difference from the recorded asset value changes net worth.",style = MaterialTheme.typography.bodySmall)
        } else Text("Check the sale amount and borrowing links.")
        val related = entries.filter { t -> rows.any { it.id == t.ref } || linked.any { it.id == t.ref } }
        if (related.isNotEmpty()) {
            ReviewTitle("Linked entries")
            related.sortedByDescending { it.date }.forEach { Figure(it.date + " · " + it.category, money(it.amount)) }
        }
    }
}

@Composable internal fun MonthReview(vm: FinanceViewModel, entries: List<Transaction>, accounts: List<Account>,
    day: LocalDate, currency: String, close: () -> Unit) {
    val closes by vm.monthlyCloses.collectAsState()
    val report by vm.ledgerAccountabilityReport.collectAsState()
    val months = (listOf(YearMonth.from(day).minusMonths(1).toString()) + entries.map { it.date.take(7) })
        .filter { it < day.toString().take(7) && runCatching { YearMonth.parse(it) }.isSuccess }.distinct().sortedDescending()
    var month by remember { mutableStateOf(months.first()) }
    Pick("Completed month", months, month, { it }) { month = it }
    val rows = entries.filter { it.date.startsWith(month) }
    Text(rows.periodSummary())
    if (closes.any { it.month == month && it.status == "Closed" }) {
        Text("Closed. Reopen in Settings before making changes.")
        return
    }
    ReviewTitle("Check account statements")
    val closingDate = YearMonth.parse(month).atEndOfMonth().toString()
    accounts.forEach { a ->
        key(a.id, month) {
            Text(a.name)
            ReconcilePanel(vm, a, entries.filter { it.isCashMovementFor(a) },currency, closingDate)
        }
    }
    Figure("Receipts to examine this month",rows.count { it.unidentified() }.toString())
    Figure("Critical book issues across all dates",report.criticalCount.toString())
    val checks = listOf("I compared month-end balances", "I reviewed receipts and duplicate warnings",
        "I checked repayments, interest and investment funding")
    var done by remember(month, entries, accounts, report.criticalCount) { mutableStateOf(emptySet<Int>()) }
    checks.forEachIndexed { i, label ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(i in done, { done = if (it) done + i else done - i })
            Text(label)
        }
    }
    var confirm by remember(month, done) { mutableStateOf(false) }
    Button({ confirm = true },enabled = done.size == checks.size && report.criticalCount == 0) { Text("Review month close") }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Close $month?") },
        text = { Text("This locks entries in the month. Reopen it before editing them.") },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ vm.closeMonth(month, checks.joinToString(". ")); close() }) { Text("Close month") } })
}

@Composable internal fun RecoveryReview(vm: FinanceViewModel, project: String, events: List<AuditEvent>,
    money: (Double) -> String, close: () -> Unit) {
    ReviewTitle("Restore one entry")
    Text("New correction previews save an encrypted recovery point on this device when approved. Earlier files keep their original format.")
    Text("Only missing standalone entries are eligible. Restoration reapplies the original account movement. Check the preview before approving.")
    val points = events.filter { it.entityType == "correction" && it.projectId == project }.sortedByDescending { it.timestamp }
    var choice by remember { mutableStateOf("") }
    val point = points.find { it.id == choice }
    Pick("Before correction",points,point,{ java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it.timestamp)) + " · " + it.title }) { choice = it.id }
    if (point == null) return
    key(point.id) {
        var candidates by remember { mutableStateOf<List<Transaction>?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(point.id) {
            try { candidates = vm.bookRepairDelegate.recoverable(point.entityId, project) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
        if (failed) Text("This recovery point is unavailable or could not be verified on this device.")
        else if (candidates == null) LinearProgressIndicator()
        else {
            var selected by remember { mutableStateOf<Transaction?>(null) }
            Pick("Missing entry", candidates.orEmpty(), selected, { it.date + " · " + it.category + " · " + money(it.amount) }) { selected = it }
            selected?.let { row ->
                Text(row.desc + " · " + row.fromAcct + " → " + row.toAcct)
                Button({
                    close()
                    vm.bookRepairDelegate.preview("Restore one " + row.category + " entry") { previewSingleRestore(row) }
                }) { Text("Preview recovery") }
            }
        }
    }
}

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

@Composable internal fun ReviewTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable internal fun Figure(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.labelLarge)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FinancialReview(vm: FinanceViewModel, currency: String) {
    val hidden by vm.isPrivacyMode.collectAsState()
    val projectId by vm.currentProjectId.collectAsState()
    val project = projectId.ifBlank { "personal" }
    if (hidden) return
    var open by remember(project) { mutableStateOf(false) }
    FilledTonalButton({ open = true }, Modifier.fillMaxWidth()) { Text("Financial review") }
    if (open) key(project) {
        val correction by vm.bookRepairDelegate.correction.collectAsState()
        if (correction !is app.fynlo.delegate.CorrectionState.Idle) {
            LaunchedEffect(Unit) { open = false }
            return
        }
        val sectionNames = listOf("Overview", "Trace money", "Loans", "Businesses", "Month close", "Recovery")
        var page by remember { mutableIntStateOf(0) }
        val accounts by vm.accounts.collectAsState()
        val entries by vm.transactions.collectAsState()
        val holdings by vm.investments.collectAsState()
        val debts by vm.debts.collectAsState()
        val paid by vm.debtPayments.collectAsState()
        val events by vm.auditEvents.collectAsState()
        val ledger by vm.currentProject.collectAsState()
        val day by vm.financialAnalyticsDelegate.ledgerDay.collectAsState()
        val money: (Double) -> String = { CurrencyFormatter.exact(it, currency) }
        val close = { open = false }
        Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ledger?.name ?: "Financial review", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(close) { Text("Done") }
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 3) {
                        sectionNames.forEachIndexed { i, name -> FilterChip(page == i, { page = i }, { Text(name) }) }
                    }
                    HorizontalDivider()
                    key(page) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (page) {
                                0 -> OverviewReview(vm, day, money)
                                1 -> TraceReview(vm, entries, accounts, holdings, debts, currency, money)
                                2 -> LoanReview(vm, day, events, currency, money, close)
                                3 -> BusinessReview(vm, project, accounts, holdings, debts, paid, entries, day, currency, money)
                                4 -> MonthReview(vm, entries, accounts, day, currency, close)
                                5 -> RecoveryReview(vm, project, events, money, close)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun OverviewReview(vm: FinanceViewModel, day: LocalDate, money: (Double) -> String) {
    val summary by vm.financialSummary.collectAsState()
    val report by vm.ledgerAccountabilityReport.collectAsState()
    val borrowers by vm.borrowers.collectAsState()
    val payments by vm.payments.collectAsState()
    val tx by vm.transactions.collectAsState()
    val history by remember(vm) { vm.getNetWorthSnapshots() }.collectAsState(initial = emptyList())
    val parts = remember(borrowers, payments, day) {
        val groups = payments.groupBy { it.loanId }
        borrowers.filter { it.status != "WrittenOff" }.map {
            val snapshot = InterestPolicy.borrowerSnapshot(it, groups[it.id].orEmpty(), day.toString())
            if (it.rate <= 0.0) snapshot.copy(interestDue = 0.0) else snapshot
        }
    }
    ReviewTitle("What makes up net worth")
    Figure("Accounts", money(summary.totalCash))
    Figure("Investments at current value", money(summary.totalInvestments))
    Figure("Loans receivable", money(summary.totalInterestLoans + summary.totalHandLoans))
    Figure("    Principal outstanding", money(parts.map { it.principalOutstanding }.moneySum()))
    Figure("    Interest due", money(parts.map { it.interestDue }.moneySum()))
    Figure("Less borrowed principal", money(summary.totalDebtPrincipal))
    Figure("Less interest payable", money(summary.totalDebtInterest))
    HorizontalDivider()
    Figure("Net worth", money(summary.netWorth))
    val month = tx.filter { it.date.startsWith(day.toString().take(7)) && it.date <= day.toString() && it.isOperatingCashEntry() }
    Figure("Operating surplus this month", money(month.map { if (it.isSpendingExpense()) -it.amount else it.amount }.moneySum()))
    ReviewTitle("Financial health")
    val accounts by vm.accounts.collectAsState()
    val debtTotal = summary.totalDebtPrincipal + summary.totalDebtInterest
    val cash = accounts.filter { it.type.equals("Cash", true) || it.type.equals("Bank", true) }.map { it.balance }.moneySum()
    Figure("Debts as a share of assets", shareLabel(debtTotal,summary.totalAssets))
    Figure("Cash and bank balances", money(cash))
    Figure("Share of debts covered", shareLabel(cash,debtTotal))
    Text("Cash may include money held by others. Business profit is already in Accounts and is excluded from this coverage calculation.",style = MaterialTheme.typography.bodySmall)
    val largest = parts.maxOfOrNull { it.principalOutstanding + it.interestDue } ?: 0.0
    if (largest > 0) {
        Figure("Largest single loan",money(largest))
        Figure("Share of all receivables",shareLabel(largest,summary.totalReceivables))
        Text("This share depends on one loan being collected. Net worth includes amounts still owed to you.",style = MaterialTheme.typography.bodySmall)
    }
    LiquidityReview(vm, money)
    ReviewTitle("Why net worth changed")
    val dates = history.filter { it.date <= day.toString() }.sortedBy { it.date }
    if (dates.size >= 2) {
        var a by remember(dates) { mutableStateOf(dates[dates.lastIndex - 1]) }
        var b by remember(dates) { mutableStateOf(dates.last()) }
        Pick("From", dates.dropLast(1), a, { it.date }) { a = it; if (b.date <= a.date) b = dates.last() }
        Pick("To", dates.filter { it.date > a.date }, b, { it.date }) { b = it }
        val assets = historyDifference(b.totalAssets, a.totalAssets)
        val debt = historyDifference(a.totalLiabilities, b.totalLiabilities)
        val delta = historyDifference(b.netWorth, a.netWorth)
        Figure("Change in assets", money(assets))
        Figure("Effect of change in liabilities", money(debt))
        Figure("Net change", money(delta))
        if (kotlin.math.abs(delta - assets - debt) > .01) Text("Snapshot totals need review.")
        val changes = tx.filter { it.date > a.date && it.date <= b.date }
        Text(changes.periodSummary())
        val surplus = changes.filter { it.isOperatingCashEntry() }.map { if (it.isSpendingExpense()) -it.amount else it.amount }.moneySum()
        Figure("Operating surplus",money(surplus))
        Figure("Other changes to reconcile",money(delta - surplus))
        Text("Entries after the starting day are shown for context. Snapshots also include valuation and interest changes.", style = MaterialTheme.typography.bodySmall)
        changes.sortedByDescending { it.amount }.take(5).forEach { Figure(it.date + " · " + it.category, money(it.amount)) }
    } else Text("Two verified daily snapshots are needed.")
    ReviewTitle("Book checks · " + report.issueCount)
    var pending by remember { mutableStateOf<WaiverReview?>(null) }
    report.issues.forEach {
        Text((if (it.severity == LedgerIssueSeverity.INFO) "Reminder" else "Review") + " · " + it.title,
            style = MaterialTheme.typography.titleSmall)
        Text(it.detail)
        it.waiver?.let { waiver ->
            Figure(waiver.kind.replaceFirstChar { c -> c.uppercase() } + " · " + waiver.date, money(waiver.amount))
            OutlinedButton({ pending = waiver }) { Text("Verified — Intentional waiver") }
        }
    }
    pending?.let { waiver ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Confirm intentional waiver") },
            text = { Text(waiver.name + " · " + waiver.kind + " · " + waiver.date + "\n" +
                money(waiver.amount) + " waived interest\n\nThis saves a verification in your synced audit history. Interest and balances stay unchanged.") },
            confirmButton = { TextButton({
                pending = null
                vm.verifyWaiver(waiver)
            }) { Text("Verify waiver") } },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } },
        )
    }
    if (report.verifiedWaivers.isNotEmpty()) {
        ReviewTitle("Verified — Intentional waiver")
        report.verifiedWaivers.forEach { Figure(it.name + " · " + it.kind + " · " + it.date, money(it.amount)) }
    }
    if (report.issueCount == 0) Text("No issues flagged by the current checks.")
}

@Composable private fun TraceReview(vm: FinanceViewModel, entries: List<Transaction>, accounts: List<Account>,
    lots: List<Investment>, debts: List<Debt>, currency: String, money: (Double) -> String) {
    val borrowers by vm.borrowers.collectAsState()
    var filter by remember { mutableStateOf("") }
    var reviewOnly by remember { mutableStateOf(false) }
    val prefs = LocalContext.current.getSharedPreferences("receipt_review", 0)
    fun keyFor(t: Transaction) = app.fynlo.data.remote.digest(listOf(t.projectId,t.id,t.updatedAt,t.amount).joinToString("|"))
    var handled by remember { mutableStateOf(prefs.all.keys.toSet()) }
    val unclear = entries.filter { it.unidentified() && keyFor(it) !in handled }
    ReviewTitle("Source and use")
    FilterChip(reviewOnly, { reviewOnly = !reviewOnly }, { Text("Receipts to check · " + unclear.size) })
    OutlinedTextField(filter, { filter = it }, label = { Text("Amount, name, date or account") }, singleLine = true)
    val query = remember(filter) { PlainMoney.query(filter) }
    Text("Try “Where did my ₹5 lakh go?” or an amount and an account.",style = MaterialTheme.typography.bodySmall)
    val found = (if (reviewOnly) unclear else entries).filter {
        if (query != null) return@filter query.matches(it)
        listOf(it.amount.toString(),it.person,it.desc,it.category,it.fromAcct,it.toAcct,it.date,it.notes).any { v ->
            v.contains(filter.trim().replace(",",""),true)
        }
    }.sortedByDescending { it.date }
    var selected by remember { mutableStateOf("") }
    val row = found.find { it.id == selected } ?: found.firstOrNull()
    fun label(t: Transaction) = t.date + " · " + t.desc.ifBlank { t.category } + " · " + money(t.amount)
    Text("Matching entries · " + found.size)
    Pick("Entry", found, row, ::label) { selected = it.id }
    if (row == null) return
    val source = lots.find { it.id == row.ref }?.name ?: debts.find { it.id == row.ref }?.name ?:
        borrowers.find { it.id == row.ref }?.name ?: row.person
    Text(row.type + " · " + row.category)
    Figure("From", row.fromAcct.ifBlank { source.ifBlank { "Unidentified" } })
    Figure("To", row.toAcct.ifBlank { source.ifBlank { "Unidentified" } })
    if (source.isNotBlank()) Text("Related to " + source)
    Text(row.plainExplanation(), style = MaterialTheme.typography.bodySmall)
    val proofs by vm.proofAttachments.collectAsState()
    key(row.projectId,row.id) {
        app.fynlo.ui.components.ProofAttachmentSection(
            title = "Receipt or payment proof",
            attachments = proofs.filter { it.ownerType == "transaction" && it.ownerId == row.id && it.projectId == row.projectId },
            onAddProof = { name, type, uri -> vm.addProofAttachment("transaction",row.id,name,type,uri) },
            onDeleteProof = vm::deleteProofAttachment
        )
    }
    val links = row.connections(entries)
    if (links.isEmpty()) Text("No explicit link to another entry. Equal amounts alone cannot establish a funding source.")
    links.forEach { (why, other) ->
        OutlinedCard({ filter = ""; reviewOnly = false; selected = other.id }, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(why, style = MaterialTheme.typography.labelMedium)
                Text(label(other))
                Text(other.fromAcct + " → " + other.toAcct)
            }
        }
    }
    if (row.unidentified()) {
        val key = keyFor(row)
        Text("Review status is saved only on this device. Income and balances stay unchanged.")
        TextButton({
            if (key in handled) prefs.edit().remove(key).apply() else prefs.edit().putBoolean(key,true).apply()
            handled = prefs.all.keys.toSet()
        }) { Text(if (key in handled) "Return to review" else "Mark source checked") }
    }
    accounts.filter { row.touches(it) }.forEach { account ->
        key(account.id) {
            Figure(account.name, money(account.balance))
            ReconcilePanel(account, entries.filter { it.isCashMovementFor(account) }, currency)
        }
    }
}

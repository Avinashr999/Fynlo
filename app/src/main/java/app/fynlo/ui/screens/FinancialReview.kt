package app.fynlo.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
    DetailHeading(text, Modifier.padding(top = 4.dp))
}

@Composable internal fun Figure(label: String, value: String) {
    app.fynlo.ui.theme.StatementLine(label, value)
}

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
        var page by remember { mutableStateOf(ReviewPage.Home) }
        val overviewScroll = rememberScrollState()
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
        val back: () -> Unit = { if (page == ReviewPage.Home) close() else page = ReviewPage.Home }
        Dialog(back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),verticalAlignment = Alignment.CenterVertically) {
                        IconButton(back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back to financial review")
                        }
                        Column(Modifier.weight(1f)) {
                            Text(page.title,style = MaterialTheme.typography.titleLarge)
                            Text(ledger?.name ?: "Personal",style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (page == ReviewPage.Home) IconButton({ page = ReviewPage.Trace }) {
                            Icon(Icons.Default.Search, "Find payment")
                        } else TextButton(close) { Text("Done") }
                    }
                    HorizontalDivider()
                    app.fynlo.ui.SheetReceipt()
                    key(page) {
                        val scroll = if (page == ReviewPage.Home) overviewScroll else rememberScrollState()
                        Column(Modifier.weight(1f).verticalScroll(scroll).padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (page) {
                                ReviewPage.Home -> {
                                    val summary by vm.financialSummary.collectAsState()
                                    val report by vm.ledgerAccountabilityReport.collectAsState()
                                    ReviewHome(summary, report, money) { page = it }
                                }
                                ReviewPage.Worth, ReviewPage.Health -> BalanceReview(vm, day, money, page)
                                ReviewPage.Changes -> ChangesReview(vm, day, money)
                                ReviewPage.Checks -> BookChecks(vm, money)
                                ReviewPage.Trace -> TraceReview(vm, entries, accounts, holdings, debts, currency, money)
                                ReviewPage.Loans -> LoanReview(vm, day, events, currency, money, close)
                                ReviewPage.Business -> BusinessReview(vm, project, accounts, holdings, debts, paid, entries, day, currency, money)
                                ReviewPage.Month -> MonthReview(vm, entries, accounts, day, currency, close)
                                ReviewPage.Recovery -> RecoveryReview(vm, project, events, money, close)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun BalanceReview(vm: FinanceViewModel, day: LocalDate, money: (Double) -> String, page: ReviewPage) {
    val summary by vm.financialSummary.collectAsState()
    val borrowers by vm.borrowers.collectAsState()
    val payments by vm.payments.collectAsState()
    val parts = remember(borrowers, payments, day) {
        val groups = payments.groupBy { it.loanId }
        borrowers.filter { it.status != "WrittenOff" }.map {
            val snapshot = InterestPolicy.borrowerSnapshot(it, groups[it.id].orEmpty(), day.toString())
            if (it.rate <= 0.0) snapshot.copy(interestDue = 0.0) else snapshot
        }
    }
    val debtTotal = summary.totalDebtPrincipal + summary.totalDebtInterest
    if (page == ReviewPage.Worth) {
        Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
            ReviewTitle("Assets")
            Figure("Accounts", money(summary.totalCash))
            Figure("Investments at current value", money(summary.totalInvestments))
            Figure("Loans receivable", money(summary.totalInterestLoans + summary.totalHandLoans))
            Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Included in loans receivable",style = MaterialTheme.typography.labelMedium)
                    Figure("Principal", money(parts.map { it.principalOutstanding }.moneySum()))
                    Figure("Interest", money(parts.map { it.interestDue }.moneySum()))
                }
            }
            Figure("Total assets",money(summary.totalAssets))
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
            ReviewTitle("Debts")
            Figure("Borrowed principal", money(summary.totalDebtPrincipal))
            Figure("Interest payable", money(summary.totalDebtInterest))
            Figure("Total debts",money(debtTotal))
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
            ReviewTitle("Net worth")
            DetailAmount(money(summary.netWorth))
            Text("Total assets minus total debts",style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    ReviewTitle("Debt coverage")
    val accounts by vm.accounts.collectAsState()
    val cash = accounts.filter { it.type.equals("Cash", true) || it.type.equals("Bank", true) }.map { it.balance }.moneySum()
    Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
        Figure("Debts as a share of assets", shareLabel(debtTotal,summary.totalAssets))
        Figure("Cash and bank balances", money(cash))
        Figure("Share of debts covered", shareLabel(cash,debtTotal))
    }
    Text("Cash may include money held by others. Business profit is already in Accounts and is excluded from this coverage calculation.",style = MaterialTheme.typography.bodySmall)
    val largest = parts.maxOfOrNull { it.principalOutstanding + it.interestDue } ?: 0.0
    if (largest > 0) {
        HorizontalDivider()
        ReviewTitle("Lending concentration")
        Figure("Largest single loan",money(largest))
        Figure("Share of all receivables",shareLabel(largest,summary.totalReceivables))
        Text("This share depends on one loan being collected. Net worth includes amounts still owed to you.",style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
    LiquidityReview(vm, money)
}

@Composable private fun ChangesReview(vm: FinanceViewModel, day: LocalDate, money: (Double) -> String) {
    val tx by vm.transactions.collectAsState()
    val history by remember(vm) { vm.getNetWorthSnapshots() }.collectAsState(initial = emptyList())
    val month = tx.filter { it.date.startsWith(day.toString().take(7)) && it.date <= day.toString() && it.isOperatingCashEntry() }
    Figure("Operating surplus this month", money(month.map { if (it.isSpendingExpense()) -it.amount else it.amount }.moneySum()))
    ReviewTitle("Compare dates")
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
}

@Composable private fun BookChecks(vm: FinanceViewModel, money: (Double) -> String) {
    val report by vm.ledgerAccountabilityReport.collectAsState()
    var pending by remember { mutableStateOf<WaiverReview?>(null) }
    report.issues.forEachIndexed { index, it ->
        if (index > 0) HorizontalDivider()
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
        HorizontalDivider()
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
            vm.checkSource(key, key !in handled) { error ->
                if (error == null) handled = prefs.all.keys.toSet() else vm.showFeedback(error)
            }
        }) { Text(if (key in handled) "Return to review" else "Mark source checked") }
    }
    accounts.filter { row.touches(it) }.forEach { account ->
        key(account.id) {
            Figure(account.name, money(account.balance))
            ReconcilePanel(vm, account, entries.filter { it.isCashMovementFor(account) }, currency)
        }
    }
}

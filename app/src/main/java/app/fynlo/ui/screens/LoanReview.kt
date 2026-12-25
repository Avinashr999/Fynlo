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

@Composable internal fun LoanReview(vm: FinanceViewModel, day: LocalDate, events: List<AuditEvent>,
    currency: String, money: (Double) -> String, close: () -> Unit) {
    val borrowers by vm.borrowers.collectAsState()
    val payments by vm.payments.collectAsState()
    ReminderPanel(vm, day, money)
    val starts by vm.collectionStarts.collectAsState()
    val today = day.toString()
    var selection by remember { mutableStateOf("") }
    var calendar by remember { mutableStateOf(false) }
    OutlinedButton({ calendar = !calendar }) {
        Text(if (calendar) "Hide monthly overview" else "Compare interest receipts by month")
    }
    if (calendar) {
        val periods = (0L..119L).map { YearMonth.from(day).minusMonths(it).toString() }
        var month by remember { mutableStateOf(periods.first()) }
        Pick("Month", periods, month, { it }) { month = it }
        val receipts = payments.filter { it.date.startsWith(month) && it.date <= today }.groupBy { it.loanId }
        val eligible = borrowers.filter { it.id in receipts || (it.rate > 0 && it.date.take(7) <= month && it.status == "Active") }
        val values = eligible.associateWith { receipts[it.id].orEmpty().map(InterestPolicy::paymentInterestAmount).moneySum() }
        Figure("Interest received", money(values.values.moneySum()))
        Text("Includes active interest loans and loans with receipts. Check agreements before treating a missing receipt as overdue.",
            style = MaterialTheme.typography.bodySmall)
        values.entries.sortedBy { it.value }.forEach { (person, amount) ->
            TextButton({
                selection = person.id
                calendar = false
            }, Modifier.fillMaxWidth()) {
                Figure(person.name + " · " + person.date, if (amount > 0) money(amount) else "No interest receipt")
            }
        }
    }
    val loan = borrowers.find { it.id == selection } ?: borrowers.firstOrNull()
    Pick("Loan", borrowers,loan, { it.name + " · " + it.date + " · " + money(it.amount) }) { selection = it.id }
    if (loan == null) return
    key(loan.id) {
        val rows = payments.filter { it.loanId == loan.id && it.date <= today }.sortedByDescending { it.date }
        val history = events.filter { it.entityId == loan.id && it.entityType in setOf("loan_review","loan","borrower") }
            .sortedByDescending { it.timestamp }
        val summary = StatementHistory(rows, starts = starts, today = day).totals(loan)
        val balance = InterestPolicy.borrowerSnapshot(loan, rows, today)
        val statement = buildList {
            add("Recorded start " + loan.date + "    Original amount " + money(loan.amount))
            add("Lifetime receipts " + money(summary.lifetime))
            add("Since " + summary.start + "    " + money(summary.period))
            add("Principal outstanding " + money(balance.principalOutstanding))
            add("Interest due " + money(balance.interestDue))
            add("Interest waived " + money(loan.interestWaived))
            add("Total to collect " + money(balance.totalReceivable))
            add("Payments by receipt date")
            rows.forEach { p ->
                add(p.date + "    " + money(p.amount) + "    " + p.type)
                add("Principal " + money(InterestPolicy.borrowerPrincipalAmount(p)) +
                    "    Interest " + money(InterestPolicy.paymentInterestAmount(p)))
                if (p.penaltyPaise != 0L || p.roundingPaise != 0L) add("Penalty " + money(p.penaltyPaise / 100.0) +
                    "    Rounding " + money(p.roundingPaise / 100.0))
                if (InterestPolicy.paymentInterestAmount(p) > 0) add(p.interestAllocationType.replace('_',' ') +
                    "    " + p.interestPeriodStartDate + " to " + p.interestPeriodEndDate.ifBlank { "unconfirmed" })
            }
        }
        statement.take(7).forEach { Text(it) }
        val context = LocalContext.current
        var pdfFailed by remember { mutableStateOf(false) }
        OutlinedButton({
            pdfFailed = runCatching { shareLoanStatement(context,loan.name,today,currency,statement) }.isFailure
        }) { Text("Share loan statement PDF") }
        if (pdfFailed) Text("Could not prepare the PDF. Check storage and sharing apps.")
        Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
            ReviewTitle("Monthly interest receipts")
            Text("A receipt date does not prove which month was settled. No receipt does not necessarily mean overdue.", style = MaterialTheme.typography.bodySmall)
            val months = interestMonths(minOf(loan.date,rows.lastOrNull()?.date ?: loan.date),today)
            var showAll by remember { mutableStateOf(false) }
            months.take(if (showAll) months.size else 6).forEach { month ->
                val received = rows.filter { it.date.startsWith(month) }.map(InterestPolicy::paymentInterestAmount).moneySum()
                Figure(month, if (received > 0) money(received) else "No interest received")
            }
            if (months.size > 6) TextButton({ showAll = !showAll }) { Text(if (showAll) "Show recent months" else "Show up to ten years") }
        }
        ReviewTitle("Settlement and renewal history")
        history.forEach {
            Text(java.time.Instant.ofEpochMilli(it.timestamp).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() +
                " · " + it.title + if (it.entityType == "loan_review") " · " + it.reason else "")
        }
        Text("Record an agreed date against an existing receipt, or document a renewal. This adds a history note only. It does not reset interest, change the loan date or post money.")
        var renewal by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!renewal, { renewal = false }, { Text("Settled through") })
            FilterChip(renewal, { renewal = true }, { Text("Renewal") })
        }
        val receipts = rows.filter { InterestPolicy.paymentInterestAmount(it) > 0 }
        var id by remember { mutableStateOf("") }
        val selected = receipts.find { it.id == id }
        if (!renewal) Pick("Interest receipt",receipts,selected,
            { it.date + " · " + money(InterestPolicy.paymentInterestAmount(it)) + " · " + it.mode }) { id = it.id }
        var date by remember(renewal, id) { mutableStateOf(selected?.date?.takeIf { !renewal }?.let {
            runCatching { LocalDate.parse(it).format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-uuuu")) }.getOrNull()
        } ?: todayText()) }
        var reason by remember(renewal,id) { mutableStateOf("") }
        OutlinedTextField(date,{ date = it },label = { Text("Agreed date · DD-MM-YYYY") })
        OutlinedTextField(reason,{ reason = it },label = { Text("Evidence or terms") })
        Button({
            val receipt = if (renewal) null else selected
            close()
            vm.bookRepairDelegate.preview("Document loan history") { previewLoanReview(loan,iso(date),receipt,reason) }
        },enabled = (renewal || selected != null) && reason.isNotBlank() && iso(date).isNotBlank()) { Text("Preview history note") }
        HorizontalDivider()
        statement.drop(7).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun shareLoanStatement(context: android.content.Context, name: String, date: String, currency: String, lines: List<String>) {
    val file = ExportUtility.exportCacheFile(context, ExportUtility.filename("Loan", java.util.UUID.randomUUID().toString(), "pdf"))
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val doc = android.graphics.pdf.PdfDocument()
    try {
        val wrapped = mutableListOf<String>()
        paint.textSize = 11f
        for (line in lines) {
            var rest = line.replace('\n',' ')
            while (rest.isNotEmpty()) {
                val count = paint.breakText(rest,true,505f,null).coerceAtLeast(1)
                wrapped.add(rest.take(count))
                rest = rest.drop(count)
            }
        }
        for ((index,group) in wrapped.chunked(33).withIndex()) {
            val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(595,842,index+1).create())
            val canvas = page.canvas
            paint.color = android.graphics.Color.rgb(26,74,104)
            paint.textSize = 19f
            canvas.drawText("Loan statement",40f,54f,paint)
            paint.textSize = 12f
            canvas.drawText(name.take(paint.breakText(name,true,500f,null)),40f,80f,paint)
            canvas.drawText("As of $date   ·   $currency",40f,101f,paint)
            canvas.drawLine(40f,116f,555f,116f,paint)
            paint.textSize = 11f
            paint.color = android.graphics.Color.DKGRAY
            group.forEachIndexed { i,line -> canvas.drawText(line,40f,142f+19f*i,paint) }
            canvas.drawText("Fynlo Ledger    /    " + (index + 1),40f,804f,paint)
            doc.finishPage(page)
        }
        file.outputStream().use { doc.writeTo(it) }
    } finally { doc.close() }
    val uri = androidx.core.content.FileProvider.getUriForFile(context,context.packageName + ".provider",file)
    val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(android.content.Intent.EXTRA_STREAM,uri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(android.content.Intent.createChooser(share, "Share loan statement"))
}

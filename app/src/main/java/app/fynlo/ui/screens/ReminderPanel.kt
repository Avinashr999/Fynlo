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

@Composable internal fun ReminderPanel(vm: FinanceViewModel, day: LocalDate, money: (Double) -> String) {
    val report by vm.ledgerAccountabilityReport.collectAsState()
    val rows = report.reminders
    if (rows.isEmpty()) return
    val overdue = rows.filter { it.overdue }
    val undated = rows.filter { it.noDate && it.verified == null && it.snoozedUntil == null }
    val due = rows.filter { it.needsAttention }
    val managed = rows.filter { it.snoozedUntil != null || it.verified != null || it.followUp }
    ReviewTitle("Loan and debt reminders")
    val sync by vm.reminderStatus.collectAsState(initial = "")
    if (sync.isNotEmpty()) Text(sync,style = MaterialTheme.typography.bodySmall)
    Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
        Figure("Past due",overdue.size.toString())
        Figure("No due date · optional review",rows.count { it.noDate }.toString())
        Figure("Due today or later",rows.count { it.due != null && !it.overdue }.toString())
    }
    val filters = listOf("Review now" to due, "Optional" to undated, "My choices" to managed, "All open" to rows)
    var tab by remember { mutableIntStateOf(0) }
    var selected by remember(tab) { mutableStateOf("") }
    Column {
        filters.chunked(2).forEachIndexed { group, pair ->
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEachIndexed { index, (label, items) ->
                    val position = group * 2 + index
                    FilterChip(tab == position, { tab = position }, { Text(label + " · " + items.size) },
                        Modifier.weight(1f))
                }
            }
        }
    }
    val items = filters[tab].second
    if (items.isEmpty()) {
        Text(if (tab == 0) "No reminders due." else "No matching records.")
    } else {
        val row = items.firstOrNull { it.key == selected } ?: items.first()
        fun label(r: LoanReminder) = r.name + (if (r.kind == "loan") " · Lent " else " · Borrowed ") + r.start
        Pick("Record",items,row,::label) { selected = it.key }
        key(row.key) {
            val status = when {
                row.invalidDate -> "Check the saved due date"
                row.overdue -> "Overdue · due " + row.due
                row.due == day -> "Due today"
                row.due != null -> "Due " + row.due
                else -> "No due date recorded"
            }
            Text(status, color = if (row.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
                AmountPair("Principal outstanding", money(row.principal), "Interest due", money(row.interest))
            }
            val loans by vm.borrowers.collectAsState()
            val loan = loans.singleOrNull { row.kind == "loan" && it.id == row.id }
            if (loan != null && loan.interestStopDate.isNotBlank()) {
                Figure("Interest stops on", loan.interestStopDate)
            }
            val last = row.recentInterest.firstOrNull()
            if (last != null) {
                Figure(if (row.kind == "loan") "Last interest received" else "Last interest paid",last.toString())
                if (row.monthly) Text("Interest recorded in at least three consecutive recent months.")
            }
            row.verified?.let { Text(it) }
            row.snoozedUntil?.let { Text("Next review · " + it) }
            if (row.followUp) Text("Scheduled review due")
            var options by remember { mutableStateOf(false) }
            OutlinedButton({ options = !options },Modifier.fillMaxWidth()) {
                Text(if (options) "Hide options" else "Manage reminder")
            }
            if (options) {
                Text("These choices apply only to this record and sync when signed in. Verification leaves overdue alerts active. A reminder appears in Book check on the chosen date.",
                    style = MaterialTheme.typography.bodySmall)
                fun choose(value: String?) {
                    val choice = when {
                        value == null -> null
                        value == LoanReminder.LONG_TERM || value == LoanReminder.OPEN_ENDED ->
                            listOfNotNull(value,row.snoozedUntil).joinToString("|")
                        else -> listOfNotNull(row.verified,value).joinToString("|")
                    }
                    vm.setReminder(row,choice)
                    options = false
                }
                if (loan != null && loan.stopInterestAfterDue && loan.interestStopDate.isBlank() &&
                    row.due != null && row.due <= day && loan.due == row.due.toString()) {
                    OutlinedButton({
                        vm.bookRepairDelegate.preview("Remove due date for " + loan.name + " · Keep interest stopped at " + loan.due) {
                            requireOpenPreview(loan.date,loan.projectId)
                            require(dao.getBorrowerById(loan.id) == loan) { "Loan changed. Review it again." }
                            val updated = loan.withoutDeadline()
                            val payments = dao.getPaymentsForLoanOnce(loan.id)
                            check(InterestPolicy.borrowerSnapshot(loan,payments) ==
                                InterestPolicy.borrowerSnapshot(updated,payments)) { "Interest would change. No edits made." }
                            dao.insertBorrower(updated)
                        }
                    }) { Text("Remove due date and keep interest stopped") }
                }
                if (!row.invalidDate) {
                    TextButton({ choose(LoanReminder.LONG_TERM) }) { Text(LoanReminder.LONG_TERM) }
                    if (row.noDate) TextButton({ choose(LoanReminder.OPEN_ENDED) }) { Text(LoanReminder.OPEN_ENDED) }
                    Text("Remind me after")
                    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf(30L,60L,90L).forEach { days ->
                            TextButton({ choose(day.plusDays(days).toString()) }) { Text(days.toString() + " days") }
                        }
                    }
                }
                if (row.verified != null || row.snoozedUntil != null || row.followUp) {
                    TextButton({ choose(null) }) { Text("Reset reminder") }
                }
            }
        }
    }
    HorizontalDivider()
}

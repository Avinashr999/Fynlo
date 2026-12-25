package app.fynlo.ui.screens

import app.fynlo.ui.theme.Emerald500
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLocale
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.DateUtils
import app.fynlo.logic.DebtLiabilityCalculator
import app.fynlo.logic.InterestEngine
import app.fynlo.ui.theme.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

// ── Data ──────────────────────────────────────────────────────────────────────

private enum class DueStatus { OVERDUE, TODAY, UPCOMING_SOON, UPCOMING, SETTLED }

private enum class DueKind { LENDING, DEBT }

private data class DueEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: DueKind,
    val dueDate: LocalDate,
    val outstanding: Double,
    val status: DueStatus
)

private fun dueStatus(due: LocalDate, today: LocalDate, outstanding: Double): DueStatus = when {
    outstanding <= 0          -> DueStatus.SETTLED
    due.isBefore(today)       -> DueStatus.OVERDUE
    due.isEqual(today)        -> DueStatus.TODAY
    due.isBefore(today.plusDays(7)) -> DueStatus.UPCOMING_SOON
    else                      -> DueStatus.UPCOMING
}

@Composable
private fun statusColor(s: DueStatus): Color = when (s) {
    DueStatus.OVERDUE        -> SemanticRed
    DueStatus.TODAY          -> MaterialTheme.colorScheme.primary   // emerald
    DueStatus.UPCOMING_SOON  -> SemanticAmber
    DueStatus.UPCOMING       -> SemanticBlue
    DueStatus.SETTLED        -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
}

// ── Screen ────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionCalendarScreen(
    viewModel: FinanceViewModel,
    onNavigateBack: () -> Unit = {},
    onNavigateToBorrower: (String) -> Unit = {},
    onNavigateToDebt: (String) -> Unit = {},
) {
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val hidden by viewModel.isPrivacyMode.collectAsState()
    var remindersOpen by remember { mutableStateOf(false) }
    val today by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
    val locale = LocalLocale.current.platformLocale
    val dbFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    var focus by remember(today) { mutableStateOf(today) }
    val displayMonth = YearMonth.from(focus)
    var fullMonth by remember { mutableStateOf(false) }
    var filter by remember(today) { mutableStateOf<DueStatus?>(null) }
    var selectedDate by remember(today) { mutableStateOf<LocalDate?>(today) }

    val allEntries = rememberDues(viewModel, today)
    // Group by date for the calendar
    val entriesByDate = remember(allEntries) {
        allEntries.groupBy { it.dueDate }
    }

    val selectedEntries = remember(selectedDate, filter, allEntries) {
        allEntries.filter { entry ->
            when (filter) {
                DueStatus.UPCOMING -> entry.status == DueStatus.UPCOMING || entry.status == DueStatus.UPCOMING_SOON
                null -> selectedDate == null || entry.dueDate == selectedDate
                else -> entry.status == filter
            }
        }.sortedBy { it.dueDate }
    }
    fun choose(date: LocalDate) {
        filter = null
        selectedDate = if (selectedDate == date) null else date
        focus = date
    }
    val overdue = allEntries.count { it.status == DueStatus.OVERDUE }
    val upcoming = allEntries.count { it.dueDate > today && it.status != DueStatus.SETTLED }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { filter = null; selectedDate = null }) { Text("All dates") }
                TextButton(onClick = { fullMonth = !fullMonth }) { Text(if (fullMonth) "Week view" else "Full month") }
            }
        }
        item {
            Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { focus = if (fullMonth) focus.minusMonths(1) else focus.minusWeeks(1) }) {
                            Icon(Icons.Default.ChevronLeft, if (fullMonth) "Previous month" else "Previous week")
                        }
                        Text(displayMonth.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale)),
                            Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        IconButton(onClick = { focus = if (fullMonth) focus.plusMonths(1) else focus.plusWeeks(1) }) {
                            Icon(Icons.Default.ChevronRight, if (fullMonth) "Next month" else "Next week")
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                        listOf("Su", "Mo", "Tu", "We", "Th", "Fr", "Sa").forEach { day ->
                            Text(day, Modifier.weight(1f), textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (fullMonth) {
                        CalendarGrid(displayMonth, today, selectedDate, entriesByDate, ::choose)
                    } else {
                        val start = focus.minusDays((focus.dayOfWeek.value % 7).toLong())
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                            repeat(7) { day ->
                                val date = start.plusDays(day.toLong())
                                val dues = entriesByDate[date].orEmpty().filter { it.status != DueStatus.SETTLED }
                                val status = dues.minByOrNull { it.status.ordinal }?.status
                                CalendarDay(date.dayOfMonth, date == today, date == selectedDate,
                                    status?.let { state -> @Composable { statusColorValue(state) } },
                                    dues.size, { choose(date) }, Modifier.weight(1f))
                            }
                        }
                    }
                    if (fullMonth) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            LegendItem("Overdue", SemanticRed)
                            LegendItem("Today", MaterialTheme.colorScheme.primary)
                            LegendItem("This week", SemanticAmber)
                            LegendItem("Upcoming", SemanticBlue)
                        }
                    }
                }
            }
        }
        item {
            val filters = listOf(DueStatus.TODAY, DueStatus.OVERDUE, DueStatus.UPCOMING_SOON, DueStatus.UPCOMING)
            app.fynlo.ui.components.LoanFilterTabs(
                options = listOf("Today", "Overdue ($overdue)", "Next 6 days", "Upcoming ($upcoming)"),
                selectedIndex = if (selectedDate == today) 0 else filters.indexOfFirst { it == filter },
                onSelected = { i ->
                    selectedDate = if (i == 0) today else null
                    if (i == 0) focus = today
                    filter = if (i == 0) null else filters[i]
                }, modifier = Modifier.padding(vertical = 12.dp),
            )
            if (filter == null && selectedDate != today) {
                Text(selectedDate?.let { DateUtils.formatToDisplay(it.format(dbFmt)) } ?: "All dates",
                    style = MaterialTheme.typography.titleMedium)
            }
        }
        if (selectedEntries.isEmpty()) item {
            Text("No dues for this selection", Modifier.padding(vertical = 16.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        listOf(DueKind.LENDING, DueKind.DEBT).forEach { kind ->
            val group = selectedEntries.filter { it.kind == kind }
            if (group.isNotEmpty()) {
                item(key = "header-$kind") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (kind == DueKind.LENDING) "To collect" else "To pay",
                            Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Text(if (hidden) "••••" else CurrencyFormatter.exact(group.sumOf { it.outstanding }, currencyCode, locale),
                            style = MaterialTheme.typography.titleMedium)
                    }
                }
                items(group, key = { it.kind.name + ":" + it.id }) { entry ->
                    DueEntryCard(entry, currencyCode, today, locale) {
                        if (kind == DueKind.LENDING) onNavigateToBorrower(entry.id) else onNavigateToDebt(entry.id)
                    }
                }
            }
        }
        if (!hidden && allEntries.isNotEmpty()) item {
            TextButton(onClick = { remindersOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Manage reminders")
            }
            if (remindersOpen) app.fynlo.ui.components.FormDialog("Manage reminders", { remindersOpen = false }) {
                ReminderPanel(viewModel, today) { value -> CurrencyFormatter.exact(value, currencyCode, locale) }
            }
        }
        item {
            TextButton(onClick = onNavigateBack, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                Text("Back", Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun CalendarGrid(
    month: YearMonth,
    today: LocalDate,
    selectedDate: LocalDate?,
    entriesByDate: Map<LocalDate, List<DueEntry>>,
    onSelectDate: (LocalDate) -> Unit
) {
    val firstDay  = month.atDay(1)
    val lastDay   = month.atEndOfMonth()
    // Sunday = 0 offset
    val startOffset = (firstDay.dayOfWeek.value % 7)
    val totalCells  = startOffset + lastDay.dayOfMonth
    val rows        = (totalCells + 6) / 7

    Column(modifier = Modifier.padding(horizontal = 8.dp)) {
        repeat(rows) { row ->
            Row(modifier = Modifier.fillMaxWidth()) {
                repeat(7) { col ->
                    val cellIndex = row * 7 + col
                    val dayNum    = cellIndex - startOffset + 1
                    if (dayNum < 1 || dayNum > lastDay.dayOfMonth) {
                        Spacer(Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        val date     = month.atDay(dayNum)
                        val entries  = entriesByDate[date] ?: emptyList()
                        val isToday  = date == today
                        val isSelected = date == selectedDate
                        val topStatus = entries
                            .filter { it.status != DueStatus.SETTLED }
                            .minByOrNull { it.status.ordinal }?.status

                        CalendarDay(
                            day        = dayNum,
                            isToday    = isToday,
                            isSelected = isSelected,
                            dotColor   = topStatus?.let { s ->
                                @Composable { statusColorValue(s) }
                            },
                            entryCount = entries.filter { it.status != DueStatus.SETTLED }.size,
                            onClick    = { onSelectDate(date) },
                            modifier   = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun statusColorValue(s: DueStatus): Color = when (s) {
    DueStatus.OVERDUE        -> SemanticRed
    DueStatus.TODAY          -> MaterialTheme.colorScheme.primary
    DueStatus.UPCOMING_SOON  -> SemanticAmber
    DueStatus.UPCOMING       -> SemanticBlue
    DueStatus.SETTLED        -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
}

@Composable
private fun CalendarDay(
    day: Int,
    isToday: Boolean,
    isSelected: Boolean,
    dotColor: (@Composable () -> Color)?,
    entryCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .padding(2.dp)
            .clip(CircleShape)
            .then(
                if (isSelected) Modifier.background(MaterialTheme.colorScheme.primary)
                else if (isToday) Modifier.background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                else Modifier
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = day.toString(),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 13.sp
                ),
                color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                        else if (isToday) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface
            )
            if (dotColor != null && entryCount > 0) {
                val dc = if (isSelected) MaterialTheme.colorScheme.onPrimary else dotColor()
                Row(
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.height(6.dp)
                ) {
                    // Show up to 3 dots
                    repeat(minOf(entryCount, 3)) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(dc)
                        )
                        if (it < minOf(entryCount, 3) - 1) Spacer(Modifier.width(2.dp))
                    }
                }
            } else {
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

// ── Due entry card ────────────────────────────────────────────────────────────

@Composable
private fun DueEntryCard(
    entry: DueEntry,
    currencyCode: String,
    today: LocalDate,
    locale: Locale,
    onClick: () -> Unit
) {
    val color = statusColorValue(entry.status)
    val dbFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    val statusLabel = when (entry.status) {
        DueStatus.OVERDUE       -> {
            val days = java.time.temporal.ChronoUnit.DAYS.between(entry.dueDate, today)
            "${app.fynlo.logic.pluralize(days, "day")} overdue"
        }
        DueStatus.TODAY         -> "Due today"
        DueStatus.UPCOMING_SOON -> {
            val days = java.time.temporal.ChronoUnit.DAYS.between(today, entry.dueDate)
            "Due in ${app.fynlo.logic.pluralize(days, "day")}"
        }
        DueStatus.UPCOMING      -> "Due ${DateUtils.formatToDisplay(entry.dueDate.format(dbFmt))}"
        DueStatus.SETTLED       -> "Settled"
    }

    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(20.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Status bar
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = color
                )
                if (entry.subtitle.isNotBlank()) {
                    Text(
                        entry.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    CurrencyFormatter.detail(entry.outstanding, currencyCode, locale),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.ExtraBold,
                        color = color
                    )
                )
                Text(
                    "outstanding",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun rememberDues(viewModel: FinanceViewModel, today: LocalDate): List<DueEntry> {
    val borrowers by viewModel.borrowers.collectAsState()
    val debts by viewModel.debts.collectAsState()
    val payments by viewModel.payments.collectAsState()
    val debtPayments by viewModel.debtPayments.collectAsState()
    val dbFmt = DateTimeFormatter.ISO_LOCAL_DATE
    // Build due entries for all active borrower and debt rows that have a due date.
    return remember(borrowers, debts, payments, debtPayments, today) {
        val paymentsByLoan = payments.groupBy { it.loanId }
        val paymentsByDebt = debtPayments.groupBy { it.debtId }
        val lendingEntries = borrowers
            .filter { it.due.isNotBlank() && app.fynlo.logic.InterestPolicy.borrowerPrincipalOutstanding(it, paymentsByLoan[it.id].orEmpty()) > 0.01 }
            .mapNotNull { b ->
                try {
                    val due = LocalDate.parse(b.due, dbFmt)
                    val outstanding = app.fynlo.logic.InterestPolicy.borrowerSnapshot(b, paymentsByLoan[b.id].orEmpty()).totalReceivable
                    DueEntry(
                        id = b.id,
                        title = b.name,
                        subtitle = b.phone,
                        kind = DueKind.LENDING,
                        dueDate = due,
                        outstanding = outstanding,
                        status = dueStatus(due, today, outstanding),
                    )
                } catch (e: Exception) { null }
            }
        val debtEntries = debts
            .filter { it.due.isNotBlank() && it.status != "Cleared" }
            .mapNotNull { d: Debt ->
                try {
                    val due = LocalDate.parse(d.due, dbFmt)
                    val outstanding = app.fynlo.logic.InterestPolicy.debtSnapshot(d, paymentsByDebt[d.id].orEmpty()).totalPayable
                    DueEntry(
                        id = d.id,
                        title = d.name,
                        subtitle = "Debt you owe",
                        kind = DueKind.DEBT,
                        dueDate = due,
                        outstanding = outstanding,
                        status = dueStatus(due, today, outstanding),
                    )
                } catch (e: Exception) { null }
            }
        lendingEntries + debtEntries
    }

}

@Composable
internal fun DueToday(viewModel: FinanceViewModel, day: LocalDate, money: (Double) -> String, open: (String) -> Unit) {
    val entries = rememberDues(viewModel, day)
    val today = remember(entries, day) { entries.filter { it.status == DueStatus.TODAY } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Due today", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton({ open("collection_calendar") }) { Text("View all") }
    }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth()) {
            if (today.isEmpty()) Text("Nothing due today", Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            today.take(2).forEachIndexed { index, item ->
                val lent = item.kind == DueKind.LENDING
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                Row(Modifier.fillMaxWidth().clickable {
                    open((if (lent) "customer/" else "debt/") + android.net.Uri.encode(item.id))
                }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (lent) "Receivable" else "Payable", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(money(item.outstanding), Modifier.weight(1f), textAlign = TextAlign.End,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (lent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

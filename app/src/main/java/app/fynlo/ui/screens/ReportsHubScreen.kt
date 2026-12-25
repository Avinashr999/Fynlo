package app.fynlo.ui.screens
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLocale
import app.fynlo.FinanceViewModel
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.isGeneratedJournalEntry
import app.fynlo.logic.isOperatingCashEntry
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import app.fynlo.ui.theme.*

/**
 * C15a (3.2.29) - Reports landing as **pure launcher** (UX_AUDIT section C15a).
 *
 * Previous version mixed two responsibilities: it inlined the same data the
 * detail screens render (Income/Expense breakdown, Net Worth Trend mini-chart,
 * "Where Money Went" + "Where Money Came From" category bars) AND also showed
 * the launcher tiles below. That's the "duplicate" the audit calls out - the
 * inline blocks just preview what the user gets if they tap the corresponding
 * tile, so they're redundant on a Home-archetype landing.
 *
 * Now: date-range chip row at the top + a clean 3xN grid of tiles. Each tile
 * carries a one-line preview value computed against the selected range (audit
 * fix #3), so the landing still tells the user what's going on at a glance
 * without rendering the full visualizations.
 *
 * The tiles route to the same detail screens as before; nav surface unchanged.
 */
@Composable
fun ReportsHubScreen(
    viewModel: FinanceViewModel,
    onNavigateToPL: () -> Unit = {},
    onNavigateToNetWorth: () -> Unit = {},
    onNavigateToMoneyFlow: () -> Unit = {},
    onNavigateToInterest: () -> Unit = {},
    onNavigateToMonthly: () -> Unit = {},
    onNavigateToDebtPayoff: () -> Unit = {},
    onNavigateToLoanCalc: () -> Unit = {},
) {
    LaunchedEffect(Unit) { app.fynlo.data.Analytics.screenView("Reports") }
    val transactions   by viewModel.transactions.collectAsState()
    val summary        by viewModel.financialSummary.collectAsState()
    // C21 Stage 2 - collect borrowers + debts + investments so the Export
    // PDF button at the top of this hub produces a comprehensive report
    // (was passing emptyList() for each pre-Stage 2; only summary +
    // transactions made it through).
    val borrowers      by viewModel.borrowers.collectAsState()
    val debts          by viewModel.debts.collectAsState()
    val investments    by viewModel.investments.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode   = currentProject?.currency ?: "INR"
    val locale         = LocalLocale.current.platformLocale
    // C21 Stage 3 - net-worth snapshots for the trend-line chart in the
    // exported PDF. The on-screen Reports landing already uses these via
    // the tile preview computation; threading them to Export PDF too.
    val snapshots      by viewModel.getNetWorthSnapshots().collectAsState(initial = emptyList())
    // C11 (3.2.40) - user's Date Format pref for the PDF date columns.
    val dateFormat     by app.fynlo.data.UserPreferences.dateFormat(androidx.compose.ui.platform.LocalContext.current)
        .collectAsState(initial = app.fynlo.logic.DateUtils.DEFAULT_COMPACT_PATTERN)

    var selectedRange by remember { mutableStateOf("This Month") }
    val ranges = listOf("This Month", "Last Month", "Last 3M", "Last 6M", "This Year", "All Time")

    val today by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
    val (fromDate, toDate) = remember(selectedRange, today) {
        when (selectedRange) {
            "This Month"  -> today.withDayOfMonth(1) to today
            "Last Month"  -> today.minusMonths(1).withDayOfMonth(1) to
                             today.minusMonths(1).withDayOfMonth(today.minusMonths(1).lengthOfMonth())
            "Last 3M"     -> today.minusMonths(3).withDayOfMonth(1) to today
            "Last 6M"     -> today.minusMonths(6).withDayOfMonth(1) to today
            "This Year"   -> today.withDayOfYear(1) to today
            else          -> LocalDate.of(2000, 1, 1) to today
        }
    }
    val fromStr = fromDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
    val toStr   = toDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))

    // Pre-computed previews - each tile reads one of these. Memoised on
    // [transactions, fromStr, toStr] so range changes recompute in one pass.
    data class RangeAggregate(
        val income: Double,
        val expense: Double,
        val plNet: Double,
        val flowGross: Double,
        val interestIncome: Double,
        val monthlyNet: Double,
    )
    val agg = remember(transactions, fromStr, toStr) {
        val inRange = transactions.filter {
            it.date in fromStr..toStr && !it.isGeneratedJournalEntry()
        }
        val plList = inRange.filter { it.isOperatingCashEntry() }
        val income  = plList.filter { it.type.equals("income", true)  }.sumOf { it.amount }
        val expense = plList.filter { it.type.equals("expense", true) }.sumOf { it.amount }
        val flow    = inRange.sumOf { it.amount }  // gross movement, finance included
        val interest = inRange
            .filter { it.type.equals("income", true) && it.category.equals("Interest", true) }
            .sumOf { it.amount }
        // Monthly Summary preview is always "this calendar month" net regardless
        // of selectedRange - that screen has its own month picker, so the tile
        // surfaces the most-useful snapshot (current month).
        val mFrom = today.withDayOfMonth(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val mTo   = today.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val mPl = transactions.filter {
            it.date in mFrom..mTo && it.isOperatingCashEntry()
        }
        val mIncome  = mPl.filter { it.type.equals("income",  true) }.sumOf { it.amount }
        val mExpense = mPl.filter { it.type.equals("expense", true) }.sumOf { it.amount }
        RangeAggregate(
            income = income,
            expense = expense,
            plNet          = income - expense,
            flowGross      = flow,
            interestIncome = interest,
            monthlyNet     = mIncome - mExpense,
        )
    }
    val totalDebt = summary.totalDebtPrincipal + summary.totalDebtInterest

    val hidden by viewModel.isPrivacyMode.collectAsState()
    fun preview(v: Double): String = CurrencyFormatter.exact(v, currencyCode, locale)

    val green = app.fynlo.ui.theme.LedgerIncome
    val red   = MaterialTheme.colorScheme.error
    val blue  = MaterialTheme.colorScheme.onSurfaceVariant
    var showPlanning by rememberSaveable { mutableStateOf(true) }

    Column(
        modifier = Modifier.fillMaxSize()
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        val periodLabel = if (selectedRange == "All Time") "All time"
            else "${fromDate.format(DateTimeFormatter.ofPattern("dd MMM yyyy"))} - ${toDate.format(DateTimeFormatter.ofPattern("dd MMM yyyy"))}"
        Spacer(Modifier.height(8.dp))
        LedgerPanel {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically
            ) {
                Box(Modifier.weight(1f).padding(end = 8.dp)) {
                    app.fynlo.ui.components.FynloChoiceDropdown(
                        label = "Period", options = ranges, selected = selectedRange,
                        onPick = { selectedRange = it },
                    )
                }
                val context = androidx.compose.ui.platform.LocalContext.current
                val projectName = currentProject?.name ?: "Personal"
                TextButton(
                    onClick = {
                        // C21 Stage 1 - standardized filename + identity row.
                        val file = app.fynlo.logic.ExportUtility.exportCacheFile(
                            context,
                            app.fynlo.logic.ExportUtility.filename("Report", projectName, "pdf")
                        )
                        file.outputStream().use {
                            app.fynlo.logic.ExportUtility.generatePDF(
                                it, summary, transactions, borrowers, investments,
                                currencyCode = currencyCode,
                                projectName  = projectName,
                                userEmail    = app.fynlo.data.AuthManager().userEmail,
                                periodLabel  = periodLabel,
                                debts        = debts,
                                snapshots    = snapshots,
                                dateFormat   = dateFormat,
                                history = app.fynlo.logic.StatementHistory(viewModel.payments.value, viewModel.debtPayments.value, viewModel.collectionStarts.value),
                            )
                        }
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context, "${context.packageName}.provider", file)
                        context.startActivity(android.content.Intent.createChooser(
                            android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "application/pdf"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, "Export Report"))
                    },
                ) {
                    Text("Export PDF")
                }
            }

            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Text(
                    periodLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            Text("Net income", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (hidden) "Hidden" else preview(agg.plNet), style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(20.sp, 36.sp),
                maxLines = 1, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            if (!hidden && agg.income + agg.expense > 0.0) {
                LinearProgressIndicator(
                    progress = { (agg.income / (agg.income + agg.expense)).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.padding(vertical = 16.dp).fillMaxWidth().height(8.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Income" to agg.income, "Expenses" to agg.expense).forEach { (label, amount) ->
                    Column(Modifier.weight(1f), horizontalAlignment = if (label == "Income") Alignment.Start else Alignment.End) {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (hidden) "Hidden" else preview(amount), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1,
                            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(12.sp, 18.sp))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        val plPrev      = (if (agg.plNet >= 0) "+" else "") + preview(agg.plNet)
        val plPrevColor = if (agg.plNet >= 0) green else red
        val nwPrev      = preview(summary.netWorth)
        val mfPrev      = if (agg.flowGross == 0.0) "No activity" else preview(agg.flowGross)
        val intPrev     = preview(agg.interestIncome)
        val msPrev      = (if (agg.monthlyNet >= 0) "+" else "") + preview(agg.monthlyNet)
        val msPrevColor = if (agg.monthlyNet >= 0) green else red
        val dpPrev      = if (totalDebt > 0) preview(totalDebt) else "Debt free"
        val dpPrevColor = if (totalDebt > 0) red else green

        ReportGroup(title = "Reports", count = "5") {
            PersonalReportRow(
                icon = Icons.AutoMirrored.Filled.List,
                title = "Profit & Loss",
                subtitle = "Income less expenses",
                value = if (hidden) "Hidden" else plPrev,
                iconTint = green,
                valueColor = if (hidden) MaterialTheme.colorScheme.onSurface else plPrevColor,
                onClick = onNavigateToPL,
            )
            PersonalReportRow(
                icon = Icons.Default.DateRange,
                title = "Monthly Summary",
                subtitle = "This month's categories",
                value = if (hidden) "Hidden" else msPrev,
                iconTint = blue,
                valueColor = if (hidden) MaterialTheme.colorScheme.onSurface else msPrevColor,
                onClick = onNavigateToMonthly,
            )
            PersonalReportRow(
                icon = Icons.AutoMirrored.Filled.TrendingUp,
                title = "Net worth history",
                subtitle = "Current balance",
                value = if (hidden) "Hidden" else nwPrev,
                iconTint = blue,
                valueColor = if (hidden) MaterialTheme.colorScheme.onSurface else if (summary.netWorth >= 0) green else red,
                onClick = onNavigateToNetWorth,
            )
            PersonalReportRow(
                icon = Icons.Default.AccountBalance,
                title = "Interest Income",
                subtitle = "Interest collected",
                value = if (hidden) "Hidden" else intPrev,
                iconTint = green,
                valueColor = if (hidden) MaterialTheme.colorScheme.onSurface else green,
                onClick = onNavigateToInterest,
            )
            PersonalReportRow(
                icon = Icons.Default.SwapHoriz,
                title = "Money Flow",
                subtitle = "Money in, out, and transfers",
                value = if (hidden) "Hidden" else mfPrev,
                iconTint = Carbon500,
                valueColor = if (hidden) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface,
                onClick = onNavigateToMoneyFlow,
            )
        }
        FinancialReview(viewModel, currencyCode)
        TextButton(onClick = { showPlanning = !showPlanning }, modifier = Modifier.fillMaxWidth()) {
            Text("Planning tools", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
            Icon(if (showPlanning) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
        if (showPlanning) ReportGroup(title = "Loans and debt", count = "2") {
            PersonalReportRow(
                icon = Icons.Default.Schedule,
                title = "Debt Payoff",
                subtitle = "Outstanding debt and payoff planning.",
                value = if (hidden) "Hidden" else dpPrev,
                iconTint = red,
                valueColor = if (hidden) MaterialTheme.colorScheme.onSurface else dpPrevColor,
                onClick = onNavigateToDebtPayoff,
            )
            PersonalReportRow(
                icon = Icons.Default.Calculate,
                title = "EMI Calculator",
                subtitle = "Estimate EMI, interest, and repayment schedule.",
                value = "Calculator",
                iconTint = Carbon500,
                valueColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = onNavigateToLoanCalc,
            )
        }


        Spacer(Modifier.height(48.dp))
    }
}

@Composable
private fun ReportGroup(
    title: String,
    count: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 16.dp), content = content)
        }
    }
}

@Composable
private fun PersonalReportRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    value: String,
    iconTint: Color,
    valueColor: Color,
    onClick: () -> Unit,
) {
    val stack = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.12f ||
        androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 370 || value.length > 14
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (title == "Monthly Summary") Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (stack) Text(value, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, color = valueColor)
        }
        if (!stack) Text(value, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, color = valueColor, textAlign = TextAlign.End)
        Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(Modifier.padding(start = 32.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
}

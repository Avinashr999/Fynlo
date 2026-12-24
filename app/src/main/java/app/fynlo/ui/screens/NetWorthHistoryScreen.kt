package app.fynlo.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.NetWorthSnapshot
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.NetWorthHistoryPolicy
import app.fynlo.logic.NetWorthTimeline
import app.fynlo.logic.historyDifference
import app.fynlo.ui.theme.LedgerIncome
import app.fynlo.ui.theme.PremiumSoftGlassPanel
import app.fynlo.ui.theme.TemplateScreenPadding
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private class HistoryFormat(val currency: String, val locale: Locale, val hidden: Boolean) {
    private val fullDate = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
    private val monthLabel = DateTimeFormatter.ofPattern("MMMM yyyy", locale)

    fun date(iso: String): String = runCatching { LocalDate.parse(iso).format(fullDate) }.getOrDefault(iso)
    fun month(iso: String): String = LocalDate.parse(iso).format(monthLabel)
    fun money(value: Double): String = when {
        hidden -> "Hidden"
        !value.isFinite() -> "Unavailable"
        else -> CurrencyFormatter.exact(value, currency, locale)
    }

    fun change(value: Double) = (if (!hidden && value > 0) "+" else "") + money(value)

    @Composable
    fun tint(value: Double): Color = when {
        hidden || value == 0.0 -> MaterialTheme.colorScheme.onSurfaceVariant
        value > 0 -> LedgerIncome
        else -> MaterialTheme.colorScheme.error
    }
}

@Composable
fun NetWorthHistoryScreen(viewModel: FinanceViewModel, navigate: (String) -> Unit) {
    val application = androidx.compose.ui.platform.LocalContext.current.applicationContext
    androidx.compose.runtime.LaunchedEffect(application) {
        (application as? app.fynlo.FynloApplication)?.syncManager?.requestHistory()
    }
    val summary by viewModel.financialSummary.collectAsState()
    val project by viewModel.currentProject.collectAsState()
    val hidden by viewModel.isPrivacyMode.collectAsState()
    val today by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
    val locale = LocalLocale.current.platformLocale
    val format = remember(project?.currency, locale, hidden) {
        HistoryFormat(project?.currency ?: "INR", locale, hidden)
    }
    key(project?.id) {
        var explain by remember { mutableStateOf(false) }
        if (explain && !hidden) WorthDetails(viewModel, navigate, { explain = false }, showHistory = false)
        val history = remember(viewModel) { viewModel.getAllNetWorthHistory() }
        val rows by history.collectAsState(initial = emptyList())
        val timeline = remember(rows, today) { NetWorthTimeline.from(rows, today) }
        val previous = timeline.days.firstOrNull { it.date < today.toString() }
        var monthly by rememberSaveable { mutableStateOf(false) }
        var expanded by rememberSaveable { mutableStateOf<String?>(null) }
        var showArchive by rememberSaveable { mutableStateOf(false) }
        val entries = if (monthly) timeline.months else timeline.days
        val listState = rememberLazyListState()

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = TemplateScreenPadding, vertical = 14.dp),
        ) {
            item(key = "today") {
                PremiumSoftGlassPanel {
                    Text("Today, " + format.date(today.toString()), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Amount(format.money(summary.netWorth), 31, MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp), align = TextAlign.Start)
                    if (previous != null && !hidden) {
                        val change = historyDifference(summary.netWorth, previous.netWorth)
                        val movement = if (change == 0.0) "No change" else format.change(change)
                        Text("$movement since ${format.date(previous.date)}",
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                            color = format.tint(change), modifier = Modifier.padding(top = 4.dp))
                    }
                    if (!hidden) TextButton({ explain = true }) { Text("Explain this balance and change") }
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    DetailLine("Assets", format.money(summary.totalAssets))
                    DetailLine("Debts", format.money(summary.totalDebtPrincipal + summary.totalDebtInterest))
                }
            }
            if (entries.isNotEmpty()) {
                item(key = "period") {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        listOf("Saved days", "Monthly").forEachIndexed { index, label ->
                            SegmentedButton(
                                selected = monthly == (index == 1),
                                onClick = {
                                    monthly = index == 1
                                    expanded = null
                                    listState.requestScrollToItem(0)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index, 2),
                                icon = {},
                            ) { Text(label) }
                        }
                    }
                    val first = format.date(timeline.days.last().date)
                    Text(
                        if (monthly) "Last saved total in each month"
                        else if (timeline.days.size == 1) "First saved total: $first"
                        else "${timeline.days.size} saved dates since $first",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                }
                itemsIndexed(entries, key = { _, row -> row.date }) { index, row ->
                    val prior = entries.getOrNull(index + 1)
                    SavedTotal(row, prior, monthly, format, expanded == row.date) {
                        expanded = if (expanded == row.date) null else row.date
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
            } else {
                item(key = "empty") {
                    Text("No complete totals saved yet", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 24.dp))
                    Text("Daily totals appear here as you use your ledger.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (timeline.unverified.isNotEmpty()) {
                item(key = "archive") {
                    Disclosure("Older records (${timeline.unverified.size})", showArchive) { showArchive = !showArchive }
                    if (showArchive) {
                        Text("These older totals could not be verified. They are kept for reference and excluded from changes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                    }
                }
                if (showArchive) {
                    itemsIndexed(timeline.unverified, key = { _, row -> "archive-" + row.date }) { _, row ->
                        DetailLine(format.date(row.date), format.money(row.netWorth))
                        OriginalAmount(row, format)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SavedTotal(
    row: NetWorthSnapshot,
    prior: NetWorthSnapshot?,
    monthly: Boolean,
    format: HistoryFormat,
    expanded: Boolean,
    toggle: () -> Unit,
) {
    val change = prior?.let { historyDifference(row.netWorth, it.netWorth) }
    val source = if (row.captureSource == NetWorthHistoryPolicy.RECOVERED) "Dated backup" else "Ledger"
    val date = format.date(row.date)
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = if (expanded) "Hide breakdown" else "Show breakdown",
        onClick = toggle).padding(vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(0.95f)) {
                Text(if (monthly) format.month(row.date) else date, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold)
                Text(when {
                    monthly -> "As of $date"
                    prior == null -> "First saved total"
                    else -> "Since ${format.date(prior.date)}"
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1.15f), horizontalAlignment = Alignment.End) {
                Amount(format.money(row.netWorth), 16, MaterialTheme.colorScheme.onSurface)
                if (change != null && !format.hidden) {
                    Amount(if (change == 0.0) "No change" else format.change(change), 13, format.tint(change))
                }
            }
            ExpandIcon(expanded)
        }
        if (expanded) {
            Spacer(Modifier.height(12.dp))
            DetailLine("Assets", format.money(row.totalAssets))
            DetailLine("Debts", format.money(row.totalLiabilities))
            if (prior != null && !format.hidden) {
                val assets = historyDifference(row.totalAssets, prior.totalAssets)
                val debts = historyDifference(row.totalLiabilities, prior.totalLiabilities)
                Text("Change since ${format.date(prior.date)}", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                DetailLine("Assets", format.change(assets))
                DetailLine("Debts", format.change(debts))
                DetailLine("Net worth", format.change(requireNotNull(change)), format.tint(change))
            }
            Text("Source: $source", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            OriginalAmount(row, format)
        }
    }
}

@Composable
private fun OriginalAmount(row: NetWorthSnapshot, format: HistoryFormat) {
    if (row.originalSnapshotJson.isBlank()) return
    val original = remember(row.originalSnapshotJson) {
        runCatching { Json.decodeFromString<NetWorthSnapshot>(row.originalSnapshotJson) }.getOrNull()
    }
    Text(original?.let { "Unverified original: ${format.money(it.netWorth)}" } ?: "Original record preserved",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Disclosure(label: String, expanded: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        ExpandIcon(expanded)
    }
}

@Composable
private fun ExpandIcon(expanded: Boolean) {
    Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
        contentDescription = if (expanded) "Collapse" else "Expand",
        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
}

@Composable
private fun DetailLine(label: String, amount: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, modifier = Modifier.weight(0.8f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Amount(amount, 15, color, modifier = Modifier.weight(1.2f))
    }
}

@Composable
private fun Amount(
    value: String,
    size: Int,
    color: Color,
    modifier: Modifier = Modifier.fillMaxWidth(),
    align: TextAlign = TextAlign.End,
) {
    Text(value, modifier = modifier, color = color, fontWeight = FontWeight.Bold,
        style = if (size > 20) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.bodyMedium,
        autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = size.sp),
        maxLines = 1, textAlign = align)
}

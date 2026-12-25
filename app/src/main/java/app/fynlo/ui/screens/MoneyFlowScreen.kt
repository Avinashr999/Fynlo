package app.fynlo.ui.screens

import android.content.Intent
import app.fynlo.logic.MoneyFlowReport
import app.fynlo.logic.FlowEntry
import app.fynlo.logic.FlowType
import app.fynlo.logic.CashDirection
import app.fynlo.logic.cashTotal
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import app.fynlo.logic.ExportUtility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fynlo.FinanceViewModel
import app.fynlo.logic.CurrencyFormatter
import java.util.Locale
import app.fynlo.ui.theme.*

@Composable
fun MoneyFlowScreen(viewModel: FinanceViewModel) {
    val privacy by viewModel.isPrivacyMode.collectAsState()
    if (privacy) {
        Text("Turn off privacy mode to view or export cash movements.", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val transactions by viewModel.transactions.collectAsState()
    val borrowers    by viewModel.borrowers.collectAsState()
    val debts        by viewModel.debts.collectAsState()
    val accounts     by viewModel.accounts.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val locale       = LocalLocale.current.platformLocale
    val context      = LocalContext.current
    var showExportMenu by remember { mutableStateOf(false) }

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("All", "Income", "Expense", "Transfer", "Lending", "Debt", "Investment", "Corrections", "Review")
    val payments by viewModel.payments.collectAsState()
    val debtPayments by viewModel.debtPayments.collectAsState()
    val report = remember(transactions, accounts, borrowers, debts, payments, debtPayments) {
        MoneyFlowReport.build(transactions, accounts, borrowers, debts, payments, debtPayments)
    }
    val allFlows = report.entries

    val filteredFlows = remember(allFlows, selectedTab) {
        when (selectedTab) {
            1 -> allFlows.filter { it.flowType == FlowType.INCOME }
            2 -> allFlows.filter { it.flowType == FlowType.EXPENSE }
            3 -> allFlows.filter { it.flowType == FlowType.TRANSFER }
            4 -> allFlows.filter { it.flowType == FlowType.LENDING || it.flowType == FlowType.LOAN_RECEIPT }
            5 -> allFlows.filter { it.flowType == FlowType.DEBT_RECEIVED || it.flowType == FlowType.DEBT_REPAY }
            6 -> allFlows.filter { it.flowType == FlowType.INVESTMENT || it.flowType == FlowType.WITHDRAWAL }
            7 -> allFlows.filter { it.flowType == FlowType.CORRECTION }
            8 -> allFlows.filter { it.review.isNotBlank() }
            else -> allFlows
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text("Recorded cash movements · All time", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        // C15e (3.2.34) fix — was `Column(Modifier.fillMaxSize()...)` which
        // gobbled all remaining vertical space in the outer Column and left
        // the LazyColumn below it with zero height (rendered nothing). The
        // export-button row only needs `fillMaxWidth` and its intrinsic height.
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
                Box {
                    Button(onClick = { showExportMenu = true }, shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Export")
                    }
                    // C21 Stage 1 — standardized filename pattern + identity
                    // params threaded through to PDF generator.
                    val projectName = currentProject?.name ?: "Personal"
                    val userEmail   = remember { app.fynlo.data.AuthManager().userEmail }
                    // C11 (3.2.40) — user's Date Format pref for the PDF.
                    val dateFormat by app.fynlo.data.UserPreferences.dateFormat(context)
                        .collectAsState(initial = app.fynlo.logic.DateUtils.DEFAULT_COMPACT_PATTERN)
                    DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Export as CSV") },
                            leadingIcon = { Icon(Icons.Default.TableChart, null) },
                            onClick = {
                                showExportMenu = false
                                val csv  = ExportUtility.generateMoneyFlowCSV(report, currencyCode)
                                val file = ExportUtility.exportCacheFile(context, ExportUtility.filename("MoneyFlow", projectName, "csv"))
                                file.writeText(csv)
                                val uri  = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                    type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }, "Share Money Flow CSV"))
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Export as PDF") },
                            leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) },
                            onClick = {
                                showExportMenu = false
                                val file = ExportUtility.exportCacheFile(context, ExportUtility.filename("MoneyFlow", projectName, "pdf"))
                                file.outputStream().use {
                                    ExportUtility.generateMoneyFlowPDF(
                                        it, report,
                                        currencyCode = currencyCode,
                                        projectName  = projectName,
                                        userEmail    = userEmail,
                                        periodLabel  = "All time",
                                        dateFormat   = dateFormat,
                                    )
                                }
                                val uri  = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                    type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }, "Share Money Flow PDF"))
                            }
                        )
                    }
                }
            }
        }

        val inflowByCat = remember(allFlows) {
            allFlows
                .filter { it.flowType.direction == CashDirection.IN }
                .groupBy { it.from.ifBlank { "Other" } }
                .mapValues { it.value.cashTotal() }
                .entries.sortedByDescending { it.value }
        }
        val outflowByCat = remember(allFlows) {
            allFlows
                .filter { it.flowType.direction == CashDirection.OUT }
                .groupBy { it.to.ifBlank { "Other" } }
                .mapValues { it.value.cashTotal() }
                .entries.sortedByDescending { it.value }
        }
        fun topNWithOther(list: List<Map.Entry<String, Double>>, n: Int): List<Pair<String, Double>> {
            if (list.size <= n) return list.map { it.key to it.value }
            val top    = list.take(n).map { it.key to it.value }
            val rest   = list.drop(n).sumOf { it.value }
            return if (rest > 0) top + ("Other" to rest) else top
        }
        val inflowBars  = topNWithOther(inflowByCat,  5)
        val outflowBars = topNWithOther(outflowByCat, 5)

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            // C15e visualization sits at the top so the user gets the "where
            // money flows" answer in the first screenful. Hidden when both
            // sides are empty (fresh install).
            if (inflowBars.isNotEmpty() || outflowBars.isNotEmpty()) {
                item {
                    MoneyFlowVisualization(
                        inflows      = inflowBars,
                        outflows     = outflowBars,
                        currencyCode = currencyCode,
                        locale       = locale,
                    )
                }
            }

            item {
                Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
                    DetailHeading("Account flows")
                Spacer(Modifier.height(8.dp))
                report.accounts.forEachIndexed { index, (name, incoming, outgoing) ->
                    if (index > 0) {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
                    }
                    AccountFlowCard(name, incoming, outgoing, currencyCode, locale)
                }
                }
            }

            item {
                val totalIn = report.totalIn
                val totalOut = report.totalOut
                val lentOut = report.lentOut

                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Flow Summary", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    HorizontalDivider()
                    FlowSummaryRow("Total Inflow",   CurrencyFormatter.exact(totalIn, currencyCode, locale),  Emerald500)
                    FlowSummaryRow("Total Outflow",  CurrencyFormatter.exact(totalOut, currencyCode, locale), SemanticRed)
                    FlowSummaryRow("Of which lent",       CurrencyFormatter.exact(lentOut, currencyCode, locale),  SemanticAmber)
                    HorizontalDivider()
                    FlowSummaryRow("Net Flow",
                        if (report.net < 0) CurrencyFormatter.negativeExact(report.net, currencyCode, locale)
                        else CurrencyFormatter.exact(report.net, currencyCode, locale),
                        if (totalIn >= totalOut) Emerald500 else SemanticRed,
                        bold = true)
                    Text("Transfers appear in both accounts. Transfers and balance corrections are excluded from cash totals.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }

            item {
                Text("Transaction Flows", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(Modifier.height(6.dp))
                androidx.compose.foundation.lazy.LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(tabs.size, key = { it }) { i ->
                        TemplatePill(
                            text = tabs[i],
                            selected = selectedTab == i,
                            onClick = { selectedTab = i },
                        )
                    }
                }
            }

            val showHistory = (selectedTab == 0 || selectedTab == 8) && report.unlinked.isNotEmpty()
            if (showHistory) {
                item {
                    Text("Unlinked history · excluded from cash totals", style = MaterialTheme.typography.titleSmall)
                }
                items(report.unlinked) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (filteredFlows.isEmpty() && !showHistory) {
                // C19 (3.2.43) — was plain "No flows found" text; promoted
                // to a proper icon + body + filter-aware copy. Icon stays
                // Swap-horizontal to match the Money Flow tile.
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.SwapHoriz,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.outlineVariant
                            )
                            Text(
                                when (selectedTab) { 0 -> "No flows yet"; 8 -> "No links need review"; else -> "No entries in ${tabs[selectedTab]}" },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                if (selectedTab == 0) "Log a transaction to see it appear here."
                                else "Switch to All to see other flow types.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                            if (selectedTab != 0) {
                                OutlinedButton(onClick = { selectedTab = 0 }) {
                                    Text("Show all flows")
                                }
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(
                    filteredFlows,
                    key = { index, flow -> "flow_${index}_${flow.date}_${flow.flowType}_${flow.label}_${flow.amount}" },
                ) { index, flow ->
                    FlowEntryCard(flow, currencyCode, locale)
                }
            }

            item { Spacer(Modifier.height(48.dp)) }
        }
    }
}

@Composable
private fun AccountFlowCard(name: String, inflow: Double, outflow: Double, currencyCode: String, locale: Locale) {
    val net = inflow - outflow
    Row(Modifier.padding(vertical = 12.dp).fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Net: ${if (net < 0) CurrencyFormatter.negativeExact(net, currencyCode, locale) else CurrencyFormatter.exact(net, currencyCode, locale)}",
                style = MaterialTheme.typography.labelSmall,
                color = if (net >= 0) Emerald500 else SemanticRed)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text("In ${CurrencyFormatter.exact(inflow, currencyCode, locale)}", fontSize = 11.sp, color = Emerald500)
            Text("Out ${CurrencyFormatter.exact(outflow, currencyCode, locale)}", fontSize = 11.sp, color = SemanticRed)
        }
    }
}

@Composable
private fun FlowEntryCard(flow: FlowEntry, currencyCode: String, locale: Locale) {
    val (arrowColor, icon) = when (flow.flowType) {
        FlowType.CORRECTION    -> Pair(Carbon500, Icons.Default.Edit)
        FlowType.LOAN_RECEIPT, FlowType.WITHDRAWAL,
        FlowType.INCOME        -> Pair(Emerald500, Icons.Default.ArrowDownward)
        FlowType.EXPENSE       -> Pair(SemanticRed, Icons.Default.ArrowUpward)
        FlowType.TRANSFER      -> Pair(SemanticBlue, Icons.AutoMirrored.Filled.ArrowForward)
        FlowType.LENDING       -> Pair(SemanticAmber, Icons.Default.Person)
        FlowType.DEBT_RECEIVED -> Pair(Carbon500, Icons.Default.CreditCard)
        FlowType.DEBT_REPAY    -> Pair(SemanticRed, Icons.Default.CreditCard)
        FlowType.INVESTMENT    -> Pair(SemanticTeal, Icons.AutoMirrored.Filled.TrendingUp)
    }

    Row(Modifier.fillMaxWidth().detailTile().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(Modifier.size(36.dp), RoundedCornerShape(8.dp), color = arrowColor.copy(0.15f)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(18.dp), tint = arrowColor)
            }
        }
        Spacer(Modifier.width(10.dp))

        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(flow.from, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(flow.to, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = arrowColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, false))
            }
            Text(flow.label, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            if (flow.review.isNotBlank()) {
                Text("Review · " + flow.review, style = MaterialTheme.typography.labelSmall, color = SemanticAmber)
            }
            if (flow.flowType == FlowType.CORRECTION) {
                Text("Balance correction · excluded", style = MaterialTheme.typography.labelSmall)
            }
            Text(flow.date, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outlineVariant)
        }

        Spacer(Modifier.width(8.dp))

        Text(CurrencyFormatter.exact(flow.amount, currencyCode, locale),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = arrowColor)
    }
}

@Composable
private fun FlowSummaryRow(label: String, value: String, color: Color, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(label, style = if (bold) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
            else MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = if (bold) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
            else MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = color)
    }
}

/**
 * C15e (3.2.33) — Category-grouped flow visualization. Two parallel
 * horizontal-bar mini-charts side by side: inflows (green, left) and
 * outflows (red, right). Each side independently scaled — the longest
 * bar in each column hits ~100% width, others scale proportionally.
 *
 * Lifetime totals — no date filter (matches the rest of the screen).
 * The bottom Flow Summary block already shows Total Inflow / Outflow,
 * so this viz adds the per-category breakdown without duplicating
 * scalar totals.
 */
@Composable
private fun MoneyFlowVisualization(
    inflows: List<Pair<String, Double>>,
    outflows: List<Pair<String, Double>>,
    currencyCode: String,
    locale: Locale,
) {
    val maxIn  = inflows.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1.0
    val maxOut = outflows.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1.0
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "Where Money Flows",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Inflows column
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Inflows",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Emerald500
                )
                if (inflows.isEmpty()) {
                    Text(
                        "No inflows recorded yet.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    inflows.forEach { (label, amount) ->
                        CategoryBar(
                            label  = label,
                            amount = amount,
                            fraction = (amount / maxIn).toFloat().coerceIn(0f, 1f),
                            color  = Emerald500,
                            currencyCode = currencyCode,
                            locale = locale,
                        )
                    }
                }
            }
            // Outflows column
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Outflows",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = SemanticRed
                )
                if (outflows.isEmpty()) {
                    Text(
                        "No outflows recorded yet.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    outflows.forEach { (label, amount) ->
                        CategoryBar(
                            label  = label,
                            amount = amount,
                            fraction = (amount / maxOut).toFloat().coerceIn(0f, 1f),
                            color  = SemanticRed,
                            currencyCode = currencyCode,
                            locale = locale,
                        )
                    }
                }
            }
        }
    }
}

/**
 * One row of the category-grouped visualization: category name + amount
 * caption above, proportional-width bar below. Bar always renders at
 * least 4-dp wide so a near-zero category is still visible (otherwise
 * it disappears entirely and the label looks orphaned).
 */
@Composable
private fun CategoryBar(
    label: String,
    amount: Double,
    fraction: Float,
    color: Color,
    currencyCode: String,
    locale: Locale,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, false)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                CurrencyFormatter.listRow(amount, currencyCode, locale),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = color,
                maxLines = 1
            )
        }
        Box(
            Modifier.fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(color.copy(alpha = 0.15f))
        ) {
            Box(
                Modifier.fillMaxWidth(fraction.coerceAtLeast(0.04f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(color)
            )
        }
    }
}

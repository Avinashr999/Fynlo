package app.fynlo.ui.screens

import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import app.fynlo.ui.components.LightGroup
import app.fynlo.ui.components.LightPair
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.*
import app.fynlo.data.model.Account
import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Investment
import app.fynlo.data.model.Transaction
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.DateUtils
import app.fynlo.logic.MoneyTrail
import app.fynlo.ui.components.AddInvestmentDialog
import app.fynlo.ui.components.FormDialog
import app.fynlo.ui.components.ProofAttachmentSection

import app.fynlo.ui.components.saveHolding
import java.util.Locale
import java.util.*
import app.fynlo.ui.theme.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestmentScreen(viewModel: FinanceViewModel, onOpenDebt: (String) -> Unit) {
    val investments    by viewModel.investments.collectAsState()
    val summary        by viewModel.financialSummary.collectAsState()
    val isPrivacy      by viewModel.isPrivacyMode.collectAsState()
    val accounts       by viewModel.accounts.collectAsState()
    val debtPayments by viewModel.debtPayments.collectAsState()
    val debts          by viewModel.debts.collectAsState()
    val transactions   by viewModel.transactions.collectAsState()
    val proofAttachments by viewModel.proofAttachments.collectAsState()
    val syncStatus     by viewModel.syncStatus.collectAsState()
    val haptic = LocalHapticFeedback.current
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode   = currentProject?.currency ?: "INR"
    val currencySymbol = app.fynlo.logic.CurrencyUtils.symbolFor(currencyCode)

    var editingInvest  by remember { mutableStateOf<Investment?>(null) }
    var updatingInvest by remember { mutableStateOf<Investment?>(null) }

    var deletingInvest  by remember { mutableStateOf<Investment?>(null) }
    var withdrawingInvest by remember(currentProject?.id) { mutableStateOf<Investment?>(null) }
    var viewingHistory by remember { mutableStateOf<Investment?>(null) }
    val project by viewModel.currentProjectId.collectAsState()
    var funding by remember(project) { mutableStateOf(false) }
    var routing by remember(project) { mutableStateOf<Investment?>(null) }
    var archive by rememberSaveable(project) { mutableStateOf(false) }
    var query by remember(archive) { mutableStateOf("") }
    val active = investments.filterNot { it.archived }
    var profitSource by remember(project) { mutableStateOf<Investment?>(null) }
    profitSource?.let { source ->
        val lines = active.filter { it.groupId == source.groupId }
        var label by remember(source.id) { mutableStateOf("${source.name.trim()} Profit") }
        val available = label.isNotBlank() && accounts.none { it.name.trim().equals(label.trim(), true) }
        AlertDialog(
            onDismissRequest = { profitSource = null },
            title = { Text("Move to profit account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("The business still holds this profit. Its value will move from Investments to Accounts. Income and net worth stay unchanged.")
                    if (!isPrivacy) Text(CurrencyFormatter.exact(lines.sumOf { it.currentVal }, currencyCode),
                        style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(label, { label = it.take(100) }, label = { Text("New account name") },
                        singleLine = true, isError = !available,
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    if (!available) Text("Choose a new account name.")
                    Text("Funding and withdrawals stay in the investment archive. Record only future gains as income.")
                }
            },
            confirmButton = {
                TextButton(enabled = available && source in lines && lines.all { it.onlyProfitLeft }, onClick = {
                    val name = label.trim()
                    viewModel.bookRepairDelegate.preview("Move ${source.name} to $name") {
                        previewBusinessProfit(lines, name)
                    }
                    profitSource = null
                }) { Text("Preview impact") }
            },
            dismissButton = { TextButton({ profitSource = null }) { Text("Cancel") } }
        )
    }
    var selectedType by rememberSaveable(project, archive) { mutableStateOf<String?>(null) }
    fun closeType() { selectedType = null; query = "" }
    androidx.activity.compose.BackHandler(selectedType != null) { closeType() }
    val inGroup = selectedType != null
    val byType = investmentHeadings(investments.filter { it.archived == archive }).groupBy { heading ->
        heading.entries.map { it.type.trim().ifBlank { "Other" } }.distinct().singleOrNull() ?: "Mixed holdings"
    }
    val visibleInvestments = (if (!inGroup) investments else byType[selectedType.orEmpty()].orEmpty().flatMap { it.entries })
        .filter { it.archived == archive && (isPrivacy || query.isBlank() ||
        it.name.contains(query, true) || transactions.any { t -> t.isReturnFor(it) &&
            listOf(t.desc, t.id, t.toAcct, t.date, t.amount.toString(), t.notes).any { text -> text.contains(query, true) } }) }
    val groups = remember(visibleInvestments) {
        investmentHeadings(visibleInvestments).groupBy { heading ->
            heading.entries.map { it.type.trim().ifBlank { "Other" } }.distinct().singleOrNull() ?: "Mixed holdings"
        }
    }
    var collapsed by remember(project, archive) { mutableStateOf(emptySet<String>()) }
    var expandedHolding by rememberSaveable(project, archive) { mutableStateOf<String?>(null) }
    if (funding) FundingDialog(viewModel, project.ifBlank { "personal" }, accounts, debts, investments, transactions, currencyCode) { funding = false }
    routing?.let { RepaymentRouteDialog(viewModel, it, transactions, currencyCode) { routing = null } }
    val controls: @Composable () -> Unit = {
        if (inGroup) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { closeType() }) { Icon(Icons.Default.ChevronLeft, "Back to portfolio") }
            Text(selectedType.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (!isPrivacy) Text(CurrencyFormatter.exact(byType[selectedType.orEmpty()].orEmpty().sumOf { it.value }, currencyCode),
                style = MaterialTheme.typography.titleMedium)
        } else app.fynlo.ui.components.LoanFilterTabs(
            options = listOf("Active", "Archived (" + (investments.size - active.size) + ")"),
            selectedIndex = if (archive) 1 else 0, onSelected = { archive = it == 1 },
        )
        if (!inGroup && !archive) Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {
                editingInvest = Investment(id = "", name = "", type = "", invested = 0.0, currentVal = 0.0, date = "", notes = "", projectId = "")
            }, shape = RoundedCornerShape(16.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text("+ Add investment")
            }
            TextButton({ funding = true }) { Text("Split funding") }
        }
        if ((inGroup || (archive && investments.any { it.archived })) && !isPrivacy) OutlinedTextField(query, { query = it }, label = { Text(if (archive) "Search holdings or return receipts" else "Search holdings") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            colors = app.fynlo.ui.components.lightFieldColors(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
    }
    val localDataReady by viewModel.localDataReady.collectAsState()
    val isInitialLoading = !localDataReady &&
        visibleInvestments.isEmpty()

    // ── Edit dialog ────────────────────────────────────────────────────────────
    if (editingInvest != null) {
        AddInvestmentDialog(
            accounts = accounts,
            onSplit = { editingInvest = null; funding = true },
            debts    = debts,
            currencyCode = currencyCode,
            onDismiss = { editingInvest = null },
            onConfirm = { request, completed ->
                viewModel.saveHolding(request, !editingInvest?.id.isNullOrBlank(), completed)
            },
            initialInvestment = editingInvest
        )
    }

    // ── Update value dialog ────────────────────────────────────────────────────
    updatingInvest?.let { invest ->
        UpdateInvestmentValueDialog(
            investment = invest,
            currencySymbol = currencySymbol,
            currencyCode = currencyCode,
            onDismiss  = { updatingInvest = null },
            onConfirm  = { newVal, date, notes, completed ->
                viewModel.addValuation(
                    app.fynlo.data.model.InvestmentValuation(
                        id = app.fynlo.logic.Ids.newId(),
                        investmentId = invest.id,
                        date = DateUtils.parseInput(date),
                        value = newVal,
                        notes = notes
                    ), completed
                )
            }
        )
    }


    withdrawingInvest?.let { inv ->
        ReturnDialog(viewModel, inv, accounts, transactions, currencyCode) { withdrawingInvest = null }
    }

    deletingInvest?.let { inv ->
        val fundingAccount = transactions.singleOrNull {
            it.ref == inv.id && it.category == "Investment" && it.type == "Expense"
        }?.fromAcct?.takeIf { it.isNotBlank() }
        val canRestore = inv.sourceType == "existing_debt" && fundingAccount != null && inv.withdrawn == 0.0
        val deleteMode = if (canRestore) "account" else inv.sourceType
        val restoreTo = fundingAccount ?: inv.fundingSource
        var deleteInProgress by remember(inv.id) { mutableStateOf(false) }
        FormDialog(
            title = "Delete mistaken entry",
            subtitle = "Choose how the ledger should reverse this record",
            onDismiss = { deletingInvest = null },
        ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "${inv.name}  •  ${CurrencyFormatter.detail(inv.invested, currencyCode)}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    when (deleteMode) {
                        "account"  -> Text(
                            "This was funded from $restoreTo. Do you want to restore ${CurrencyFormatter.detail(inv.invested, currencyCode)} back to that account?",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        "new_loan" -> Text(
                            "This investment has a linked loan (${inv.fundingSource}). Do you want to delete the loan record too?",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        else -> Text(
                            "This will permanently remove the investment record.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // Action buttons inside text area to avoid overlap
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (deleteMode) {
                            "account" -> Button(
                                onClick = {
                                    if (!deleteInProgress) {
                                        deleteInProgress = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        viewModel.deleteInvestmentAndReverseAccount(inv)
                                        deletingInvest = null
                                    }
                                },
                                enabled = !deleteInProgress,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Delete + Restore ${CurrencyFormatter.detail(inv.invested, currencyCode)} to ${restoreTo.take(14)}")
                            }
                            "new_loan" -> Button(
                                onClick = {
                                    if (!deleteInProgress) {
                                        deleteInProgress = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        viewModel.deleteInvestmentAndLinkedLoan(inv)
                                        deletingInvest = null
                                    }
                                },
                                enabled = !deleteInProgress,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            ) {
                                Text("Delete Investment + Loan")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (!deleteInProgress) {
                                    deleteInProgress = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    viewModel.deleteInvestment(inv)
                                    deletingInvest = null
                                }
                            },
                            enabled = !deleteInProgress,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Delete Record Only")
                        }
                        TextButton(
                            onClick = { deletingInvest = null },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel")
                        }
                    }
                }
        }
    }

    viewingHistory?.let { invest ->
        ValuationHistoryDialog(
            investment = invest,
            currencyCode = currencyCode,
            valuations = viewModel.getValuationsForInvestment(invest.id).collectAsState(initial = emptyList()).value,
            update = if (isPrivacy || invest.archived) null else ({ viewingHistory = null; updatingInvest = invest }),
            onDismiss = { viewingHistory = null }
        )
    }

    // C14 (3.2.24) — Home archetype migration: portfolio-level metrics
    // computed once so the hero block + allocation bar can render them
    // without re-walking the list. Use the original capital for lifetime returns.
    val portfolioValue   = active.sumOf { it.currentVal }
    val netInvested      = active.sumOf { it.invested }
    val portfolioGrowth  = active.sumOf { it.totalGain }
    val growthPct        = if (netInvested > 0) (portfolioGrowth / netInvested) * 100 else 0.0
    val isPortfolioUp    = portfolioGrowth >= 0
    // Allocation by type (Stocks / Gold / FD / etc.) for the stacked bar.
    val allocation = active
        .groupBy { it.type.ifBlank { "Other" } }
        .mapValues { e -> e.value.sumOf { it.currentVal } }
        .entries.sortedByDescending { it.value }
    var showAllocation by rememberSaveable { mutableStateOf(false) }
    val locale = LocalLocale.current.platformLocale

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
        if (visibleInvestments.isEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                contentPadding = PaddingValues(bottom = FabBottomPadding)
            ) {
                item { controls() }
                    if (inGroup) {
                        item {
                            Text("No matching holdings", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
                            TextButton({ closeType() }) { Text("Back to portfolio") }
                        }
                    } else if (archive) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Default.History, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(if (query.isEmpty()) "No archived holdings" else "No matching holdings",
                                style = MaterialTheme.typography.titleLarge)
                            Text(if (query.isEmpty()) "When you close an investment, its history and receipts will stay here."
                                else "Try a different name or receipt.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton({ query = ""; archive = false }) { Text("View active holdings") }
                        }
                    }
                } else if (isInitialLoading) {
                    item {
                        PremiumSkeletonBlock(
                            modifier = Modifier.padding(top = 10.dp, bottom = 10.dp),
                            height = 150.dp,
                            radius = TemplateHeroRadius,
                        )
                    }
                    item {
                        Text(
                            "Loading holdings",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                        )
                    }
                    item {
                        PremiumSkeletonList(rows = 3)
                    }
                } else {
                    item {
                        EmptyInvestState(onAdd = { editingInvest = Investment(id = "", name = "", type = "", invested = 0.0, currentVal = 0.0, date = "", notes = "", projectId = "") })
                    }
                }
            }
        } else {
            app.fynlo.ui.components.PullRefresh(viewModel) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                contentPadding = PaddingValues(bottom = FabBottomPadding)
            ) {
                    if (!archive && !inGroup) item {
                    CompactPortfolioSummary(
                        portfolioValue = portfolioValue,
                        netInvested = netInvested,
                        portfolioGrowth = portfolioGrowth,
                        growthPct = growthPct,
                        holdings = active.distinctBy { it.groupId }.size,
                        cagr = summary.investmentCagr,
                        xirr = summary.investmentXirr,
                        currencyCode = currencyCode,
                        locale = locale,
                        isPrivacy = isPrivacy,
                        isPortfolioUp = isPortfolioUp,
                        modifier = Modifier.padding(top = 10.dp, bottom = 10.dp),
                    )
                }

            item { controls() }
            if (!archive && !inGroup && allocation.size >= 2 && portfolioValue > 0) {
                item {
                    TextButton(onClick = { showAllocation = !showAllocation }, modifier = Modifier.fillMaxWidth()) {
                        Text("By investment type", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        Icon(if (showAllocation) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                    }
                    if (showAllocation) Column(Modifier.padding(bottom = 12.dp)) {
                        allocation.forEach { (type, value) ->
                            val share = String.format(locale, "%.1f%%", value / portfolioValue * 100)
                            StatementLine(type, if (isPrivacy) "Hidden" else
                                "${CurrencyFormatter.exact(value, currencyCode, locale)} ($share)")
                        }
                    }
                }
            }

                groups.forEach { (type, holdings) ->
                        if (!inGroup) item(key = "type-$type") {
                            Surface(onClick = { selectedType = type; query = "" },
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(20.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(type, style = MaterialTheme.typography.titleMedium)
                                    Text(if (holdings.size == 1) "1 holding" else "${holdings.size} holdings",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                    if (!isPrivacy) Column(horizontalAlignment = Alignment.End) {
                                        val gain = holdings.sumOf { it.entries.sumOf { lot -> lot.totalGain } }
                                        Text(CurrencyFormatter.exact(holdings.sumOf { it.value }, currencyCode),
                                            style = MaterialTheme.typography.titleMedium)
                                        Text((if (gain > 0) "+" else "") + CurrencyFormatter.exact(gain, currencyCode),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (gain < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                                    }
                                    IconButton(onClick = { collapsed = if (type in collapsed) collapsed - type else collapsed + type }) {
                                        Icon(if (type in collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                            if (type in collapsed) "Show holdings" else "Hide holdings")
                                    }
                                    Icon(Icons.Default.ChevronRight, "Open $type")
                            }
                        }
                    }
                    if (inGroup || type !in collapsed) holdings.forEach { heading ->
                    val id = heading.key
                    val lots = heading.entries
                    val expanded = expandedHolding == id
                    if (lots.size > 1) item(key = "group-$id") {
                        Card(
                            onClick = { expandedHolding = if (expanded) null else id },
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(heading.name, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold)
                                    Text(if (isPrivacy) "••••" else CurrencyFormatter.exact(heading.value, currencyCode, locale),
                                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary)
                                    val action = if (expanded) "Hide" else "Show"
                                    Text("$action ${heading.details}",
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
                            }
                        }
                    }
                    if (lots.size == 1 || expanded) items(lots, key = { "investment-${it.id}" }) { invest ->
                        InvestmentCard(
                            onRoute = { routing = invest },
                            onProfit = if (invest.onlyProfitLeft && active.filter { it.groupId == invest.groupId }.all { it.onlyProfitLeft })
                                ({ profitSource = invest }) else null,
                            onArchive = {
                                viewModel.bookRepairDelegate.preview("Close and archive ${invest.name} · keep history") {
                                    previewArchive(invest)
                                }
                            },
                            invest   = invest,
                            currencyCode = currencyCode,
                            isPrivacy = isPrivacy,
                            onDelete    = { deletingInvest = invest },
                            onWithdraw  = { withdrawingInvest = invest },
                            onEdit   = { editingInvest = invest },
                            onUpdate = { updatingInvest = invest },
                            onViewHistory = { viewingHistory = invest },
                            proofAttachments = proofAttachments.filter { it.ownerType == "investment" && it.ownerId == invest.id },
                            onAddProof = { name, type, uri ->
                                viewModel.addProofAttachment("investment", invest.id, name, type, uri)
                            },
                            onDeleteProof = viewModel::deleteProofAttachment,
                            accounts = accounts,
                            debts = debts,
                            debtPayments = debtPayments,
                            onOpenDebt = onOpenDebt,
                            transactions = transactions,
                        )
                    }
                }
            }
            }
        }
        }
    }
    }
}

@Composable
private fun CompactPortfolioSummary(
    portfolioValue: Double,
    netInvested: Double,
    portfolioGrowth: Double,
    growthPct: Double,
    holdings: Int,
    cagr: Double,
    xirr: Double,
    currencyCode: String,
    locale: Locale,
    isPrivacy: Boolean,
    isPortfolioUp: Boolean,
    modifier: Modifier = Modifier,
) {
    val positiveColor = if (isPrivacy || portfolioGrowth == 0.0) MaterialTheme.colorScheme.onSurface else app.fynlo.ui.theme.LedgerIncome
    val negativeColor = MaterialTheme.colorScheme.error
    var showPerformance by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Portfolio", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(if (isPrivacy) "••••" else CurrencyFormatter.exact(portfolioValue, currencyCode, locale),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(app.fynlo.logic.pluralize(holdings, "holding"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!isPrivacy) Text("Invested " + CurrencyFormatter.exact(netInvested, currencyCode, locale),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (!isPrivacy) Text((if (portfolioGrowth > 0) "+" else "") +
                    CurrencyFormatter.exact(portfolioGrowth, currencyCode, locale) + "  " +
                    String.format(locale, "%.1f%%", growthPct), style = MaterialTheme.typography.titleSmall,
                    color = if (isPortfolioUp) positiveColor else negativeColor)
                if (!cagr.isNaN() || !xirr.isNaN()) IconButton(onClick = { showPerformance = !showPerformance }) {
                    Icon(if (showPerformance) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Performance details")
                }
            }
            val hasCagr = !cagr.isNaN()
            val hasXirr = !xirr.isNaN()
            if (showPerformance && (hasCagr || hasXirr)) {
                Text(
                    if (isPrivacy) "Performance hidden" else buildString {
                        if (hasCagr) append("CAGR ${app.fynlo.logic.CagrCalculator.format(cagr)}")
                        if (hasCagr && hasXirr) append("  |  ")
                        if (hasXirr) append("XIRR ${app.fynlo.logic.XirrCalculator.format(xirr)}")
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
@Composable
private fun PortfolioSummaryMetric(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                value,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
                color = valueColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PortfolioMiniMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = Color.White,
) {
    Box(modifier = modifier.heightIn(min = 36.dp)) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = valueColor,
            )
        }
    }
}

@Composable
fun InvestmentCard(
    invest: Investment,
    currencyCode: String = "INR",
    isPrivacy: Boolean = false,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
    onUpdate: () -> Unit,
    onViewHistory: () -> Unit,
    onWithdraw: () -> Unit = {},
    onRoute: () -> Unit = {},
    onArchive: () -> Unit = {},
    onProfit: (() -> Unit)? = null,
    proofAttachments: List<app.fynlo.data.model.ProofAttachment> = emptyList(),
    onAddProof: (String, String, String) -> Unit = { _, _, _ -> },
    onDeleteProof: (String) -> Unit = {},
    accounts: List<Account> = emptyList(),
    debts: List<Debt>,
    debtPayments: List<DebtPayment>,
    onOpenDebt: (String) -> Unit,
    transactions: List<Transaction> = emptyList(),
) {
    val growth = invest.totalGain
    val growthPercent = if (invest.invested > 0) (growth / invest.invested) * 100 else 0.0
    val isProfit = growth >= 0
    val fundingLabel = remember(invest.sourceType, invest.fundingSource) {
        investmentFundingLabel(invest)
    }
    val accountIdToName = remember(accounts) { accounts.associate { it.id to it.name } }
    val positiveColor = app.fynlo.ui.theme.LedgerIncome
    val negativeColor = MaterialTheme.colorScheme.error
    var menuOpen by remember { mutableStateOf(false) }
    var showReturnDetails by rememberSaveable(invest.id) { mutableStateOf(false) }
    val cagr = remember(invest) {
        app.fynlo.logic.CagrCalculator.calc(invest.invested, invest.currentVal, invest.date)
    }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Top) {
                Row(verticalAlignment = Alignment.Top, modifier = Modifier.weight(1f)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            invest.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                        )
                        Text(
                            "${invest.type.ifBlank { "Other" }} - Since ${DateUtils.formatToDisplay(invest.date)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = { showReturnDetails = !showReturnDetails }) {
                    Icon(if (showReturnDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Details for ${invest.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, Modifier.size(48.dp)) {
                        Icon(Icons.Default.MoreVert, "Actions for ${invest.name}", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (menuOpen) FormDialog("Holding actions", { menuOpen = false }, invest.name) {
                        LightGroup {
                            LightPair(invest.type, if (isPrivacy) "••••" else CurrencyFormatter.exact(invest.currentVal, currencyCode))
                        }
                        Spacer(Modifier.height(16.dp))
                        if (!invest.archived) DropdownMenuItem(text = { Text("Update value") }, onClick = { menuOpen = false; onUpdate() })
                        if (onProfit != null) DropdownMenuItem(text = { Text("Move to profit account") },
                            onClick = { menuOpen = false; onProfit() })
                        if (invest.currentVal > 0) {
                            DropdownMenuItem(text = { Text("Withdraw") }, onClick = { menuOpen = false; onWithdraw() })
                        }
                        DropdownMenuItem(text = { Text("Details & proof") }, onClick = { menuOpen = false; showReturnDetails = !showReturnDetails })
                        DropdownMenuItem(text = { Text("Valuation History") }, onClick = { menuOpen = false; onViewHistory() })
                        if (transactions.any { it.isReturnFor(invest) && it.route() == null })
                            DropdownMenuItem(text = { Text("Link repayment") }, onClick = { menuOpen = false; onRoute() })
                        if (invest.canArchive)
                            DropdownMenuItem(text = { Text("Close and archive") }, onClick = { menuOpen = false; onArchive() })
                        if (!invest.archived) DropdownMenuItem(text = { Text("Edit") }, onClick = { menuOpen = false; onEdit() })
                        HorizontalDivider(Modifier.padding(vertical = 12.dp))
                        if (!invest.archived) DropdownMenuItem(text = { Text("Delete mistaken entry", color = MaterialTheme.colorScheme.error) }, onClick = { menuOpen = false; onDelete() })
                    }
                }
            }

            val gainLossText = if (isPrivacy) "Hidden" else
                (if (growth > 0) "+" else "") + CurrencyFormatter.exact(growth, currencyCode)
            val growthPctText = String.format(LocalLocale.current.platformLocale, "%.1f", growthPercent)
            if (invest.profitMoved > 0) StatementLine("Moved to profit account",
                if (isPrivacy) "Hidden" else CurrencyFormatter.exact(invest.profitMoved, currencyCode))
            StatementLine("Current value", if (isPrivacy) "Hidden" else CurrencyFormatter.exact(invest.currentVal, currencyCode))
            StatementLine("Invested", if (isPrivacy) "Hidden" else CurrencyFormatter.exact(invest.invested, currencyCode))
            StatementLine(if (isPrivacy) "Gain / loss" else "Gain / loss ($growthPctText%)", gainLossText,
                when {
                    isPrivacy || growth == 0.0 -> MaterialTheme.colorScheme.onSurface
                    isProfit -> positiveColor
                    else -> negativeColor
                })

            if (!isPrivacy && invest.archived && !showReturnDetails) {
                transactions.filter { it.isReturnFor(invest) }.forEach { receipt ->
                    StatementLine(receipt.date + " · " + receipt.toAcct, CurrencyFormatter.exact(receipt.amount, currencyCode))
                }
            }
            if (showReturnDetails) FormDialog("Holding", { showReturnDetails = false }, invest.type, footer = {
                if (!isPrivacy) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!invest.archived) Button({ showReturnDetails = false; onUpdate() }, Modifier.weight(1f)) { Text("Update value") }
                        if (invest.currentVal > 0) FilledTonalButton({ showReturnDetails = false; onWithdraw() }, Modifier.weight(1f)) { Text("Withdraw") }
                    }
                }
            }) {
                Text(invest.name, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                Column(Modifier.fillMaxWidth().detailTile().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Current value", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    DetailAmount(if (isPrivacy) "Hidden" else CurrencyFormatter.exact(invest.currentVal, currencyCode))
                    if (!isPrivacy) Text("Return  $growthPctText%", style = MaterialTheme.typography.titleMedium,
                        color = if (isProfit) positiveColor else negativeColor)
                    StatementLine("Invested", if (isPrivacy) "Hidden" else CurrencyFormatter.exact(invest.invested, currencyCode))
                    StatementLine(if (isPrivacy) "Gain / loss" else "Gain / loss ($growthPctText%)", gainLossText,
                        if (isPrivacy || growth == 0.0) MaterialTheme.colorScheme.onSurface else if (isProfit) positiveColor else negativeColor)
                    StatementLine("Investment date", DateUtils.formatToDisplay(invest.date))
                    val heldDays = runCatching { java.time.temporal.ChronoUnit.DAYS.between(
                        java.time.LocalDate.parse(invest.date), java.time.LocalDate.now()) }.getOrNull()
                    if (heldDays != null && heldDays >= 0) StatementLine("Holding period", app.fynlo.logic.pluralize(heldDays.toInt(), "day"))
                }
                if (!isPrivacy) {
                    TextButton({ showReturnDetails = false; onViewHistory() }) { Text("Valuation history") }
                }
            if (!isPrivacy) {
                transactions.filter { it.isReturnFor(invest) }.forEach { receipt ->
                    Text("Return · ${receipt.date} · ${receipt.toAcct} · ${CurrencyFormatter.exact(receipt.amount, currencyCode)} #${receipt.id.takeLast(6)}",
                        style = MaterialTheme.typography.bodySmall)
                    receipt.route()?.let { link ->
                        val payment = transactions.singleOrNull { it.id == link.first() && it.isRepaymentFor(invest.projectId) }
                        val transfer = transactions.singleOrNull { it.id == link.getOrNull(1) }
                        Text(if (payment == null) "Linked repayment unavailable" else
                            "${payment.date} · ${payment.fromAcct} · ${payment.desc} · ${CurrencyFormatter.exact(payment.amount, currencyCode)}" +
                                when {
                                    link.last() == "other" -> " · Paid from another source"
                                    link.getOrNull(1).isNullOrBlank() -> " · Same account"
                                    transfer == null -> " · Check transfer"
                                    else -> " · Transfer ${transfer.date} #${transfer.id.takeLast(6)}"
                                }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            run {
                val today = java.time.LocalDate.now().toString()
                val moneyTrail = remember(invest, debts, transactions, accountIdToName, debtPayments, today) {
                    MoneyTrail.investment(invest, debts, transactions, accountIdToName, debtPayments, today)
                }
                Spacer(Modifier.height(8.dp))
                if (!isPrivacy) LightGroup { LightPair("Funding source", moneyTrail.fundedFrom.ifBlank { fundingLabel }) }
                if (!isPrivacy && invest.sourceType in setOf("existing_debt", "new_loan")) {
                    val debt = moneyTrail.fundingDebt
                    Spacer(Modifier.height(2.dp))
                    val status = when {
                        debt == null -> "Check the funding link. The exact debt could not be identified."
                        debt.cleared -> if (invest.currentVal > 0) "Funding debt cleared. Investment still held." else "Funding debt cleared."
                        debt.principalRepaid -> "Funding principal repaid"
                        else -> "Principal remaining " + CurrencyFormatter.exact(debt.balance.principalOutstanding, currencyCode)
                    }
                    Text(status, style = MaterialTheme.typography.labelMedium)
                    if (debt != null) {
                        if (!debt.cleared) {
                            Text(
                                "Interest still recorded in Fynlo " + CurrencyFormatter.exact(debt.balance.interestDue, currencyCode),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { onOpenDebt(debt.id) }) { Text("View funding debt") }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val fullYear = runCatching { !java.time.LocalDate.parse(invest.date).plusYears(1).isAfter(java.time.LocalDate.now()) }.getOrDefault(false)
                    if (!cagr.isNaN() && fullYear && invest.withdrawn == 0.0) {
                        Text(
                            if (isPrivacy) "CAGR hidden" else "CAGR ${app.fynlo.logic.CagrCalculator.format(cagr)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (cagr >= 0) positiveColor else negativeColor,
                        )
                    }
                    if (invest.withdrawn > 0) {
                        Text(
                            "Withdrawn: ${if (isPrivacy) "Hidden" else CurrencyFormatter.detail(invest.withdrawn, currencyCode)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (invest.notes.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Filled.Notes, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(6.dp))
                            Text(invest.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    ProofAttachmentSection(
                        title = "Investment proof",
                        attachments = proofAttachments,
                        onAddProof = onAddProof,
                        onDeleteProof = onDeleteProof,
                    )
                }
            }
            }
    }
}
}

private fun investmentTypeAccent(type: String): Color = when (type.lowercase(Locale.getDefault())) {
    "stocks" -> Emerald600
    "mutual funds" -> SemanticBlue
    "gold" -> SemanticAmber
    "fixed deposit" -> Carbon500
    "business" -> Color(0xFF7C3AED)
    "real estate" -> Color(0xFF0F766E)
    "crypto" -> Color(0xFFF97316)
    else -> Emerald500
}

private fun investmentFundingLabel(invest: Investment): String {
    val source = invest.fundingSource.trim()
    if (source.isBlank()) return ""
    val prefix = when (invest.sourceType) {
        "account" -> "Funded from"
        "existing_debt" -> "Funded by debt"
        "new_loan" -> "Funded by new loan"
        else -> "Funded from"
    }
    return "$prefix $source"
}

@Composable
private fun InvestmentMetauhip(text: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun InvestmentValueTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        modifier = modifier.heightIn(min = 68.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = androidx.compose.foundation.BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.26f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.ExtraBold),
                color = valueColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun InvestmentExpandableSection(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onToggle()
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
    ) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(10.dp))
                content()
            }
        }
    }
}

@Composable
fun EmptyInvestState(onAdd: () -> Unit = {}) {
    app.fynlo.ui.components.EmptyStateIllustration(
        type        = app.fynlo.ui.components.EmptyStateType.INVESTMENTS,
        onAction    = onAdd,
        actionLabel = "Add First Investment"
    )
}

@Composable
fun UpdateInvestmentValueDialog(
    investment: Investment,
    currencySymbol: String = "₹",
    currencyCode: String = "INR",
    onDismiss: () -> Unit,
    onConfirm: (Double, String, String, app.fynlo.delegate.EntryResult) -> Unit
) {
    val submission = remember(investment.id) { app.fynlo.ui.components.EntrySubmission() }
    var newValue by remember { mutableStateOf(investment.currentVal.toBigDecimal().stripTrailingZeros().toPlainString()) }
    var date by remember { mutableStateOf(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"))) }
    var notes by remember { mutableStateOf("") }

    val parsed   = newValue.toDoubleOrNull()
    val growth   = parsed?.let { it + investment.withdrawn - investment.invested }
    val locale   = LocalLocale.current.platformLocale

    // C22 dialog universalization (3.2.54) — migrated to canonical FormDialog.
    app.fynlo.ui.components.FormDialog(
        title = "Update value",
        saving = submission.saving,
        onDismiss = onDismiss,
        footer = {
            Column {
                submission.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                app.fynlo.ui.components.FormPrimaryButton(
                    text = if (submission.saving) "Saving…" else "Save valuation",
                    saving = submission.saving,
                    enabled = parsed != null,
                    onClick = { parsed?.let { value ->
                        submission.submit(onDismiss) { done -> onConfirm(value, date, notes, done) }
                    } },
                )
                app.fynlo.ui.components.DisabledButtonHint(
                    if (parsed == null) "Enter a valid market value to continue" else null
                )
            }
        },
    ) {
        Text(investment.name, style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.LightGroup {
            app.fynlo.ui.components.LightAmount(newValue, currencyCode, "New market value") {
                newValue = it.filter { ch -> ch.isDigit() || ch == '.' }
            }
            app.fynlo.ui.components.LightPair("Previous value", CurrencyFormatter.exact(investment.currentVal, currencyCode))
        }

        if (growth != null) {
            // C14 #7 (3.2.82) — celebration line: delta vs the PREVIOUS
            // valuation (not vs original invested). When the new value
            // grows vs last-known, surface a green "+₹X since last update"
            // line so the win moment is visible. Negative shows a muted
            // red. Zero hides the line.
            val prevVal = investment.currentVal
            val deltaSinceLast = parsed - prevVal
            if (kotlin.math.abs(deltaSinceLast) > 0.005 && newValue.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                val deltaStr = if (deltaSinceLast >= 0)
                    "+${CurrencyFormatter.detail(deltaSinceLast, currencyCode, locale)}"
                else
                    CurrencyFormatter.negative(deltaSinceLast, currencyCode, locale)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (deltaSinceLast >= 0) Emerald500.copy(alpha = 0.12f)
                            else SemanticRed.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "$deltaStr since last update",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (deltaSinceLast >= 0) LedgerIncome else MaterialTheme.colorScheme.error,
                            )
                            Text(
                                "Previously ${CurrencyFormatter.detail(prevVal, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val pct = if (investment.invested > 0) (growth / investment.invested) * 100 else 0.0
            val growthStr = if (growth >= 0) "+${CurrencyFormatter.detail(growth, currencyCode, locale)}"
                            else            CurrencyFormatter.negative(growth, currencyCode, locale)
            Text(
                "Total Growth: $growthStr (${String.format(locale, "%.1f", pct)}%)",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = if (growth >= 0) LedgerIncome else MaterialTheme.colorScheme.error
            )
        }

        Spacer(Modifier.height(20.dp))
        app.fynlo.ui.components.FormSectionLabel("Valuation date")
        Spacer(Modifier.height(6.dp))
        app.fynlo.ui.components.DatePickerField(value = date, onValueChange = { date = it }, label = "")

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Notes (optional)")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = notes, onValueChange = { notes = it },
            placeholder = { Text("Why did the value change?") },
            modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )
    }
}

@Composable
fun ValuationHistoryDialog(
    investment: Investment,
    currencyCode: String = "INR",
    valuations: List<app.fynlo.data.model.InvestmentValuation>,
    update: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    FormDialog(
        title = "Valuation history",
        subtitle = "Market value over time",
        footer = if (update == null) null else ({
            app.fynlo.ui.components.FormPrimaryButton("Update value", update)
        }),
        onDismiss = onDismiss,
    ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    investment.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(12.dp))

                Text("Current value", color = MaterialTheme.colorScheme.onSurfaceVariant)
                DetailAmount(CurrencyFormatter.exact(investment.currentVal, currencyCode))
                Spacer(Modifier.height(16.dp))
                if (valuations.isEmpty()) {
                    // C19 (3.2.43) — was "No records found" plain text; the
                    // audit called out Valuation History as having no
                    // illustration. AlertDialog body is space-constrained,
                    // so use a compact icon + 2-line body rather than the
                    // full shared EmptyState component.
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.History,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "No valuation history yet",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "Tap \"Update Value\" on the investment to start tracking how its value changes over time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                } else {
                    // C14 #9 (3.2.82) — line chart above the list. Sorted
                    // chronologically (oldest → newest); polyline through
                    // the value points with min/max labelled. Uses min-max
                    // normalisation against the visible value range so even
                    // small percentage changes are readable. Hidden when
                    // there are fewer than 2 points (a single dot isn't a
                    // chart).
                    val sorted = remember(valuations) { valuations.sortedBy { it.date } }
                    if (sorted.size >= 2) {
                        ValuationHistoryuhart(
                            valuations = sorted,
                            currencyCode = currencyCode,
                        )
                        Spacer(Modifier.height(12.dp))
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        val ordered = valuations.sortedByDescending { it.date }
                        ordered.forEachIndexed { index, v ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        DateUtils.formatToDisplay(v.date),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    val prior = ordered.getOrNull(index + 1)
                                    val delta = v.value - (prior?.value ?: v.value)
                                    Text(if (prior == null) "First recorded value" else "Change  " +
                                        (if (delta > 0) "+" else "") + CurrencyFormatter.exact(delta, currencyCode),
                                        color = if (delta < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.bodySmall)
                                    if (v.notes.isNotBlank()) {
                                        Text(v.notes, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text(
                                    CurrencyFormatter.detail(v.value, currencyCode),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        }
                    }
                }
            }
        }
}

/**
 * C14 #9 (3.2.82) — line chart for Valuation History.
 *
 * Renders a normalised polyline of valuation values over time using a
 * uompose `Canvas`. Min-max normalisation keeps small percentage changes
 * readable (a 2% gain over the full year would be invisible against a
 * y=0 baseline). Min / current / max value labels overlay the chart;
 * dates on the x-axis are derived from first + last valuations.
 *
 * Same chart shape used by NetWorthHistoryScreen / ProfitLossScreen —
 * the audit asked for "Report archetype within Invest" and this matches
 * the §9.14 line-chart pattern.
 */
@Composable
private fun ValuationHistoryuhart(
    valuations: List<app.fynlo.data.model.InvestmentValuation>,
    currencyCode: String,
) {
    val locale = LocalLocale.current.platformLocale
    val values = valuations.map { it.value }
    val minV = values.min()
    val maxV = values.max()
    val range = (maxV - minV).coerceAtLeast(1.0)  // avoid div?by-zero on flat history

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f))
            .padding(12.dp),
    ) {
        // Top row: min + current label
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(
                "Min: ${CurrencyFormatter.detail(minV, currencyCode, locale)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "Max: ${CurrencyFormatter.detail(maxV, currencyCode, locale)}",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(8.dp))

        val lineColor = MaterialTheme.colorScheme.primary
        val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        androidx.compose.foundation.Canvas(
            modifier = Modifier.fillMaxWidth().height(120.dp),
        ) {
            val n = values.size
            if (n < 2) return@Canvas
            val w = size.width
            val h = size.height
            val padding = 6f
            val plotW = w - padding * 2
            val plotH = h - padding * 2
            // 3-line subtle grid (top / mid / bottom)
            for (i in 0..2) {
                val y = padding + plotH * i / 2f
                drawLine(
                    color = gridColor,
                    start = androidx.compose.ui.geometry.Offset(padding, y),
                    end   = androidx.compose.ui.geometry.Offset(w - padding, y),
                    strokeWidth = 1f,
                )
            }
            // Polyline
            val points = values.mapIndexed { i, v ->
                val x = padding + plotW * (i / (n - 1).toFloat())
                val yNorm = ((v - minV) / range).toFloat()
                val y = padding + plotH * (1f - yNorm)
                androidx.compose.ui.geometry.Offset(x, y)
            }
            for (i in 1 until points.size) {
                drawLine(
                    color = lineColor,
                    start = points[i - 1],
                    end   = points[i],
                    strokeWidth = 4f,
                    cap   = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            // Endpoint dot at the latest value so the "now" position reads at a glance.
            drawCircle(
                color  = lineColor,
                radius = 5f,
                center = points.last(),
            )
        }

        Spacer(Modifier.height(6.dp))
        // x-axis date labels (first + last)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(
                DateUtils.formatToDisplay(valuations.first().date),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                DateUtils.formatToDisplay(valuations.last().date),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

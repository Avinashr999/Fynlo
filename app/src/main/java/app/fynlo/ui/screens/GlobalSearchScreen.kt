package app.fynlo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.UserPreferences
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.FuzzyMatch
import kotlinx.coroutines.launch
import app.fynlo.ui.theme.*

/**
 * C22 (3.2.58) — search-result envelope.
 * `score` is filled by the fuzzy-match pipeline and used to sort results
 * globally so a strong hit on a Transaction outranks a weak hit on a Loan.
 */
data class SearchResult(
    val id: String,         // borrower.id / debt.id / transaction.id / investment.id
    val title: String,
    val subtitle: String,
    val amount: Double,
    val type: String,       // "Loan", "Debt", "Transaction", "Investment"
    val icon: ImageVector,
    val color: Color,
    val score: Int = 0,     // higher = more relevant
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GlobalSearchScreen(
    viewModel: FinanceViewModel,
    onNavigateBack: () -> Unit = {},
    onNavigateToDebt: (String) -> Unit = {},
    onBookCheck: () -> Unit = {},
    onNavigateToCustomerDetail: (String) -> Unit = {}
) {
    val context      = LocalContext.current
    val scope        = rememberCoroutineScope()
    val borrowers    by viewModel.borrowers.collectAsState()
    val debts        by viewModel.debts.collectAsState()
    val payments     by viewModel.payments.collectAsState()
    val debtPayments by viewModel.debtPayments.collectAsState()
    val transactions by viewModel.transactions.collectAsState()
    val investments  by viewModel.investments.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val syncStatus by viewModel.syncStatus.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val focusManager = LocalFocusManager.current
    var selected by remember(currentProject?.id) { mutableStateOf<SearchResult?>(null) }
    selected?.let { result ->
        if (result.type == "Investment") {
            investments.find { it.id == result.id }?.let { holding ->
                val values by remember(holding.id) { viewModel.getValuationsForInvestment(holding.id) }
                    .collectAsState(initial = emptyList())
                ValuationHistoryDialog(holding, currencyCode, values) { selected = null }
            }
        } else {
            transactions.find { it.id == result.id }?.let { entry ->
                app.fynlo.ui.components.FormDialog("Entry details", { selected = null }, entry.date) {
                    Text(entry.desc.ifBlank { entry.category }, style = MaterialTheme.typography.titleMedium)
                    Text(CurrencyFormatter.exact(entry.amount, currencyCode, LocalLocale.current.platformLocale),
                        style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(vertical = 12.dp))
                    StatementLine("Type", entry.type)
                    StatementLine("Category", entry.category)
                    if (entry.fromAcct.isNotBlank()) StatementLine("From", entry.fromAcct)
                    if (entry.toAcct.isNotBlank()) StatementLine("To", entry.toAcct)
                    if (entry.notes.isNotBlank()) StatementLine("Notes", entry.notes)
                }
            }
        }
    }

    val recentSearches by UserPreferences.recentSearches(context).collectAsState(initial = emptyList())

    var query by remember { mutableStateOf("") }
    // C22 (3.2.58) — type filter chip. "All" = no narrowing. The active
    // value is kept locally (not persisted) so opening Search always lands
    // on the broad view; users can pick a bucket per session if they want.
    var typeFilter by remember { mutableStateOf("All") }
    val typeOptions = listOf("All", "Loans", "Debts", "Transactions", "Investments")

    val locale = LocalLocale.current.platformLocale
    // C22 (3.2.58) — record the query into the recents list after the user
    // stops typing for ~600ms. Avoids littering the list with every
    // intermediate prefix (e.g. "F", "Fo", "Foo", "Food").
    LaunchedEffect(query) {
        if (query.length >= 2) {
            kotlinx.coroutines.delay(600)
            UserPreferences.recordRecentSearch(context, query)
        }
    }

    val paymentsByLoan = remember(payments) { payments.groupBy { it.loanId } }
    val paymentsByDebt = remember(debtPayments) { debtPayments.groupBy { it.debtId } }
    val report by viewModel.ledgerAccountabilityReport.collectAsState()
    val hidden by viewModel.isPrivacyMode.collectAsState()
    val results = remember(query, typeFilter, borrowers, debts, paymentsByLoan, paymentsByDebt, transactions, investments) {
        if (query.length < 2) return@remember emptyList()
        buildList {
            if (typeFilter == "All" || typeFilter == "Loans") {
                borrowers.forEach { b ->
                    val s = FuzzyMatch.scoreAny(listOf(b.name, b.notes, b.phone), query)
                    if (s >= 0) add(SearchResult(
                        id = b.id, title = b.name,
                        subtitle = "Loan - ${b.date} - ${if (app.fynlo.logic.InterestPolicy.borrowerPrincipalOutstanding(b, paymentsByLoan[b.id].orEmpty()) <= 0.01) "Settled" else "Active"}",
                        amount = b.amount, type = "Loan",
                        icon = Icons.Default.Person, color = SemanticBlue, score = s,
                    ))
                }
            }
            if (typeFilter == "All" || typeFilter == "Debts") {
                debts.forEach { d ->
                    val s = FuzzyMatch.scoreAny(listOf(d.name, d.notes), query)
                    if (s >= 0) add(SearchResult(
                        id = d.id, title = d.name,
                        subtitle = "Debt - ${d.date} - ${if (app.fynlo.logic.InterestPolicy.debtPrincipalOutstanding(d, paymentsByDebt[d.id].orEmpty()) <= 0.01) "Settled" else "Active"}",
                        amount = d.amount, type = "Debt",
                        icon = Icons.Default.CreditCard, color = SemanticRed, score = s,
                    ))
                }
            }
            if (typeFilter == "All" || typeFilter == "Transactions") {
                val smart = app.fynlo.logic.PlainMoney.query(query)
                transactions.forEach { t ->
                    val s = if (smart != null) { if (smart.matches(t)) 100 else -1 }
                        else FuzzyMatch.scoreAny(listOf(t.desc, t.category, t.fromAcct, t.toAcct, t.notes), query)
                    if (s >= 0) add(SearchResult(
                        id = t.id, title = t.desc.ifBlank { t.category },
                        subtitle = "${t.type} - ${t.date} - ${t.category}",
                        amount = t.amount, type = "Transaction",
                        icon = if (t.type.lowercase() == "income") Icons.Default.ArrowDownward
                               else Icons.Default.ArrowUpward,
                        color = if (t.type.lowercase() == "income") Emerald500 else SemanticRed,
                        score = s,
                    ))
                }
            }
            if (typeFilter == "All" || typeFilter == "Investments") {
                investments.forEach { i ->
                    val s = FuzzyMatch.scoreAny(listOf(i.name, i.type), query)
                    if (s >= 0) add(SearchResult(
                        id = i.id, title = i.name,
                        subtitle = "Investment - ${i.type} - ${i.date}",
                        amount = i.currentVal, type = "Investment",
                        icon = Icons.AutoMirrored.Filled.TrendingUp, color = SemanticAmber, score = s,
                    ))
                }
            }
        }
            // Global sort: a high-scoring transaction outranks a low-scoring
            // loan. Within ties, alpha by title for determinism.
            .sortedWith(compareByDescending<SearchResult> { it.score }.thenBy { it.title.lowercase() })
            // Cap result list — anything past 60 is noise the user won't scroll to.
            .take(60)
    }
    val localDataReady by viewModel.localDataReady.collectAsState()
    val isInitialLoading = !localDataReady &&
        borrowers.isEmpty() &&
        debts.isEmpty() &&
        transactions.isEmpty() &&
        investments.isEmpty()

    Scaffold(
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp)
                        .height(50.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        onClick = onNavigateBack,
                        modifier = Modifier.size(42.dp),
                        shape = RoundedCornerShape(13.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.86f),
                        tonalElevation = 1.dp,
                        shadowElevation = 1.dp,
                        border = androidx.compose.foundation.BorderStroke(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(21.dp))
                        }
                    }
                    PremiumSearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "Search loans, debts, transactions",
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imeNestedScroll()
                .imePadding()
        ) {
            // C22 (3.2.58) — type filter row. Always visible so users can
            // pre-narrow before typing OR re-narrow after seeing too many
            // results. FlowRow handles wrapping on narrow screens.
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                typeOptions.forEach { opt ->
                    TemplatePill(
                        text = opt,
                        selected = typeFilter == opt,
                        onClick = { typeFilter = opt },
                    )
                }
            }

            LazyColumn(
                modifier            = Modifier.fillMaxSize(),
                contentPadding      = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (query.length < 2) {
                    // C22 (3.2.58) — recent-searches chips replace the
                    // bare "type 2 chars" empty state. Users tap a chip
                    // to re-run the query; the chip row hides on first
                    // install (empty recents) so the original CTA stays.
                    if (recentSearches.isNotEmpty()) {
                        item {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Recent searches",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick = {
                                    scope.launch { UserPreferences.clearRecentSearches(context) }
                                }) {
                                    Text("Clear", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        item {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement   = Arrangement.spacedBy(4.dp),
                            ) {
                                recentSearches.forEach { q ->
                                    AssistChip(
                                        onClick = { query = q },
                                        label   = { Text(q, style = MaterialTheme.typography.labelSmall) },
                                        leadingIcon = {
                                            Icon(Icons.Default.History, null,
                                                modifier = Modifier.size(14.dp))
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        item {
                            Column(
                                modifier            = Modifier.fillMaxWidth().padding(top = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.Search, null, Modifier.size(64.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(0.4f))
                                Spacer(Modifier.height(16.dp))
                                Text("Search across Fynlo Ledger",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface)
                                Spacer(Modifier.height(6.dp))
                                Text("Type at least 2 characters to find loans, debts, transactions, and investments.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else if (isInitialLoading) {
                    item {
                        Text(
                            "Searching your records",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    item {
                        PremiumSkeletonList(rows = 4)
                    }
                } else if (results.isEmpty()) {
                    item {
                        Column(
                            modifier            = Modifier.fillMaxWidth().padding(top = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.SearchOff, null, Modifier.size(64.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(0.4f))
                            Spacer(Modifier.height(16.dp))
                            Text("No results for \"$query\"",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface)
                            if (typeFilter != "All") {
                                Spacer(Modifier.height(8.dp))
                                Text("Try widening the type filter above.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outlineVariant)
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(onClick = { typeFilter = "All" }) {
                                    Text("Search all")
                                }
                            } else {
                                Spacer(Modifier.height(8.dp))
                                Text("Check spelling or try a shorter word.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                } else {
                    item {
                        Text("${app.fynlo.logic.pluralize(results.size, "result")} for \"$query\"",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val related = if (hidden) 0 else report.issues.count { issue ->
                        issue.recordId.isNotBlank() && results.any { it.id == issue.recordId }
                    }
                    if (related > 0) item {
                        TextButton(onClick = onBookCheck) { Text("Book Check · " + app.fynlo.logic.pluralize(related, "related item")) }
                    }
                    val grouped = results.groupBy { it.type }.values.flatten()
                    itemsIndexed(grouped, key = { _, it -> it.type + it.id }) { idx, result ->
                        if (idx == 0 || grouped[idx-1].type != result.type) {
                            Text(when (result.type) {
                                "Loan" -> "Borrowers"
                                "Debt" -> "Lenders"
                                "Transaction" -> "Transactions"
                                "Investment" -> "Investments"
                                else -> result.type
                            }, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
                        } else Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .clickable {
                                    focusManager.clearFocus()
                                    when (result.type) {
                                        "Loan" -> onNavigateToCustomerDetail(result.id)
                                        "Debt" -> onNavigateToDebt(result.id)
                                        else -> selected = result
                                    }
                                }
                                .padding(16.dp),
                            verticalAlignment     = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                                    .background(result.color.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(result.icon, null, tint = result.color, modifier = Modifier.size(22.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(result.title,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                                Text(result.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(if (hidden) "••••" else CurrencyFormatter.detail(result.amount, currencyCode, locale),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = result.color)
                        }
                    }
                }
            }
        }
    }
}

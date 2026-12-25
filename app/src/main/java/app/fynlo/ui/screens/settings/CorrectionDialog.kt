package app.fynlo.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.totals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.fynlo.logic.monthEffects
import app.fynlo.delegate.CorrectionState
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.data.InterestChoice
import app.fynlo.ui.components.LightGroup
import app.fynlo.ui.components.LightPair
import app.fynlo.ui.components.FormDialog
import app.fynlo.ui.components.FormPrimaryButton
import app.fynlo.logic.DateUtils

@Composable
internal fun CorrectionDialog(viewModel: FinanceViewModel) {
    val delegate = viewModel.bookRepairDelegate
    val state by delegate.correction.collectAsState()
    val privacy by viewModel.isPrivacyMode.collectAsState()
    val ledger by viewModel.currentProjectId.collectAsState()
    when (val current = state) {
        CorrectionState.Idle -> return
        CorrectionState.Busy -> AlertDialog(
            onDismissRequest = {}, confirmButton = {},
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            title = { Text("Checking records…") },
        )
        is CorrectionState.Message -> AlertDialog(
            onDismissRequest = delegate::dismiss,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    current.receipt?.takeIf { it.visibleIn(ledger, privacy) }?.let { receipt ->
                        app.fynlo.ui.EntryConfirmation(receipt, viewModel.currentProject.value?.currency ?: "INR")
                    }
                    Text(current.text)
                }
            },
            confirmButton = { TextButton(onClick = delegate::dismiss) { Text("OK") } },
        )
        is CorrectionState.Review -> {
            val plan = current.plan
            val decisions by viewModel.separatePurchases.collectAsState()
            // Compute comparisons, history and totals on immutable snapshots away from the UI thread.
            val review = reviewData(plan, decisions) {
                val rows = plan.entries().groupBy({ it.first }, { it.second })
                val previous = plan.before.transactions.associateBy { it.id }
                val index = app.fynlo.logic.DuplicateReview(plan.after.transactions)
                val duplicates = plan.after.transactions.filter { previous[it.id] != it }
                    .flatMap { index.matches(it, decisions) }.distinctBy { it.key }
                val summaries = rows.keys.associateWith { id ->
                    Triple(plan.before.totals(id, plan.date), plan.after.totals(id, plan.date), plan.monthEffects(id))
                }
                Triple(rows, duplicates, summaries)
            }
            if (review == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return
            }
            if (review.isFailure) {
                AlertDialog(onDismissRequest = delegate::dismiss, title = { Text("Review unavailable") },
                    text = { Text("No changes saved. Reopen the entry and try again.") },
                    confirmButton = { TextButton(onClick = delegate::dismiss) { Text("Close") } })
                return
            }
            val (rows, matches, summaries) = review.getOrThrow()
            val choice = InterestChoice.values().firstOrNull { it.label == plan.title }
            if (choice != null && matches.isEmpty() && rows.size == 1) {
                val id = rows.keys.single()
                val (a, b, periods) = summaries.getValue(id)
                val code = plan.before.projects.find { it.id == id }?.currency ?: "INR"
                val loan = plan.after.payments.singleOrNull { it !in plan.before.payments }
                val debt = plan.after.debtPayments.singleOrNull { it !in plan.before.debtPayments }
                if ((loan == null) != (debt == null) && periods.isEmpty() && id == ledger) {
                    val name = loan?.name ?: requireNotNull(debt).name
                    val amount = loan?.amount ?: requireNotNull(debt).amount
                    val date = loan?.date ?: requireNotNull(debt).date
                    val since = loan?.interestPeriodStartDate ?: requireNotNull(debt).interestPeriodStartDate
                    val until = loan?.interestPeriodEndDate ?: requireNotNull(debt).interestPeriodEndDate
                    fun money(x: Double) = CurrencyFormatter.exact(x, code)
                    fun compare(x: Double, y: Double) = if (x == y) money(x) else money(x) + " → " + money(y)
                    FormDialog("Confirm classification", delegate::dismiss,
                        footer = {
                            if (!privacy) FormPrimaryButton("Back up and apply", { delegate.approve(current) })
                        }) {
                        if (privacy) Text("Show balances to review this payment.") else {
                            LightGroup {
                                LightPair("Name", name)
                                LightPair("Original payment", money(amount))
                                LightPair("Payment date", app.fynlo.ui.components.entryDate(date))
                                LightPair("Interest", choice.label)
                                if (since.isNotBlank()) LightPair("Period starts", app.fynlo.ui.components.entryDate(since))
                                if (until.isNotBlank()) LightPair("Period ends", app.fynlo.ui.components.entryDate(until))
                            }
                            Text("Before and after", Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.titleMedium)
                            LightGroup {
                                if (loan != null) LightPair("Loans receivable", compare(a.totalReceivables, b.totalReceivables))
                                else LightPair("Debt payable", compare(a.totalDebtPrincipal + a.totalDebtInterest, b.totalDebtPrincipal + b.totalDebtInterest))
                                LightPair("Net worth", compare(a.netWorth, b.netWorth))
                                LightPair("Cash", compare(a.totalCash, b.totalCash))
                            }
                            Text("Fynlo will verify a local backup before saving. You can recover the original classification before your next edit.",
                                Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    return
                }
            }
            var accepted by remember(matches) { mutableStateOf(emptySet<String>()) }
            val scroll = rememberScrollState()
            AlertDialog(
                onDismissRequest = delegate::dismiss,
                title = { Text("Preview · " + plan.title) },
                text = {
                    if (privacy) Text("Turn off privacy mode and preview again to review the amounts.")
                    else Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Nothing saved yet. Before → After · " + plan.date)
                        matches.forEach { pair ->
                            val currency = plan.after.projects.find { it.id == pair.candidate.projectId }?.currency ?: "INR"
                            app.fynlo.ui.components.DuplicateComparison(pair, currency, "Proposed", pair.key in accepted, {
                                accepted = if (pair.key in accepted) accepted - pair.key else accepted + pair.key
                            }, candidatePending = pair.candidate.createdAt == 0L && plan.before.transactions.none { it.id == pair.candidate.id })
                        }
                        rows.forEach { (id, lines) ->
                            val project = plan.before.projects.find { it.id == id }
                            val currency = project?.currency ?: "INR"
                            val (a, b, periods) = summaries.getValue(id)
                            Text(project?.name ?: if (id == "personal") "Personal" else id,
                                style = MaterialTheme.typography.titleMedium)
                            @Composable fun metric(label: String, first: Double, last: Double) {
                                Text(label, style = MaterialTheme.typography.labelMedium)
                                Text(CurrencyFormatter.exact(first, currency) + " → " + CurrencyFormatter.exact(last, currency),
                                    color = if (kotlin.math.abs(first - last) >= 0.005) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            periods.forEach { period ->
                                Text(period.month + " · Before and proposed", style = MaterialTheme.typography.titleSmall)
                                Text(period.old + "\n" + period.proposed, style = MaterialTheme.typography.bodySmall)
                            }
                            metric("Net worth", a.netWorth, b.netWorth)
                            metric("Cash", a.totalCash, b.totalCash)
                            metric("Investments", a.totalInvestments, b.totalInvestments)
                            metric("Loans receivable", a.totalReceivables, b.totalReceivables)
                            metric("Debt including interest", a.totalDebtPrincipal + a.totalDebtInterest, b.totalDebtPrincipal + b.totalDebtInterest)
                            metric("Income · all dates", a.totalIncome, b.totalIncome)
                            metric("Expenses · all dates", a.totalExpenses, b.totalExpenses)
                            Text("Affected entries (${lines.size})", style = MaterialTheme.typography.titleSmall)
                            lines.forEach { line ->
                                HorizontalDivider()
                                Text(line, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text("Fynlo will check a new local backup before saving. To undo this change, use Recovery before your next edit.")
                    }
                },
                dismissButton = { TextButton(onClick = delegate::dismiss) { Text("Cancel") } },
                confirmButton = {
                    if (!privacy) Button(onClick = { delegate.approve(current) { viewModel.markSeparate(accepted) } },
                        enabled = matches.all { it.key in accepted } && scroll.maxValue != Int.MAX_VALUE && !scroll.canScrollForward) {
                        Text(if (matches.any { it.key !in accepted }) "Review duplicates" else if (scroll.canScrollForward) "Review below" else "Back up and apply")
                    }
                },
            )
        }
    }
}

@Composable
private fun <T : Any> reviewData(plan: Any, decisions: Any, compute: () -> T): Result<T>? =
    key(plan, decisions) {
        produceState<Result<T>?>(null) {
            value = try {
                Result.success(withContext(Dispatchers.Default) { compute() })
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }.value
    }

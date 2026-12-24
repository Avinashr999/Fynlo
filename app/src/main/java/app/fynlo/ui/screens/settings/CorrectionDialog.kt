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
import app.fynlo.logic.monthEffects
import app.fynlo.delegate.CorrectionState
import app.fynlo.logic.CurrencyFormatter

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
            val rows = remember(plan) { plan.entries().groupBy({ it.first }, { it.second }) }
            val decisions by viewModel.separatePurchases.collectAsState()
            val matches = remember(plan, decisions) {
                val previous = plan.before.transactions.associateBy { it.id }
                val index = app.fynlo.logic.DuplicateReview(plan.after.transactions)
                plan.after.transactions.filter { previous[it.id] != it }
                    .flatMap { index.matches(it, decisions) }.distinctBy { it.key }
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
                            val a = remember(plan, id) { plan.before.totals(id, plan.date) }
                            val b = remember(plan, id) { plan.after.totals(id, plan.date) }
                            Text(project?.name ?: if (id == "personal") "Personal" else id,
                                style = MaterialTheme.typography.titleMedium)
                            @Composable fun metric(label: String, first: Double, last: Double) {
                                Text(label, style = MaterialTheme.typography.labelMedium)
                                Text(CurrencyFormatter.exact(first, currency) + " → " + CurrencyFormatter.exact(last, currency),
                                    color = if (kotlin.math.abs(first - last) >= 0.005) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            remember(plan, id) { plan.monthEffects(id) }.forEach { period ->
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
                        Text("Fynlo will verify a fresh backup on this device before saving. Changes can sync to the cloud. Recover the last correction in Settings before making further edits.")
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

package app.fynlo.ui.screens

import app.fynlo.data.SettlementMode
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoneyOff
import androidx.compose.material.icons.filled.Payment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.DebtPayment
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.ui.theme.StatementLine
import app.fynlo.logic.DateUtils
import app.fynlo.logic.DebtPayoffPlanner
import app.fynlo.logic.MoneyTrail
import app.fynlo.logic.displayFromAcct
import app.fynlo.logic.displayToAcct
import app.fynlo.ui.components.AddDebtDialog
import app.fynlo.ui.components.PayDebtDialog
import app.fynlo.ui.components.FynloConfirmDialog
import app.fynlo.ui.components.ProofAttachmentSection
import app.fynlo.ui.components.WaiveInterestDialog
import app.fynlo.ui.theme.Emerald500
import app.fynlo.ui.theme.DetailActionButton
import app.fynlo.ui.theme.LedgerDetailTopBar
import app.fynlo.ui.theme.LedgerTopBarActionButton
import app.fynlo.ui.theme.SemanticAmber
import app.fynlo.ui.theme.SemanticRed
import java.util.Locale

/**
 * Owed-side counterpart to [CustomerDetailScreen]. Same visual structure
 * (hero outstanding -> action button -> payment history -> notes) so the
 * Lent and Owed detail surfaces feel like one design (UX_AUDIT sectionC12 fix #5).
 *
 * Hosts all per-debt actions per audit #6/#7: Pay (primary button), Edit
 * + Delete (TopBar). The card in [DebtScreen] is now action-free - every
 * action lives here as a proper labelled button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebtDetailScreen(
    debtId: String,
    viewModel: FinanceViewModel,
    onNavigateBack: () -> Unit
) {
    val haptic        = LocalHapticFeedback.current
    val debts         by viewModel.debts.collectAsState()
    val allPayments   by viewModel.debtPayments.collectAsState()
    val proofAttachments by viewModel.proofAttachments.collectAsState()
    val accounts      by viewModel.accounts.collectAsState()
    val transactions  by viewModel.transactions.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode  = currentProject?.currency ?: "INR"
    val locale        = LocalLocale.current.platformLocale

    val debt = debts.find { it.id == debtId }
    if (debt == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Debt not found")
        }
        return
    }

    val debtPayments = allPayments
        .filter { it.debtId == debtId }
        .sortedByDescending { it.date }
    val debtProofs = proofAttachments.filter { it.ownerType == "debt" && it.ownerId == debtId }

    val usePaise = app.fynlo.logic.InterestPolicy.usesPaiseMethod(debt.intType)
    val debtSnapshot = app.fynlo.logic.InterestPolicy.debtSnapshot(debt, debtPayments)
    val interestBreakdown = debtSnapshot.interestBreakdown
    val interest = interestBreakdown.accrued
    val interestOutstanding = debtSnapshot.interestDue
    val advanceInterest = if (usePaise) 0.0 else interestBreakdown.paidAhead
    val principalOutstanding = debtSnapshot.principalOutstanding
    val totalOutstanding = debtSnapshot.totalPayable
    val accountIdToName = remember(accounts) { accounts.associate { it.id to it.name } }
    val receivedTxn = remember(transactions, debt.id) {
        transactions
            .filter { it.ref == debt.id && it.category.equals("Debt Received", ignoreCase = true) }
            .maxByOrNull { it.createdAt.takeIf { created -> created > 0L } ?: it.updatedAt }
    }
    val receivedInto = remember(receivedTxn, accountIdToName) {
        receivedTxn?.displayToAcct(accountIdToName).orEmpty()
    }
    val moneyTrail = remember(debt, debtPayments, transactions, accountIdToName) {
        MoneyTrail.debt(debt, debtPayments, transactions, accountIdToName)
    }

    var showEditDialog    by remember { mutableStateOf(false) }
    var showPayDialog     by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showEffectiveRate by remember { mutableStateOf(false) }
    var showPaymentHistory by remember { mutableStateOf(false) }
    var deleteInProgress  by remember(debt.id) { mutableStateOf(false) }

    if (showEditDialog) {
        AddDebtDialog(
            viewModel    = viewModel,
            onDismiss    = { showEditDialog = false },
            onConfirm = viewModel::updateDebtWithDestination,
            initialDebt  = debt,
            initialDestinationAccountName = receivedInto,
        )
    }
    var settlement by remember(debt.id) { mutableStateOf<SettlementMode?>(null) }
    settlement?.let { initial ->
        SettlementDialog(debt.name, initial, { settlement = null }) { mode, amount, date, payer, interest, reimburse ->
            viewModel.bookRepairDelegate.preview("${mode.label} | ${debt.name} | $payer | $date | $amount") {
                previewSettlement(debt, mode, amount, date, payer, interest, reimburse)
            }
            settlement = null
        }
    }
    if (showPayDialog) {
        PayDebtDialog(
            debt      = debt,
            payments  = debtPayments,
            currencyCode = currencyCode,
            accounts  = accounts,
            onDismiss = { showPayDialog = false },
            onConfirm = viewModel::payDebt
        )
    }
    if (showDeleteConfirm) {
        FynloConfirmDialog(
            title = "Delete debt?",
            message = "This will delete ${debt.name} and reverse the linked account entries. Use this only when the debt was entered by mistake.",
            confirmText = "Delete",
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                if (!deleteInProgress) {
                    deleteInProgress = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.deleteDebt(debt)

                    showDeleteConfirm = false
                    onNavigateBack()
                }
            },
        )
    }

    Scaffold(
        topBar = {
            LedgerDetailTopBar(
                title = debt.name,
                subtitle = "Debt statement · #${debt.id.takeLast(6)}",
                onNavigateBack = onNavigateBack,
            ) {
                LedgerTopBarActionButton(
                    icon = Icons.Default.Edit,
                    contentDescription = "Edit",
                    onClick = { showEditDialog = true },
                )
                    StatementActions(
                        onDelete = { showDeleteConfirm = true },
                        onWaive = if (totalOutstanding > 0 && debt.rate > 0 && interestOutstanding > 0)
                            ({ settlement = SettlementMode.WAIVER }) else null,
                    )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            item {
                app.fynlo.ui.theme.LedgerPanel {
                    StatementBalance(
                        total = CurrencyFormatter.exact(totalOutstanding, currencyCode, locale),
                        principal = CurrencyFormatter.exact(principalOutstanding, currencyCode, locale),
                        interest = CurrencyFormatter.exact(interestOutstanding, currencyCode, locale),
                        payable = true, settled = totalOutstanding <= 0.0,
                    )
                    val hiddenReview by viewModel.isPrivacyMode.collectAsState()
                    if (!hiddenReview) debtPayments.forEach { payment ->
                        val part = app.fynlo.logic.InterestPolicy.debtPaymentInterestAmount(payment)
                        if (app.fynlo.logic.InterestPolicy.isUnclearInterestPayment(payment.interestAllocationType, part) ||
                            app.fynlo.logic.InterestPolicy.isStaleCurrentPeriodInterest(payment.interestAllocationType,
                                part, payment.interestPeriodStartDate, debt.date)) {
                            app.fynlo.ui.components.LightDisclosure("Review interest · " + DateUtils.formatToDisplay(payment.date)) {
                                app.fynlo.ui.components.LightPair("Payment", CurrencyFormatter.exact(payment.amount, currencyCode, locale))
                                app.fynlo.ui.components.LightPair("Interest", CurrencyFormatter.exact(part, currencyCode, locale))
                                app.fynlo.ui.components.LightPair("Period starts", payment.interestPeriodStartDate
                                    .takeIf { it.isNotBlank() }?.let { DateUtils.formatToDisplay(it) } ?: "Unconfirmed")
                                app.fynlo.ui.components.LightPair("Period ends", payment.interestPeriodEndDate
                                    .takeIf { it.isNotBlank() }?.let { DateUtils.formatToDisplay(it) } ?: "Unconfirmed")
                                Text("Check the receipt against the loan dates. You can record a decision in Book Check without changing this payment.",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (totalOutstanding > 0) {
                        Spacer(Modifier.height(16.dp))
                    DetailActionButton(
                        text = "Make payment",
                        icon = Icons.Default.Payment,
                        onClick = { showPayDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        emphasized = true,
                    )
                    }
                    if (debt.interestWaived > 0.0) {
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Interest before reduction: ${CurrencyFormatter.exact(interest, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "Reduced / waived: -${CurrencyFormatter.exact(debt.interestWaived, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (advanceInterest > 0.01) {
                        Spacer(Modifier.height(10.dp))
                        InterestPaidAheadNotice(
                            title = "Interest paid ahead",
                            body = "Interest payable is zero for now because extra interest was already paid. Interest will continue adding from the debt date.",
                            advance = CurrencyFormatter.exact(advanceInterest, currencyCode, locale),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                app.fynlo.ui.theme.LedgerPanel {
                    DetailHeading("Debt details")
                    Spacer(Modifier.height(8.dp))
                    if (receivedInto.isNotBlank()) StatementLine("Received into", receivedInto)
                    if (debt.notes.isNotBlank()) StatementLine("Purpose", debt.notes)
                    StatementLine("Taken date", DateUtils.formatToDisplay(debt.date))
                    StatementLine("Due date", debt.due.takeIf { it.isNotBlank() }?.let { DateUtils.formatToDisplay(it) } ?: "No due date")
                    StatementLine("Interest rate", interestRateLabel(debt.rate))
                    StatementLine("Interest method", interestMethodLabel(debt.rate, debt.intType, debt.compoundFrequency))
                    Spacer(Modifier.height(8.dp))
                    app.fynlo.ui.components.LightDisclosure("Money trail") {
                    MoneyTrailSummaryCard(
                        rows = listOf(
                            if (debt.id.startsWith("reimburse-external-")) "Reimbursement" to "No cash received"
                            else "Received" to "${CurrencyFormatter.exact(moneyTrail.principalBorrowed, currencyCode, locale)} into ${moneyTrail.receivedInto}",
                            "Principal paid" to CurrencyFormatter.exact(moneyTrail.principalRepaid, currencyCode, locale),
                            "Remaining principal" to CurrencyFormatter.exact(moneyTrail.remainingPrincipal, currencyCode, locale),
                            "Linked records" to "${moneyTrail.linkedTransactionCount} transactions, ${moneyTrail.paymentCount} payments",
                        )
                    )
                    }
                }
            }

            if (totalOutstanding > 0) {
                item {
                    app.fynlo.ui.components.LightDisclosure("Other payment options") {
                        OutlinedButton(onClick = { settlement = SettlementMode.UNCONFIRMED }) {
                            Text("External payment or waiver")
                        }
                    }
                }

                // C22 (3.2.64) - extra-payment what-if scenario.
                item {
                    WhatIfSection(
                        debt = debt,
                        outstandingBalance = totalOutstanding,
                        currencyCode = currencyCode,
                        locale = locale,
                    )
                }
            }

            item {
                EmiPlanningSection(
                    debt = debt,
                    currencyCode = currencyCode,
                    locale = locale
                )
            }

            // 3.2.83 - XIRR (effective borrowing rate) on this debt.
            // Cashflows from borrower's perspective (mirror of Lending):
            //   - principal received on `debtDate` as a POSITIVE inflow
            //   - each DebtPayment made as a NEGATIVE outflow on its date
            //   - imputed current `totalOutstanding` at today as a
            //     NEGATIVE "what I still owe" cashflow, so XIRR stays
            //     meaningful for ongoing debts. Same mark-to-today logic
            //     as the lending XIRR.
            item {
                val xirr = remember(debtPayments, debt, totalOutstanding) {
                    val flows = mutableListOf<app.fynlo.logic.XirrCalculator.Cashflow>()
                    flows += app.fynlo.logic.XirrCalculator.Cashflow(
                        amount = debt.amount,
                        date   = debt.date,
                    )
                    debtPayments.forEach { p ->
                        flows += app.fynlo.logic.XirrCalculator.Cashflow(-p.amount, p.date)
                    }
                    if (totalOutstanding > 0.01) {
                        flows += app.fynlo.logic.XirrCalculator.Cashflow(
                            amount = -totalOutstanding,
                            date   = java.time.LocalDate.now()
                                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                        )
                    }
                    app.fynlo.logic.XirrCalculator.calc(flows)
                }
                val xirrColor = if (!xirr.isNaN() && xirr <= 0) Emerald500 else SemanticRed
                DebtExpandableSection(
                    title = "Effective rate",
                    subtitle = if (xirr.isNaN()) "Available after enough dated cashflows" else "Annualised borrowing cost (XIRR)",
                    expanded = showEffectiveRate,
                    onToggle = { showEffectiveRate = !showEffectiveRate },
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = xirrColor.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "XIRR",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                app.fynlo.logic.XirrCalculator.format(xirr),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = xirrColor,
                            )
                        }
                    }
                }
            }

            item {
                DebtExpandableSection(
                    title = "Payment History",
                    subtitle = if (debtPayments.isEmpty()) "No payments made yet"
                               else app.fynlo.logic.pluralize(debtPayments.size, "payment"),
                    expanded = showPaymentHistory,
                    onToggle = { showPaymentHistory = !showPaymentHistory },
                ) {
                    if (debtPayments.isEmpty()) {
                        Text(
                            "No payments made yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column {
                            debtPayments.forEach { payment ->
                                val sourceTxn = transactions.firstOrNull {
                                    it.ref == debt.id &&
                                        it.category.equals("Debt Repayment", ignoreCase = true) &&
                                        it.date == payment.date &&
                                        kotlin.math.abs(it.amount - payment.amount) < 0.01
                                }
                                DebtPaymentItem(
                                    payment = payment,
                                    currencyCode = currencyCode,
                                    locale = locale,
                                    paidFrom = sourceTxn?.displayFromAcct(accountIdToName).orEmpty(),
                                )
                            }
                        }
                    }
                }
            }

            item {
                ProofAttachmentSection(
                    title = "Debt proof",
                    attachments = debtProofs,
                    onAddProof = { name, type, uri ->
                        viewModel.addProofAttachment("debt", debt.id, name, type, uri)
                    },
                    onDeleteProof = viewModel::deleteProofAttachment,
                )
            }

            if (debt.notes.isNotBlank()) {
                item {
                    Text(
                        "Notes",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                            .padding(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Notes,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(debt.notes, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun DebtExpandableSection(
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
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    )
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
                Spacer(Modifier.height(12.dp))
                content()
            }
        }
    }
}

@Composable
private fun DebtPaymentItem(
    payment: DebtPayment,
    currencyCode: String,
    locale: Locale,
    paidFrom: String = "",
) {
    val interest = app.fynlo.logic.InterestPolicy.debtPaymentInterestAmount(payment)
    val title = paymentHistoryTitle(
        principal = payment.principal,
        interest = interest,
        allocationType = payment.interestAllocationType,
        isDebt = true,
    ).ifBlank { payment.type.ifBlank { "Payment" } }
    val details = paymentHistoryDetails(
        principal = payment.principal,
        interest = interest,
        allocationType = payment.interestAllocationType,
        periodStart = payment.interestPeriodStartDate,
        periodEnd = payment.interestPeriodEndDate,
        notes = payment.notes,
        currencyCode = currencyCode,
        locale = locale,
        isDebt = true,
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).detailTile().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(SemanticRed.copy(alpha = 0.09f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.CreditCard,
                contentDescription = null,
                tint = SemanticRed,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text("Payment #${payment.id.takeLast(8)}", style = MaterialTheme.typography.labelSmall)
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                DateUtils.formatToDisplay(payment.date),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (paidFrom.isNotBlank()) {
                Text(
                    "Paid from $paidFrom",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            details.forEach { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            "-${CurrencyFormatter.exact(payment.amount, currencyCode, locale)}",
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.SemiBold,
                color = SemanticRed
            )
        )
    }
}

/**
 * C22 (3.2.64) - extra-payment what-if. Reuses [DebtPayoffPlanner] with a
 * single-debt list to compare two scenarios:
 *   - **Baseline** - what happens at the user's current monthly pace
 *     (derived from `paid / monthsElapsed`, floored to a sensible
 *     minimum so a brand-new debt with no payment history still produces
 *     a number).
 *   - **Scenario** - baseline + a user-set extra-payment amount.
 *
 * Surfaces months saved + interest saved + new payoff month. Toggleable
 * (default OFF) so the detail screen stays focused on view + pay; users
 * who want to plan opt in.
 */
@Composable
private fun WhatIfSection(
    debt: app.fynlo.data.model.Debt,
    outstandingBalance: Double,
    currencyCode: String,
    locale: Locale,
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("What if I pay extra?",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Text("See months saved + interest saved at a higher monthly pace.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // 3.2.63 lesson - explicit unchecked colors so the Switch
                // is visible on this tinted background in light mode too.
                Switch(
                    checked = expanded,
                    onCheckedChange = { expanded = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor    = Color.White,
                        checkedTrackColor    = Emerald500,
                        uncheckedThumbColor  = MaterialTheme.colorScheme.onSurfaceVariant,
                        uncheckedTrackColor  = MaterialTheme.colorScheme.surface,
                        uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                )
            }

            if (expanded) {
                Spacer(Modifier.height(12.dp))

                // Baseline monthly pace - start from what the user is
                // actually doing. If no payments yet, fall back to a
                // sensible "minimum that covers interest + chips away".
                val baseline = remember(debt) {
                    val today = java.time.LocalDate.now()
                    val loanDate = runCatching {
                        java.time.LocalDate.parse(debt.date,
                            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                    }.getOrDefault(today)
                    val months = (java.time.temporal.ChronoUnit.DAYS.between(loanDate, today) / 30.0)
                        .coerceAtLeast(1.0)
                    val actual = debt.paid / months
                    // Fallback when no payment history: monthly interest +
                    // 2% of outstanding principal. Always positive so the
                    // planner doesn't trip its infeasibility guard on a
                    // fresh debt.
                    val fallback = outstandingBalance * (debt.rate / 12.0 / 100.0) +
                                   outstandingBalance * 0.02
                    maxOf(actual, fallback).coerceAtLeast(100.0)
                }

                var extraText by remember(debt.id) {
                    // Default extra = 25% of baseline so the first render
                    // shows a meaningful diff, not a zero-extra no-op.
                    mutableStateOf((baseline * 0.25).toLong().toString())
                }
                val extra = extraText.toDoubleOrNull() ?: 0.0

                val baselineInput = listOf(DebtPayoffPlanner.DebtInput(
                    id = debt.id, name = debt.name,
                    outstandingBalance = outstandingBalance,
                    annualRatePct = debt.rate,
                ))
                val basePlan     = remember(baselineInput, baseline) {
                    DebtPayoffPlanner.plan(baselineInput, baseline, DebtPayoffPlanner.Strategy.AVALANCHE)
                }
                val scenarioPlan = remember(baselineInput, baseline, extra) {
                    DebtPayoffPlanner.plan(baselineInput, baseline + extra, DebtPayoffPlanner.Strategy.AVALANCHE)
                }

                // Hero of baseline.
                Text(
                    "At current pace (${CurrencyFormatter.detail(baseline, currencyCode, locale)}/mo): " +
                    if (basePlan.feasible) "paid off in ${basePlan.totalMonths} mo, " +
                        "${CurrencyFormatter.detail(basePlan.totalInterestPaid, currencyCode, locale)} interest"
                    else "interest is outpacing payments - never paid off",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = extraText,
                    onValueChange = { extraText = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text("Extra payment / month (${app.fynlo.logic.CurrencyUtils.symbolFor(currencyCode)})") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )

                Spacer(Modifier.height(10.dp))

                if (!scenarioPlan.feasible) {
                    Text("Even with the extra, your payments don't cover interest. Try a larger amount.",
                        style = MaterialTheme.typography.labelSmall,
                        color = SemanticRed)
                } else {
                    val newMonths = scenarioPlan.totalMonths
                    val newInterest = scenarioPlan.totalInterestPaid
                    val monthsSaved   = (basePlan.totalMonths - newMonths).coerceAtLeast(0)
                    val interestSaved = (basePlan.totalInterestPaid - newInterest).coerceAtLeast(0.0)
                    val payoffDate = remember(newMonths) {
                        java.time.LocalDate.now().plusMonths(newMonths.toLong())
                            .format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", locale))
                    }

                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        WhatIfStat(
                            label = "Paid off in",
                            value = "$newMonths mo",
                            sub   = "(by $payoffDate)",
                            color = Emerald500,
                            modifier = Modifier.weight(1f),
                        )
                        WhatIfStat(
                            label = "Months saved",
                            value = "$monthsSaved",
                            sub   = if (monthsSaved > 0) "sooner" else "no change",
                            color = if (monthsSaved > 0) Emerald500 else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        WhatIfStat(
                            label = "Interest saved",
                            value = CurrencyFormatter.detail(interestSaved, currencyCode, locale),
                            sub   = if (interestSaved > 1.0) "vs baseline" else "no change",
                            color = if (interestSaved > 1.0) Emerald500 else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (!basePlan.feasible && scenarioPlan.feasible) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "The extra pushes you over the line - without it, " +
                            "interest grows faster than payments and the debt never clears.",
                            style = MaterialTheme.typography.labelSmall,
                            color = SemanticAmber,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmiPlanningSection(
    debt: app.fynlo.data.model.Debt,
    currencyCode: String,
    locale: Locale,
) {
    var expanded by remember { mutableStateOf(false) }
    val isReducingBalance = debt.intType.contains("Reducing", ignoreCase = true)
    val canCalculate = debt.amount > 0.0 && debt.tenure > 0 && isReducingBalance
    val emiResult = remember(debt, canCalculate) {
        if (canCalculate) {
            runCatching {
                app.fynlo.logic.EmiPrepaymentSimulator.baseline(debt.amount, debt.rate, debt.tenure)
            }.getOrNull()
        } else {
            null
        }
    }

    Surface(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("EMI & Amortization",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Text(
                        if (canCalculate) "Original loan schedule and monthly EMI"
                        else "Add tenure and Reducing Balance type to calculate EMI",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (expanded) {
                Spacer(Modifier.height(12.dp))
                val result = emiResult
                if (result == null) {
                    val reason = when {
                        debt.tenure <= 0 -> "Edit this debt and enter Tenure (mo)."
                        !isReducingBalance -> "Edit this debt and set Interest Type to Reducing Balance."
                        else -> "Enter a valid amount, rate, and tenure."
                    }
                    Text(
                        reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val (emi, totalInterest) = result
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        WhatIfStat(
                            label = "Monthly EMI",
                            value = CurrencyFormatter.detail(emi, currencyCode, locale),
                            sub   = "Reducing Bal.",
                            color = Emerald500,
                            modifier = Modifier.weight(1f),
                        )
                        WhatIfStat(
                            label = "Total Interest",
                            value = CurrencyFormatter.detail(totalInterest, currencyCode, locale),
                            sub   = "over ${debt.tenure} mo",
                            color = SemanticAmber,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Text(
                        "This is the baseline schedule for a Rs${String.format(locale, "%,.0f", debt.amount)} loan at ${debt.rate}% for ${debt.tenure} months.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun WhatIfStat(label: String, value: String, sub: String, color: Color, modifier: Modifier) {
    Surface(modifier, RoundedCornerShape(12.dp), color = color.copy(alpha = 0.1f)) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), color = color)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettlementDialog(
    name: String, initial: SettlementMode, dismiss: () -> Unit,
    preview: (SettlementMode, Double, String, String, Boolean, Boolean) -> Unit,
) {
    var mode by remember { mutableStateOf(initial) }
    var amount by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("") }
    var payer by remember { mutableStateOf("") }
    var interest by remember { mutableStateOf(true) }
    var reimburse by remember { mutableStateOf<Boolean?>(null) }
    val parsed = amount.toDoubleOrNull()
    val validDate = runCatching { java.time.LocalDate.parse(date) <= java.time.LocalDate.now() }.getOrDefault(false)
    app.fynlo.ui.components.FormDialog("Settlement", dismiss, name, footer = {
        Button(onClick = { preview(mode, requireNotNull(parsed), date, payer.trim(), interest, reimburse == true) },
            enabled = validDate && parsed != null && parsed.isFinite() && parsed > 0 && payer.isNotBlank() &&
                (!mode.paid || reimburse != null), modifier = Modifier.fillMaxWidth()) { Text("Preview impact") }
    }) {
        SettlementMode.values().forEach { choice ->
            FilterChip(selected = mode == choice, onClick = {
                mode = choice
                reimburse = null
                if (mode == SettlementMode.WAIVER) interest = true
            }, label = { Text(choice.label) })
        }
        Text(when (mode) {
            SettlementMode.UNCONFIRMED -> "Save a note only. The debt stays unchanged."
            SettlementMode.WAIVER -> "Only for interest the lender forgave. No payment is recorded."
            else -> "No tracked account will be debited. Record the source separately in its own ledger. Enter principal and interest separately."
        })
        if (mode != SettlementMode.WAIVER) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(interest, { interest = true }, { Text("Interest") })
            FilterChip(!interest, { interest = false }, { Text("Principal") })
        }
        OutlinedTextField(amount, { amount = it }, label = { Text("Exact amount") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
        OutlinedTextField(date, { date = it }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true)
        OutlinedTextField(payer, { payer = it }, singleLine = true,
            label = { Text(if (mode == SettlementMode.WAIVER) "Lender granting waiver" else "Payer / source ledger") })
        if (mode.paid) {
            Text("Do you owe the payer this amount?")
            FilterChip(reimburse == true, { reimburse = true }, { Text("Yes, create a reimbursement debt") })
            FilterChip(reimburse == false, { reimburse = false }, { Text("No, net worth may increase") })
        }
    }
}

package app.fynlo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.Wallet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.data.model.Account
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Payment
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.CurrencyUtils
import app.fynlo.logic.DateUtils
import app.fynlo.logic.InterestEngine
import app.fynlo.logic.InterestPolicy
import java.util.*
import app.fynlo.ui.theme.*

// Show the same signed adjustment that the engine saves. Interest-only credit stays separate.
internal fun settlementRounding(paise: Long, currency: String, locale: Locale): String {
    if (paise == 0L) return ""
    val value = CurrencyFormatter.exact(InterestEngine.paiseToRupees(paise), currency, locale)
    return if (paise > 0L) "+$value" else value
}

// Keep the reason for a disabled Review button and the acknowledgement together.
// The entire label is a touch target, including when the keyboard is up.
@Composable
private fun PaymentNotice(message: String, canAcknowledge: Boolean, checked: Boolean,
                          enabled: Boolean, onChecked: (Boolean) -> Unit) {
    Text(message, style = MaterialTheme.typography.bodySmall,
        color = if (canAcknowledge) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
    if (canAcknowledge) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChecked),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked, onCheckedChange = null, enabled = enabled)
            Spacer(Modifier.width(12.dp))
            Text("I checked the amount and allocation", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PaymentSummary(
    principal: Double,
    due: Double,
    total: Double,
    interest: InterestPolicy.InterestBreakdown,
    waived: Double,
    withInterest: Boolean,
    payable: Boolean,
    currency: String,
    locale: Locale,
) {
    fun money(value: Double) = CurrencyFormatter.exact(value, currency, locale)
    Column(Modifier.fillMaxWidth()) {
        StatementLine("Principal remaining", money(principal))
        if (withInterest) {
            StatementLine("Accrued interest", money(interest.accrued))
            StatementLine(if (payable) "Interest paid" else "Interest collected", money(interest.paid))
            if (waived > 0.0) StatementLine("Interest waived", money(waived))
            if (interest.paidAhead > 0.0) StatementLine("Paid ahead", money(interest.paidAhead))
            StatementLine(if (payable) "Interest payable" else "Interest due", money(due))
            if (interest.paidAhead >= 0.005 && due == 0.0) {
                Text("Interest paid ahead covers the interest due so far.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        StatementLine(if (payable) "Total payable" else "Total receivable", money(total), MaterialTheme.colorScheme.primary)
    }
}


private fun preferredMoneyAccount(accountOptions: List<Account>): Account {
    val realAccounts = accountOptions.filterNot {
        it.name.equals("New", ignoreCase = true) || it.id.equals("new", ignoreCase = true)
    }
    val candidates = realAccounts.ifEmpty { accountOptions }
    return candidates
        .filter { it.type.equals("Cash", true) || it.type.equals("Bank", true) }
        .maxByOrNull { it.balance }
        ?: candidates.maxByOrNull { it.balance }
        ?: accountOptions.first()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectPaymentDialog(
    borrower: Borrower,
    payments: List<Payment> = emptyList(),
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onConfirm: (Payment, String, app.fynlo.delegate.EntryResult) -> Unit,
    currencyCode: String = "INR",
    action: String = "Record",
) {
    val today = java.time.LocalDate.now()
    val locale = LocalLocale.current.platformLocale

    // Accrued interest keeps running from the loan date; collected interest is separate.
    // Lean v1 (Simple/Compound/Reducing): money block + preview from InterestPolicy paise helpers.
    val usePaise = InterestPolicy.usesPaiseMethod(borrower.intType)
    var date by remember { mutableStateOf(today.format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"))) }
    val paymentAsOf = remember(date) {
        runCatching { DateUtils.parseInput(date) }.getOrDefault("")
            .ifBlank { java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) }
    }
    val snapshot = remember(borrower, payments, paymentAsOf) {
        InterestPolicy.borrowerSnapshot(borrower, payments, paymentAsOf)
    }
    val interestBreakdown = snapshot.interestBreakdown
    val currentInterestStartDate = remember(borrower, payments, paymentAsOf) {
        app.fynlo.logic.InterestPolicy.borrowerCurrentInterestStartDate(borrower, payments.filter { it.date <= paymentAsOf })
    }
    val accruedInterest = interestBreakdown.accrued
    val interestOutstanding = snapshot.interestDue
    val principalOutstanding = snapshot.principalOutstanding
    val totalOutstanding = snapshot.totalReceivable

    // Payment fields — lean uses a single Amount; legacy keeps Principal + Interest.
    var amountStr by remember { mutableStateOf("") }
    // When set, Amount tracks settlement/interest-only totals as the payment date changes.
    var leanAmountPreset by remember { mutableStateOf<String?>(null) } // "full" | "interest" | null
    var paymentPurpose by remember { mutableStateOf<InterestPolicy.PaymentPurpose?>(null) }
    var principalStr by remember { mutableStateOf("") }
    var interestStr  by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var interestAllocationType by remember { mutableStateOf(InterestPolicy.CURRENT_PERIOD_INTEREST) }

    val accountOptions = if (accounts.isNotEmpty()) accounts
    else listOf(Account(id = "cash", name = "Personal Cash", type = "Cash", balance = 0.0))
    val principalVal = principalStr.toDoubleOrNull() ?: 0.0
    val interestVal  = interestStr.toDoubleOrNull()  ?: 0.0
    val amountVal    = amountStr.toDoubleOrNull() ?: 0.0
    val totalAmount  = if (usePaise) amountVal else principalVal + interestVal
    val warning = app.fynlo.logic.paymentWarning(totalAmount, totalOutstanding,
        if (!usePaise) principalVal else if (paymentPurpose == InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY) totalAmount else 0.0,
        principalOutstanding,
        if (!usePaise) interestVal else if (paymentPurpose == InterestPolicy.PaymentPurpose.INTEREST_ONLY) totalAmount else 0.0,
        interestOutstanding)
    var reviewedExcess by remember(totalAmount, principalVal, paymentPurpose, interestAllocationType, paymentAsOf,
        totalOutstanding, interestOutstanding) { mutableStateOf(false) }
    val isValid = totalAmount.isFinite() && (usePaise || (principalVal in 0.0..principalOutstanding && interestVal >= 0.0)) &&
        (warning == null || reviewedExcess) && totalAmount > 0.0 && (!usePaise || paymentPurpose != null) &&
        (paymentPurpose != InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY || totalAmount <= principalOutstanding)
    // Settlement date = payment date field: keep Full Settlement / Interest Only Amount in sync.
    androidx.compose.runtime.LaunchedEffect(usePaise, leanAmountPreset, paymentAsOf, totalOutstanding, interestOutstanding) {
        if (!usePaise || leanAmountPreset == null) return@LaunchedEffect
        when (leanAmountPreset) {
            "full" -> if (totalOutstanding > 0.0) {
                amountStr = CurrencyFormatter.wholeRupeesInput(totalOutstanding)
            }
            "interest" -> {
                amountStr = if (interestOutstanding > 0.0) CurrencyFormatter.wholeRupeesInput(interestOutstanding) else ""
            }
        }
    }
    val paisePreview = remember(usePaise, totalAmount, borrower, payments, paymentAsOf, paymentPurpose) {
        if (usePaise && totalAmount > 0.0 && paymentPurpose != null) {
            InterestPolicy.previewBorrowerPaymentPaise(
                borrower,
                InterestEngine.rupeesToPaise(totalAmount),
                paymentAsOf,
                payments,
                purpose = paymentPurpose!!,
            )
        } else null
    }
    val periodMayNeedReview = remember(interestVal, interestOutstanding, accruedInterest, interestBreakdown.paid, usePaise) {
        if (usePaise) false else {
            val paidAheadAfter = (interestBreakdown.paid + interestVal - accruedInterest).coerceAtLeast(0.0)
            interestVal > 0.0 && (
                interestVal + 0.01 >= interestOutstanding ||
                    paidAheadAfter >= 0.005
            )
        }
    }
    val preferredAccount = remember(accountOptions) { preferredMoneyAccount(accountOptions) }
    var selectedAccount by remember(accountOptions) { mutableStateOf(preferredAccount) }
    val dateError = remember(borrower.date, paymentAsOf) { InterestPolicy.paymentDateError(borrower.date, paymentAsOf) }
    var confirmFutureDate by remember { mutableStateOf(false) }
    fun paymentDraft(entryId: String): Payment {
        val asOf = DateUtils.parseInput(date).ifBlank { paymentAsOf }
        val split = if (usePaise) {
            InterestPolicy.previewBorrowerPaymentPaise(
                borrower,
                InterestEngine.rupeesToPaise(totalAmount),
                asOf,
                payments,
                purpose = paymentPurpose!!,
            )
        } else null
        val finalPrincipal = split?.let { InterestEngine.paiseToRupees(it.towardPrincipal) } ?: principalVal
        val finalInterest = split?.let { InterestEngine.paiseToRupees(it.towardInterest) } ?: interestVal
        val selectedAllocation = if (usePaise && paymentPurpose != InterestPolicy.PaymentPurpose.INTEREST_ONLY)
            InterestPolicy.CURRENT_PERIOD_INTEREST else interestAllocationType
        val interestPeriod = run {
            InterestPolicy.periodRangeFor(
                selectedAllocation,
                currentInterestStartDate,
                asOf,
            )
        }
        return Payment(
            id        = entryId,
            loanId    = borrower.id,
            name      = borrower.name,
            date      = asOf,
            type      = when {
                finalPrincipal > 0 && finalInterest > 0 -> "Both"
                finalPrincipal > 0 -> "Principal Only"
                finalInterest > 0 -> "Interest Only"
                else -> "Both"
            },
            amount    = totalAmount,
            principal = finalPrincipal,
            interest  = finalInterest,
            interestPeriodStartDate = interestPeriod.first,
            interestPeriodEndDate = interestPeriod.second,
            interestAllocationType = InterestPolicy.allocationFor(finalPrincipal, finalInterest, selectedAllocation),
            notes     = split?.let { InterestPolicy.notesWithEngineTags(notes, it) } ?: notes,
            penaltyPaise = split?.penaltyPaise ?: 0L,
            roundingPaise = split?.roundingPaise ?: 0L,
        )
    }
    val recordPayment: () -> Unit = recordPayment@{
        if (submitting) return@recordPayment
        submitting = true
        val payment = paymentDraft(app.fynlo.logic.Ids.newId())
        saveError = null
        onConfirm(payment, selectedAccount.name) { error ->
            if (error == null) onDismiss() else {
                submitting = false
                saveError = error
            }
        }
    }
    // Project the same dated payment the save callback uses. This also respects
    // advance, previous-period and extra interest as well as engine rounding.
    val projected = remember(borrower, payments, paymentAsOf, isValid, dateError, totalAmount, paymentPurpose,
        interestAllocationType, interestVal, principalVal, notes) {
        if (!totalAmount.isFinite() || totalAmount <= 0.0 || dateError != null ||
            (usePaise && paymentPurpose == null) || (!usePaise && (principalVal < 0 || interestVal < 0))) null else InterestPolicy.borrowerSnapshot(
            borrower, payments + paymentDraft("preview-only"), paymentAsOf)
    }
    val reviewPrincipal = paisePreview?.let { InterestEngine.paiseToRupees(it.towardPrincipal) } ?: principalVal
    val reviewInterest = paisePreview?.let { InterestEngine.paiseToRupees(it.towardInterest) } ?: interestVal
    val reviewAllocation = if (usePaise && paymentPurpose != InterestPolicy.PaymentPurpose.INTEREST_ONLY)
        InterestPolicy.CURRENT_PERIOD_INTEREST else interestAllocationType
    fun moneyForReview(v: Double) = CurrencyFormatter.exact(v, currencyCode, locale)
    val rounding = settlementRounding(paisePreview?.roundingPaise ?: 0L, currencyCode, locale)
    val reviewRows = listOf(
        "Borrower" to borrower.name, "Date" to date, "Received into" to selectedAccount.name,
        "Principal" to moneyForReview(reviewPrincipal), "Interest" to moneyForReview(reviewInterest),
        "Penalty" to (paisePreview?.penaltyPaise?.takeIf { it > 0L }?.let { moneyForReview(InterestEngine.paiseToRupees(it)) } ?: ""),
        "Rounding adjustment" to rounding,
        "Interest period" to if (reviewInterest > 0) app.fynlo.data.InterestChoice.values().firstOrNull { it.code == reviewAllocation }?.label.orEmpty() else "",
        "Advance credit" to (projected?.interestBreakdown?.paidAhead?.takeIf { it >= 0.005 }?.let { moneyForReview(it) } ?: ""),
        "Principal remaining" to moneyForReview(projected?.principalOutstanding ?: principalOutstanding),
        "Interest remaining" to moneyForReview(projected?.interestDue ?: interestOutstanding),
        "Total remaining" to moneyForReview(projected?.totalReceivable ?: totalOutstanding)
    )
    FormDialog(title = "Collect payment", subtitle = "From ${borrower.name} #${borrower.id.takeLast(6)} · ${entryDate(borrower.date)}", onDismiss = onDismiss, saving = submitting,
        footer = {
            Column {
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (warning != null) {
                    val canAcknowledge = totalAmount.isFinite() && totalAmount > 0 &&
                        (if (usePaise) paymentPurpose != InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY || totalAmount <= principalOutstanding
                         else principalVal in 0.0..principalOutstanding && interestVal >= 0)
                    PaymentNotice(warning, canAcknowledge, reviewedExcess, !submitting) { reviewedExcess = it }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.End) {
                    FormPrimaryButton(
                        review = EntryReview("Review collection", moneyForReview(totalAmount),
                            reviewRows, "Confirm collection", warning ?: ""),
                        text = if (submitting) "Saving…" else "$action ${CurrencyFormatter.exact(totalAmount, currencyCode, locale)}",
                        saving = submitting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (InterestPolicy.isFuturePaymentDate(paymentAsOf)) confirmFutureDate = true else recordPayment()
                        },
                        enabled = isValid && !submitting && dateError == null,
                    )
                }
            }
        },
    ) {
        LightDisclosure("Outstanding · " + moneyForReview(totalOutstanding)) {
        PaymentSummary(
            principalOutstanding, interestOutstanding, totalOutstanding, interestBreakdown,
            borrower.interestWaived, borrower.rate > 0, payable = false, currencyCode, locale,
        )
        }
        Spacer(Modifier.height(8.dp))
        LightDisclosure("Quick amounts") {

                // -- Auto-suggest buttons -------------------------------------
                // Interest Only: show when interest is outstanding
                if (borrower.rate > 0 && interestOutstanding > 0) {
                    FilledTonalButton(
                        onClick = {
                            if (usePaise) {
                                leanAmountPreset = "interest"
                                paymentPurpose = InterestPolicy.PaymentPurpose.INTEREST_ONLY
                                amountStr = CurrencyFormatter.wholeRupeesInput(interestOutstanding)
                            } else {
                                interestStr  = CurrencyFormatter.wholeRupeesInput(interestOutstanding)
                                principalStr = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape    = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Payments, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Interest only")
                    }
                    Spacer(Modifier.height(4.dp))
                }
                // Full Settlement: show whenever ANY amount is outstanding
                if (totalOutstanding > 0) {
                    FilledTonalButton(
                        onClick = {
                            if (usePaise) {
                                leanAmountPreset = "full"
                                paymentPurpose = InterestPolicy.PaymentPurpose.AUTOMATIC
                                amountStr = CurrencyFormatter.wholeRupeesInput(totalOutstanding)
                            } else {
                                interestStr  = CurrencyFormatter.wholeRupeesInput(interestOutstanding)
                                principalStr = CurrencyFormatter.wholeRupeesInput(principalOutstanding)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape    = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.DoneAll, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Full settlement")
                    }
                    Spacer(Modifier.height(12.dp))
                }
                }
                // -- Amount entry ---------------------------------------------
                Text(
                    if (usePaise) "Payment amount" else "Payment Breakdown",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))

                if (usePaise) {
                    FynloChoiceDropdown(
                        label = "Payment for",
                        options = InterestPolicy.PaymentPurpose.entries.map { it.label },
                        selected = paymentPurpose?.label.orEmpty(),
                        onPick = { label ->
                            paymentPurpose = InterestPolicy.PaymentPurpose.entries.first { it.label == label }
                            leanAmountPreset = null
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    LightAmount(amountStr, currencyCode, "Amount") {
                        leanAmountPreset = null
                        if (CurrencyFormatter.validPaymentText(it)) amountStr = it
                    }
                    Text(paymentPurposeHelp(paymentPurpose, totalAmount, principalOutstanding),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = principalStr,
                            onValueChange = { if (CurrencyFormatter.validPaymentText(it)) principalStr = it },
                            label = { Text("Principal") },
                            placeholder = { Text("0") },
                            prefix = { Text(CurrencyUtils.symbolFor(currencyCode)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                focusedLabelColor  = MaterialTheme.colorScheme.primary
                            ),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                        )
                        OutlinedTextField(
                            value = interestStr,
                            onValueChange = { if (CurrencyFormatter.validPaymentText(it)) interestStr = it },
                            label = { Text("Interest") },
                            placeholder = { Text("0") },
                            prefix = { Text(CurrencyUtils.symbolFor(currencyCode)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                focusedLabelColor  = MaterialTheme.colorScheme.primary
                            ),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                        )
                    }
                }

                // -- Total ----------------------------------------------------
                if (totalAmount > 0) {
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), Arrangement.End) {
                        Text("Total collecting: ",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(CurrencyFormatter.exact(totalAmount, currencyCode, locale),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = LedgerIncome)
                    }
                }
                // Lean v1: show Backend-identical allocation preview (no local invent).
                paisePreview?.let { split ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "How this payment lands",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                Text("Toward interest", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    CurrencyFormatter.exact(InterestEngine.paiseToRupees(split.towardInterest), currencyCode, locale),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                Text("Toward principal", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    CurrencyFormatter.exact(InterestEngine.paiseToRupees(split.towardPrincipal), currencyCode, locale),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (split.penaltyPaise > 0L) {
                                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                    Text("Penalty on this account", style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        CurrencyFormatter.exact(InterestEngine.paiseToRupees(split.penaltyPaise), currencyCode, locale),
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            if (rounding.isNotEmpty()) StatementLine("Rounding adjustment", rounding)
                            projected?.let { after ->
                                StatementLine("Principal remaining", moneyForReview(after.principalOutstanding))
                                StatementLine("Interest remaining", moneyForReview(after.interestDue))
                                if (after.interestBreakdown.paidAhead >= 0.005) {
                                    StatementLine("Advance credit", moneyForReview(after.interestBreakdown.paidAhead),
                                        MaterialTheme.colorScheme.primary)
                                }
                                StatementLine("Remaining outstanding after", moneyForReview(after.totalReceivable))
                                if (after.totalReceivable == 0.0) Text("Paid in full", color = LedgerIncome)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                // -- Destination account --------------------------------------
                if (usePaise && paymentPurpose == InterestPolicy.PaymentPurpose.INTEREST_ONLY) {
                    InterestPeriodSelector(interestAllocationType, { interestAllocationType = it; leanAmountPreset = null },
                        currentInterestStartDate, false, paymentAsOf)
                    Spacer(Modifier.height(12.dp))
                }
                if (!usePaise && interestVal > 0.0) {
                    InterestPeriodSelector(
                        selected = interestAllocationType,
                        onSelected = { interestAllocationType = it },
                        currentStartDate = currentInterestStartDate,
                        isDebt = false,
                        paymentDate = paymentAsOf,
                    )
                    Spacer(Modifier.height(10.dp))
                    InterestImpactPreview(
                        allocationType = interestAllocationType,
                        accrued = accruedInterest,
                        dueAfter = (accruedInterest - interestBreakdown.paid - interestVal - borrower.interestWaived).coerceAtLeast(0.0),
                        paidAheadAfter = (interestBreakdown.paid + interestVal - accruedInterest).coerceAtLeast(0.0),
                        currencyCode = currencyCode,
                    )
                    if (periodMayNeedReview) {
                        Spacer(Modifier.height(8.dp))
                        PeriodCompletionNotice()
                    }
                    Spacer(Modifier.height(12.dp))
                }

                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                    OutlinedTextField(
                        value = selectedAccount.name,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Deposit into account") },
                        supportingText = {
                            Text("${selectedAccount.type} - Balance: ${CurrencyFormatter.exact(selectedAccount.balance, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier
                            .menuAnchor(androidx.compose.material3.ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                            .fillMaxWidth(),
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                    )
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        accountOptions.forEach { acct ->
                            DropdownMenuItem(
                                text = {
                                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(when (acct.type.lowercase()) {
                                                "cash" -> Icons.Default.Wallet
                                                "upi"  -> Icons.Default.MonetizationOn
                                                else   -> Icons.Default.AccountBalance
                                            }, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.width(10.dp))
                                            Column {
                                                Text(acct.name, fontWeight = FontWeight.Medium)
                                                Text(acct.type, style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Text(CurrencyFormatter.exact(acct.balance, currencyCode, locale),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                            color = if (acct.balance >= 0) LedgerIncome else MaterialTheme.colorScheme.error)
                                    }
                                },
                                onClick = {
                                    selectedAccount = acct
                                    expanded = false
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                DatePickerField(
                    value = date,
                    onValueChange = { date = it },
                    label = "Payment Date",
                )
                if (dateError != null) {
                    Text(
                        dateError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = notes, onValueChange = { notes = it },
                    label = { Text("Notes") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                )
                if (confirmFutureDate) {
                    FynloConfirmDialog(
                        title = "Future payment date?",
                        message = "This payment is dated after today. Record it anyway?",
                        confirmText = "Record",
                        onConfirm = { confirmFutureDate = false; recordPayment() },
                        onDismiss = { confirmFutureDate = false },
                    )
                }
                // C17 (3.2.42) - both PaymentDialog action buttons gate on
                // totalAmount > 0; surface that as an inline hint when zero.
                DisabledButtonHint(if (isValid) null else "Enter an amount to continue")
    }
}

// --- Pay Debt ---------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PayDebtDialog(
    debt: Debt,
    payments: List<DebtPayment> = emptyList(),
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onConfirm: (DebtPayment, String, app.fynlo.delegate.EntryResult) -> Unit,
    currencyCode: String = "INR",
) {
    val locale = LocalLocale.current.platformLocale
    val usePaise = InterestPolicy.usesPaiseMethod(debt.intType)
    var date by remember { mutableStateOf(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"))) }
    val paymentAsOf = remember(date) {
        runCatching { DateUtils.parseInput(date) }.getOrDefault("")
            .ifBlank { java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) }
    }
    val snapshot = remember(debt, payments, paymentAsOf) {
        InterestPolicy.debtSnapshot(debt, payments, paymentAsOf)
    }
    val interestBreakdown = snapshot.interestBreakdown
    val currentInterestStartDate = remember(debt, payments, paymentAsOf) {
        app.fynlo.logic.InterestPolicy.debtCurrentInterestStartDate(debt, payments.filter { it.date <= paymentAsOf })
    }
    val accruedInterest = interestBreakdown.accrued
    val interestOutstanding = snapshot.interestDue
    val principalOutstanding = snapshot.principalOutstanding
    val totalOutstanding     = snapshot.totalPayable

    var amountStr by remember { mutableStateOf("") }
    var leanAmountPreset by remember { mutableStateOf<String?>(null) } // "full" | "interest" | null
    var paymentPurpose by remember { mutableStateOf<InterestPolicy.PaymentPurpose?>(null) }
    var principalStr by remember { mutableStateOf("") }
    var interestStr  by remember { mutableStateOf("") }
    var notes    by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var interestAllocationType by remember { mutableStateOf(InterestPolicy.CURRENT_PERIOD_INTEREST) }

    val accountOptions = if (accounts.isNotEmpty()) accounts
    else listOf(Account(id = "cash", name = "Personal Cash", type = "Cash", balance = 0.0))

    val principalVal = principalStr.toDoubleOrNull() ?: 0.0
    val interestVal  = interestStr.toDoubleOrNull()  ?: 0.0
    val amountVal    = amountStr.toDoubleOrNull() ?: 0.0
    val totalAmount  = if (usePaise) amountVal else principalVal + interestVal
    val warning = app.fynlo.logic.paymentWarning(totalAmount, totalOutstanding,
        if (!usePaise) principalVal else if (paymentPurpose == InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY) totalAmount else 0.0,
        principalOutstanding,
        if (!usePaise) interestVal else if (paymentPurpose == InterestPolicy.PaymentPurpose.INTEREST_ONLY) totalAmount else 0.0,
        interestOutstanding)
    var reviewedExcess by remember(totalAmount, principalVal, paymentPurpose, interestAllocationType, paymentAsOf,
        totalOutstanding, interestOutstanding) { mutableStateOf(false) }
    val isValid = totalAmount.isFinite() && (usePaise || (principalVal in 0.0..principalOutstanding && interestVal >= 0.0)) &&
        (warning == null || reviewedExcess) && totalAmount > 0.0 && (!usePaise || paymentPurpose != null) &&
        (paymentPurpose != InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY || totalAmount <= principalOutstanding)
    androidx.compose.runtime.LaunchedEffect(usePaise, leanAmountPreset, paymentAsOf, totalOutstanding, interestOutstanding) {
        if (!usePaise || leanAmountPreset == null) return@LaunchedEffect
        when (leanAmountPreset) {
            "full" -> if (totalOutstanding > 0.0) {
                amountStr = CurrencyFormatter.wholeRupeesInput(totalOutstanding)
            }
            "interest" -> {
                amountStr = if (interestOutstanding > 0.0) CurrencyFormatter.wholeRupeesInput(interestOutstanding) else ""
            }
        }
    }
    val paisePreview = remember(usePaise, totalAmount, debt, payments, paymentAsOf, paymentPurpose) {
        if (usePaise && totalAmount > 0.0 && paymentPurpose != null) {
            InterestPolicy.previewDebtPaymentPaise(
                debt,
                InterestEngine.rupeesToPaise(totalAmount),
                paymentAsOf,
                payments,
                purpose = paymentPurpose!!,
            )
        } else null
    }
    val periodMayNeedReview = remember(interestVal, interestOutstanding, accruedInterest, interestBreakdown.paid, usePaise) {
        if (usePaise) false else {
            val paidAheadAfter = (interestBreakdown.paid + interestVal - accruedInterest).coerceAtLeast(0.0)
            interestVal > 0.0 && (
                interestVal + 0.01 >= interestOutstanding ||
                    paidAheadAfter >= 0.005
            )
        }
    }
    val preferredAccount = remember(accountOptions) { preferredMoneyAccount(accountOptions) }
    var selectedAccount by remember(accountOptions) { mutableStateOf(preferredAccount) }
    val dateError = remember(debt.date, paymentAsOf) { InterestPolicy.paymentDateError(debt.date, paymentAsOf) }
    var confirmFutureDate by remember { mutableStateOf(false) }
    fun paymentDraft(entryId: String): DebtPayment {
        val asOf = DateUtils.parseInput(date).ifBlank { paymentAsOf }
        val split = if (usePaise) {
            InterestPolicy.previewDebtPaymentPaise(
                debt,
                InterestEngine.rupeesToPaise(totalAmount),
                asOf,
                payments,
                purpose = paymentPurpose!!,
            )
        } else null
        val finalPrincipal = split?.let { InterestEngine.paiseToRupees(it.towardPrincipal) } ?: principalVal
        val finalInterest = split?.let { InterestEngine.paiseToRupees(it.towardInterest) } ?: interestVal
        val selectedAllocation = if (usePaise && paymentPurpose != InterestPolicy.PaymentPurpose.INTEREST_ONLY)
            InterestPolicy.CURRENT_PERIOD_INTEREST else interestAllocationType
        val interestPeriod = run {
            InterestPolicy.periodRangeFor(
                selectedAllocation,
                currentInterestStartDate,
                asOf,
            )
        }
        return DebtPayment(
            id        = entryId,
            debtId    = debt.id,
            name      = debt.name,
            date      = asOf,
            type      = when {
                finalPrincipal > 0 && finalInterest > 0 -> "Both"
                finalPrincipal > 0 -> "Principal Only"
                finalInterest > 0 -> "Interest Only"
                else -> "Both"
            },
            amount    = totalAmount,
            principal = finalPrincipal,
            interest  = finalInterest,
            interestPeriodStartDate = interestPeriod.first,
            interestPeriodEndDate = interestPeriod.second,
            interestAllocationType = InterestPolicy.allocationFor(finalPrincipal, finalInterest, selectedAllocation),
            notes     = split?.let { InterestPolicy.notesWithEngineTags(notes, it) } ?: notes,
            penaltyPaise = split?.penaltyPaise ?: 0L,
            roundingPaise = split?.roundingPaise ?: 0L,
        )
    }
    val recordPayment: () -> Unit = recordPayment@{
        if (submitting) return@recordPayment
        submitting = true
        val payment = paymentDraft(app.fynlo.logic.Ids.newId())
        saveError = null
        onConfirm(payment, selectedAccount.name) { error ->
            if (error == null) onDismiss() else {
                submitting = false
                saveError = error
            }
        }
    }
    // Project the same dated payment the save callback uses. This also respects
    // advance, previous-period and extra interest as well as engine rounding.
    val projected = remember(debt, payments, paymentAsOf, isValid, dateError, totalAmount, paymentPurpose,
        interestAllocationType, interestVal, principalVal, notes) {
        if (!totalAmount.isFinite() || totalAmount <= 0.0 || dateError != null ||
            (usePaise && paymentPurpose == null) || (!usePaise && (principalVal < 0 || interestVal < 0))) null else InterestPolicy.debtSnapshot(
            debt, payments + paymentDraft("preview-only"), paymentAsOf)
    }
    val reviewPrincipal = paisePreview?.let { InterestEngine.paiseToRupees(it.towardPrincipal) } ?: principalVal
    val reviewInterest = paisePreview?.let { InterestEngine.paiseToRupees(it.towardInterest) } ?: interestVal
    val reviewAllocation = if (usePaise && paymentPurpose != InterestPolicy.PaymentPurpose.INTEREST_ONLY)
        InterestPolicy.CURRENT_PERIOD_INTEREST else interestAllocationType
    fun moneyForReview(v: Double) = CurrencyFormatter.exact(v, currencyCode, locale)
    val rounding = settlementRounding(paisePreview?.roundingPaise ?: 0L, currencyCode, locale)
    val reviewRows = listOf(
        "Lender" to debt.name, "Date" to date, "Paid from" to selectedAccount.name,
        "Principal" to moneyForReview(reviewPrincipal), "Interest" to moneyForReview(reviewInterest),
        "Penalty" to (paisePreview?.penaltyPaise?.takeIf { it > 0L }?.let { moneyForReview(InterestEngine.paiseToRupees(it)) } ?: ""),
        "Rounding adjustment" to rounding,
        "Interest period" to if (reviewInterest > 0) app.fynlo.data.InterestChoice.values().firstOrNull { it.code == reviewAllocation }?.label.orEmpty() else "",
        "Advance credit" to (projected?.interestBreakdown?.paidAhead?.takeIf { it >= 0.005 }?.let { moneyForReview(it) } ?: ""),
        "Principal remaining" to moneyForReview(projected?.principalOutstanding ?: principalOutstanding),
        "Interest remaining" to moneyForReview(projected?.interestDue ?: interestOutstanding),
        "Total remaining" to moneyForReview(projected?.totalPayable ?: totalOutstanding)
    )
    FormDialog(title = "Pay debt", subtitle = "To ${debt.name} #${debt.id.takeLast(6)} · ${entryDate(debt.date)}", onDismiss = onDismiss, saving = submitting,
        footer = {
            Column {
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (warning != null) {
                    val canAcknowledge = totalAmount.isFinite() && totalAmount > 0 &&
                        (if (usePaise) paymentPurpose != InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY || totalAmount <= principalOutstanding
                         else principalVal in 0.0..principalOutstanding && interestVal >= 0)
                    PaymentNotice(warning, canAcknowledge, reviewedExcess, !submitting) { reviewedExcess = it }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.End) {
                    FormPrimaryButton(
                        review = EntryReview("Review repayment", moneyForReview(totalAmount),
                            reviewRows, "Confirm repayment", warning ?: ""),
                        text = if (submitting) "Saving…" else "Pay ${CurrencyFormatter.exact(totalAmount, currencyCode, locale)}",
                        saving = submitting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (InterestPolicy.isFuturePaymentDate(paymentAsOf)) confirmFutureDate = true else recordPayment()
                        },
                        enabled = isValid && !submitting && dateError == null,
                    )
                }
            }
        },
    ) {
        LightDisclosure("Outstanding · " + moneyForReview(totalOutstanding)) {
        PaymentSummary(
            principalOutstanding, interestOutstanding, totalOutstanding, interestBreakdown,
            debt.interestWaived, debt.rate > 0, payable = true, currencyCode, locale,
        )
        }
        Spacer(Modifier.height(8.dp))
        LightDisclosure("Quick amounts") {

                // Auto-suggest buttons
                if (debt.rate > 0 && interestOutstanding > 0) {
                    FilledTonalButton(onClick = {
                        if (usePaise) {
                                leanAmountPreset = "interest"
                                paymentPurpose = InterestPolicy.PaymentPurpose.INTEREST_ONLY
                            amountStr = CurrencyFormatter.wholeRupeesInput(interestOutstanding)
                        } else {
                            interestStr = CurrencyFormatter.wholeRupeesInput(interestOutstanding); principalStr = ""
                        }
                    }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                        Icon(Icons.Default.Payments, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Interest only")
                    }
                    Spacer(Modifier.height(4.dp))
                }
                // Full Settlement - always show when any amount is outstanding
                if (totalOutstanding > 0) {
                    Button(onClick = {
                        if (usePaise) {
                                leanAmountPreset = "full"
                                paymentPurpose = InterestPolicy.PaymentPurpose.AUTOMATIC
                            amountStr = CurrencyFormatter.wholeRupeesInput(totalOutstanding)
                        } else {
                            interestStr  = CurrencyFormatter.wholeRupeesInput(interestOutstanding)
                            principalStr = CurrencyFormatter.wholeRupeesInput(principalOutstanding)
                        }
                    }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors()) {
                        Icon(Icons.Default.DoneAll, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        Spacer(Modifier.width(6.dp))
                        Text("Full settlement", color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Spacer(Modifier.height(4.dp))
                }

                }
                Text(
                    if (usePaise) "Payment amount" else "Payment Breakdown",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))

                if (usePaise) {
                    FynloChoiceDropdown(
                        label = "Payment for",
                        options = InterestPolicy.PaymentPurpose.entries.map { it.label },
                        selected = paymentPurpose?.label.orEmpty(),
                        onPick = { label ->
                            paymentPurpose = InterestPolicy.PaymentPurpose.entries.first { it.label == label }
                            leanAmountPreset = null
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    LightAmount(amountStr, currencyCode, "Amount") {
                        leanAmountPreset = null
                        if (CurrencyFormatter.validPaymentText(it)) amountStr = it
                    }
                    Text(paymentPurposeHelp(paymentPurpose, totalAmount, principalOutstanding),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = principalStr, onValueChange = { if (CurrencyFormatter.validPaymentText(it)) principalStr = it },
                            label = { Text("Principal") }, placeholder = { Text("0") }, prefix = { Text(CurrencyUtils.symbolFor(currencyCode)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                            colors = app.fynlo.ui.components.lightFieldColors(),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        OutlinedTextField(value = interestStr, onValueChange = { if (CurrencyFormatter.validPaymentText(it)) interestStr = it },
                            label = { Text("Interest") }, placeholder = { Text("0") }, prefix = { Text(CurrencyUtils.symbolFor(currencyCode)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.error,
                                focusedLabelColor  = MaterialTheme.colorScheme.error),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    }
                }

                if (totalAmount > 0) {
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), Arrangement.End) {
                        Text("Total paying: ", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(CurrencyFormatter.exact(totalAmount, currencyCode, locale),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.error)
                    }
                }
                paisePreview?.let { split ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "How this payment lands",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                Text("Toward interest", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    CurrencyFormatter.exact(InterestEngine.paiseToRupees(split.towardInterest), currencyCode, locale),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                Text("Toward principal", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    CurrencyFormatter.exact(InterestEngine.paiseToRupees(split.towardPrincipal), currencyCode, locale),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                            if (split.penaltyPaise > 0L) {
                                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                    Text("Penalty on this account", style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        CurrencyFormatter.exact(InterestEngine.paiseToRupees(split.penaltyPaise), currencyCode, locale),
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            if (rounding.isNotEmpty()) StatementLine("Rounding adjustment", rounding)
                            projected?.let { after ->
                                StatementLine("Principal remaining", moneyForReview(after.principalOutstanding))
                                StatementLine("Interest remaining", moneyForReview(after.interestDue))
                                if (after.interestBreakdown.paidAhead >= 0.005) {
                                    StatementLine("Advance credit", moneyForReview(after.interestBreakdown.paidAhead),
                                        MaterialTheme.colorScheme.primary)
                                }
                                StatementLine("Remaining outstanding after", moneyForReview(after.totalPayable))
                                if (after.totalPayable == 0.0) Text("Paid in full", color = LedgerIncome)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                if (usePaise && paymentPurpose == InterestPolicy.PaymentPurpose.INTEREST_ONLY) {
                    InterestPeriodSelector(interestAllocationType, { interestAllocationType = it; leanAmountPreset = null },
                        currentInterestStartDate, true, paymentAsOf)
                    Spacer(Modifier.height(12.dp))
                }
                if (!usePaise && interestVal > 0.0) {
                    InterestPeriodSelector(
                        selected = interestAllocationType,
                        onSelected = { interestAllocationType = it },
                        currentStartDate = currentInterestStartDate,
                        isDebt = true,
                        paymentDate = paymentAsOf,
                    )
                    Spacer(Modifier.height(10.dp))
                    InterestImpactPreview(
                        allocationType = interestAllocationType,
                        accrued = accruedInterest,
                        dueAfter = (accruedInterest - interestBreakdown.paid - interestVal - debt.interestWaived).coerceAtLeast(0.0),
                        paidAheadAfter = (interestBreakdown.paid + interestVal - accruedInterest).coerceAtLeast(0.0),
                        currencyCode = currencyCode,
                    )
                    if (periodMayNeedReview) {
                        Spacer(Modifier.height(8.dp))
                        PeriodCompletionNotice()
                    }
                    Spacer(Modifier.height(12.dp))
                }

                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                    OutlinedTextField(value = selectedAccount.name, onValueChange = {}, readOnly = true,
                        label = { Text("Pay from account") },
                        supportingText = {
                            Text("${selectedAccount.type} - Balance: ${CurrencyFormatter.exact(selectedAccount.balance, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier
                            .menuAnchor(androidx.compose.material3.ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                            .fillMaxWidth(),
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        accountOptions.forEach { acct ->
                            DropdownMenuItem(
                                text = {
                                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(when (acct.type.lowercase()) {
                                                "cash" -> Icons.Default.Wallet
                                                "upi"  -> Icons.Default.MonetizationOn
                                                else   -> Icons.Default.AccountBalance
                                            }, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.width(10.dp))
                                            Column {
                                                Text(acct.name, fontWeight = FontWeight.Medium)
                                                Text(acct.type, style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Text(CurrencyFormatter.exact(acct.balance, currencyCode, locale),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                            color = if (acct.balance >= 0) LedgerIncome else MaterialTheme.colorScheme.error)
                                    }
                                },
                                onClick = {
                                    selectedAccount = acct
                                    expanded = false
                                })
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                DatePickerField(
                    value = date,
                    onValueChange = { date = it },
                    label = "Payment Date",
                )
                if (dateError != null) {
                    Text(
                        dateError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(value = notes, onValueChange = { notes = it },
                    label = { Text("Notes") }, modifier = Modifier.fillMaxWidth(),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                if (confirmFutureDate) {
                    FynloConfirmDialog(
                        title = "Future payment date?",
                        message = "This payment is dated after today. Record it anyway?",
                        confirmText = "Record",
                        onConfirm = { confirmFutureDate = false; recordPayment() },
                        onDismiss = { confirmFutureDate = false },
                    )
                }
    }
}

private fun paymentPurposeHelp(purpose: InterestPolicy.PaymentPurpose?, amount: Double, principal: Double): String =
    when (purpose) {
        InterestPolicy.PaymentPurpose.INTEREST_ONLY -> "The whole amount is interest. Principal will not change."
        InterestPolicy.PaymentPurpose.PRINCIPAL_ONLY -> if (amount > principal)
            "This exceeds the remaining principal. Reduce the amount." else "Only principal will reduce. Unpaid interest remains due."
        InterestPolicy.PaymentPurpose.AUTOMATIC -> "Pays interest due first, then reduces principal. Check the amounts below."
        null -> "Choose what this payment is for before saving."
    }

@Composable
private fun InterestPeriodSelector(
    selected: String,
    onSelected: (String) -> Unit,
    currentStartDate: String,
    isDebt: Boolean,
    paymentDate: String,
) {
    val previousMonth = java.time.LocalDate.parse(paymentDate).minusMonths(1)
        .format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy"))
    val options = listOf(
        InterestPolicy.CURRENT_PERIOD_INTEREST to "Current interest",
        InterestPolicy.OLD_PERIOD_INTEREST to "$previousMonth interest (settled)",
        InterestPolicy.ADVANCE_INTEREST to "Paid in advance",
        InterestPolicy.EXTRA_INTEREST to "Extra interest",
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FynloChoiceDropdown(label = "Interest for", options = options.map { it.second },
            selected = options.firstOrNull { it.first == selected }?.second.orEmpty(),
            onPick = { label -> onSelected(options.first { it.second == label }.first) })
        val help = when (selected) {
            InterestPolicy.OLD_PERIOD_INTEREST -> "Marks $previousMonth interest as settled. Interest continues from the first of this month. Principal stays unchanged."
            InterestPolicy.ADVANCE_INTEREST -> "Covers interest due first. Only the surplus becomes credit for future interest."
            InterestPolicy.EXTRA_INTEREST -> "Shows separately. Current interest due stays unchanged."
            else -> "Uses this against interest due from ${entryDate(currentStartDate)}."
        }
        Text(help, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InterestImpactPreview(
    allocationType: String,
    accrued: Double,
    dueAfter: Double,
    paidAheadAfter: Double,
    currencyCode: String,
) {
    val locale = LocalLocale.current.platformLocale
    val affectsCurrentPeriod = allocationType in setOf(
        InterestPolicy.CURRENT_PERIOD_INTEREST,
        InterestPolicy.ADVANCE_INTEREST,
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text("Interest built up", style = MaterialTheme.typography.labelSmall)
                Text(CurrencyFormatter.exact(accrued, currencyCode, locale), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
            }
            if (affectsCurrentPeriod) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text("Interest due after save", style = MaterialTheme.typography.labelSmall)
                    Text(CurrencyFormatter.exact(dueAfter, currencyCode, locale), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
                }
                if (paidAheadAfter >= 0.005) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                        Text("Paid ahead after save", style = MaterialTheme.typography.labelSmall)
                        Text(CurrencyFormatter.exact(paidAheadAfter, currencyCode, locale), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = LedgerIncome)
                    }
                }
            } else {
                Text(
                    "This amount stays in payment history and will not change interest due now.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PeriodCompletionNotice() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = LedgerPending.copy(alpha = 0.12f),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Check this interest payment",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = LedgerPending,
            )
            Text(
                "If it fully covers interest due, pays ahead, or belongs to an older period, choose the right option here. Loan and debt dates are never changed silently.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// A whole-rupee waiver may round up, but only the actual unpaid interest can be waived.
internal fun waiverToApply(amount: Double, outstanding: Double): Double? {
    if (!amount.isFinite() || !outstanding.isFinite() || amount <= 0.0 || outstanding <= 0.0) return null
    return when {
        amount <= outstanding -> amount
        amount == kotlin.math.ceil(outstanding) -> outstanding
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaiveInterestDialog(
    title: String,
    subtitle: String,
    maxWaivable: Double,
    onDismiss: () -> Unit,
    onConfirm: (Double, String) -> Unit,
    currencyCode: String = "INR",
) {
    val locale = LocalLocale.current.platformLocale
    var amountText by remember(maxWaivable) { mutableStateOf(CurrencyFormatter.wholeRupeesInput(maxWaivable)) }
    var reason by remember { mutableStateOf("Grace period waived") }
    var submitting by remember { mutableStateOf(false) }
    val amount = amountText.toDoubleOrNull() ?: 0.0
    val waiver = waiverToApply(amount, maxWaivable)
    val isValid = waiver != null

    FormDialog(title = title, subtitle = subtitle, onDismiss = onDismiss,
        footer = {
            Column {
                FormPrimaryButton(
                    text = "Waive interest", saving = submitting,
                    review = EntryReview("Review waiver",
                        CurrencyFormatter.exact(waiver ?: 0.0, currencyCode, locale),
                        listOf("For" to subtitle, "Reason" to reason,
                            "Remaining interest" to CurrencyFormatter.exact((maxWaivable - (waiver ?: 0.0)).coerceAtLeast(0.0), currencyCode, locale)),
                        "Confirm waiver", "Principal stays the same. No payment is recorded."),
                        onClick = {
                            if (submitting || waiver == null) return@FormPrimaryButton
                            submitting = true
                            onConfirm(waiver, reason)
                        },
                        enabled = isValid && !submitting,
                )
                DisabledButtonHint(
                    when {
                        maxWaivable <= 0.0 -> "No unpaid interest to waive"
                        amount <= 0.0 -> "Enter an amount to continue"
                        !isValid -> "Reduce the amount to unpaid interest"
                        else -> null
                    }
                )
            }
        },
    ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = LedgerIncome.copy(alpha = 0.10f),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Available to waive", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            CurrencyFormatter.exact(maxWaivable, currencyCode, locale),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = LedgerIncome,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))

                LightAmount(amountText, currencyCode, "Waiver amount") {
                    if (CurrencyFormatter.validPaymentText(it)) amountText = it
                }
                if (waiver != null && waiver < amount) {
                    Text(
                        "Only the unpaid interest of ${CurrencyFormatter.exact(waiver, currencyCode, locale)} will be waived.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("Reason") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                )
                Spacer(Modifier.height(22.dp))

    }
}

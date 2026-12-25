package app.fynlo.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.InterestChoice
import app.fynlo.data.reviewInterest
import app.fynlo.data.model.*
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.DateUtils
import app.fynlo.logic.InterestPolicy as P

@Composable
internal fun HistoricalInterest(vm: FinanceViewModel, code: String, start: String,
    loan: Payment? = null, debt: DebtPayment? = null) {
    val paid = loan?.date ?: requireNotNull(debt).date
    val owner = loan?.loanId ?: requireNotNull(debt).debtId
    val original = loan?.amount ?: requireNotNull(debt).amount
    val part = if (loan != null) P.paymentInterestAmount(loan) else P.debtPaymentInterestAmount(requireNotNull(debt))
    val project = loan?.projectId ?: requireNotNull(debt).projectId
    val person = loan?.name ?: requireNotNull(debt).name
    var open by remember(loan, debt, start) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    FilledTonalButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("Review interest · " + DateUtils.formatToDisplay(paid) + " · " + CurrencyFormatter.exact(part, code))
    }
    if (!open) return
    var choice by remember { mutableStateOf<InterestChoice?>(null) }
    val suggested = remember(paid, loan, debt) {
        val defaults = P.periodRangeFor(P.OLD_PERIOD_INTEREST, start, paid)
        val first = loan?.interestPeriodStartDate ?: debt?.interestPeriodStartDate.orEmpty()
        val last = loan?.interestPeriodEndDate ?: debt?.interestPeriodEndDate.orEmpty()
        if (first.isNotBlank() && last.isNotBlank() && first <= last && last <= paid) first to last else defaults
    }
    var from by remember { mutableStateOf(DateUtils.formatToDisplay(suggested.first)) }
    var to by remember { mutableStateOf(DateUtils.formatToDisplay(suggested.second)) }
    val selected = choice
    val dates = runCatching { selected?.dates(start, paid, DateUtils.parseInput(from), DateUtils.parseInput(to)) }
    FormDialog(title = "Review payment", subtitle = person, onDismiss = { open = false },
        footer = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = { open = false }) { Text("Decide later") }
                FormPrimaryButton("Review change", {
                    val next = selected ?: return@FormPrimaryButton
                    val range = dates.getOrNull() ?: return@FormPrimaryButton
                    if (vm.currentProjectId.value == project && !vm.isPrivacyMode.value) {
                        open = false
                        vm.bookRepairDelegate.preview(next.label) {
                            reviewInterest(project, owner, start, loan, debt, next, range.first, range.second)
                        }
                    }
                }, enabled = selected != null && dates.isSuccess)
            }
        }) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Original payment", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Text(CurrencyFormatter.exact(original, code), style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold)
            Text(DateUtils.formatToDisplay(paid) + "  ·  Interest " + CurrencyFormatter.exact(part, code),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
        FormSectionLabel("Which period does this interest cover?")
        Spacer(Modifier.height(8.dp))
        LightGroup {
            Column(Modifier.selectableGroup()) {
                InterestChoice.values().forEachIndexed { index, item ->
                    if (index != 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .5f))
                    Row(Modifier.fillMaxWidth().selectable(item == selected, role = Role.RadioButton,
                        onClick = { choice = item }).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.label, style = MaterialTheme.typography.titleMedium)
                            Text(item.explanation, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        RadioButton(selected == item, onClick = null, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (selected == InterestChoice.EARLIER) {
            DatePickerField(from, { from = it }, "Period starts")
            Spacer(Modifier.height(8.dp))
            DatePickerField(to, { to = it }, "Period ends")
        } else if (selected == InterestChoice.CURRENT || selected == InterestChoice.AHEAD) {
            LightGroup { LightPair("Current period starts", DateUtils.formatToDisplay(start)) }
        }
        if (dates.isFailure) Text(dates.exceptionOrNull()?.message ?: "Check the dates", color = colors.error)
        else if (selected == InterestChoice.EARLIER) {
            val end = dates.getOrNull()?.second
            if (end != null && end >= start) {
                val next = java.time.LocalDate.parse(end).plusDays(1).toString()
                Text("This settles the period in full. Interest will run from " +
                    DateUtils.formatToDisplay(next) + ". For a partial payment, check Current period instead.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, modifier = Modifier.padding(12.dp))
            }
        }
        Text("Only the interest classification changes. The payment amount, account and principal stay the same.",
            Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

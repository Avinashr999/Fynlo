package app.fynlo.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.Wallet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.Account
import app.fynlo.data.model.Debt
import app.fynlo.data.model.Person
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.CurrencyUtils
import app.fynlo.logic.DateUtils
import app.fynlo.ui.theme.Emerald500
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddDebtDialog(
    viewModel: FinanceViewModel,
    onDismiss: () -> Unit,
    onConfirm: (Debt, String, app.fynlo.delegate.EntryResult) -> Unit,
    initialDebt: Debt?= null,
    initialDestinationAccountName: String = "",
    currencyCode: String = "INR",
) {
    val people   by viewModel.people.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val locale = LocalLocale.current.platformLocale

    var selectedPerson  by remember { mutableStateOf<Person?>(null) }
    var personExpanded  by remember { mutableStateOf(false) }
    var customLenderName by remember { mutableStateOf(initialDebt?.name ?: "") }
    var useCustomName   by remember { mutableStateOf(initialDebt != null) }

    // v3.3.0: exact stored values on edit; whole rupees for new debts (matches the loan form).
    var amount   by remember { mutableStateOf(CurrencyFormatter.plainInput(initialDebt?.amount ?: 0.0)) }
    var rate     by remember { mutableStateOf(CurrencyFormatter.plainInput(initialDebt?.rate ?: 0.0)) }
    val amountAllowsPaise = remember { amount.contains('.') }
    // Tenure is hidden in lean v1; keep any stored value unchanged on save.
    val tenure = initialDebt?.tenure ?: 0
    var date     by remember { mutableStateOf(initialDebt?.date?.let { DateUtils.formatToDisplay(it) } ?: java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"))) }
    var due      by remember { mutableStateOf(initialDebt?.due?.let { DateUtils.formatToDisplay(it) } ?: "") }
    var notes    by remember { mutableStateOf(initialDebt?.notes ?: "") }

    // Actual account dropdown
    val accountOptions = if (accounts.isNotEmpty()) accounts
    else listOf(Account(id = "cash", name = "Personal Cash", type = "Cash", balance = 0.0))
    var selectedAccount  by remember(accountOptions, initialDebt?.id, initialDestinationAccountName) {
        mutableStateOf(
            accountOptions.firstOrNull { it.name == initialDestinationAccountName }
                ?: accountOptions.first()
        )
    }
    var expandedDest     by remember { mutableStateOf(false) }

    var expandedIntType  by remember { mutableStateOf(false) }
    val leanInterestTypes = listOf("Simple Interest", "Reducing Balance", "Compound Interest")
    val interestTypes = remember(initialDebt?.intType) {
        val t = initialDebt?.intType
        if (t == "Both") leanInterestTypes + "Both" else leanInterestTypes
    }
    var selectedIntType  by remember { mutableStateOf(initialDebt?.intType ?: "Simple Interest") }
    var compoundFrequency by remember {
        mutableStateOf(app.fynlo.logic.InterestEngine.normalizeCompoundFrequency(initialDebt?.compoundFrequency))
    }
    var stopInterestAfterDue by remember { mutableStateOf(initialDebt?.stopInterestAfterDue ?: false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var submitting       by remember(initialDebt?.id) { mutableStateOf(false) }

    val lenderName = if (useCustomName) customLenderName else selectedPerson?.name ?: ""
    val isValid    = lenderName.isNotBlank() && (amount.toDoubleOrNull() ?: 0.0) > 0.0

    FormDialog(title = if (initialDebt == null) "New debt" else "Edit debt", onDismiss = onDismiss, saving = submitting,
        footer = {
            Column {
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FormPrimaryButton(
                    review = if (initialDebt != null) null else EntryReview("Review debt",
                        CurrencyFormatter.exact(amount.toDoubleOrNull() ?: 0.0, currencyCode),
                        listOf("Lender" to lenderName, "Received into" to selectedAccount.name,
                            "Debt date" to date, "Due date" to due, "Interest" to selectedIntType,
                            "Rate" to (rate.ifBlank { "0" } + "%")), "Confirm debt"),
                    saving = submitting,
                    text = if (submitting) "Saving…" else if (initialDebt == null) "Add debt" else "Save changes",
                    onClick = {
                        if (submitting) return@FormPrimaryButton
                        submitting = true
                        val now = System.currentTimeMillis()
                        val finalId = initialDebt?.id?.takeIf { it.isNotBlank() } ?: app.fynlo.logic.Ids.newId()
                        val debt = (initialDebt ?: Debt(
                            id = finalId,
                            name = lenderName,
                            amount = 0.0,
                            rate = 0.0,
                            date = DateUtils.parseInput(date),
                        )).copy(
                            id = finalId,
                            name = lenderName,
                            amount = amount.toDoubleOrNull() ?: 0.0,
                            rate = rate.toDoubleOrNull() ?: 0.0,
                            date = DateUtils.parseInput(date),
                            due = if (due.isNotEmpty()) DateUtils.parseInput(due) else "",
                            tenure = tenure,
                            notes = notes,
                            status = initialDebt?.status ?: "Active",
                            stopInterestAfterDue = stopInterestAfterDue,
                            type = initialDebt?.type ?: "Friend / Family",
                            intType = selectedIntType,
                            compoundFrequency = if (selectedIntType == "Compound Interest") compoundFrequency
                                else app.fynlo.logic.InterestEngine.normalizeCompoundFrequency(initialDebt?.compoundFrequency),
                            updatedAt = now,
                            createdAt = initialDebt?.createdAt ?: now,
                        )
                        saveError = null
                        onConfirm(debt, selectedAccount.name) { error ->
                            if (error == null) onDismiss() else {
                                saveError = error
                                submitting = false
                            }
                        }
                    },
                    enabled = isValid && !submitting,
                )
                // C17 (3.2.42) - disabled-button hint.
                val debtDisabledReason: String?= when {
                    lenderName.isBlank() -> "Enter the lender's name to continue"
                    (amount.toDoubleOrNull() ?: 0.0) <= 0.0 -> "Enter the borrowed amount to continue"
                    else                 -> null
                }
                DisabledButtonHint(debtDisabledReason)
            }
        },
    ) {
                // -- Amount hero (same as the loan form) --------------------
                AmountHero(amount, currencyCode, amountAllowsPaise) { amount = it }
                Spacer(Modifier.height(24.dp))

                // -- Lender selection -------------------------------------
                if (!useCustomName) {
                    ExposedDropdownMenuBox(expanded = personExpanded, onExpandedChange = { personExpanded = !personExpanded }) {
                        OutlinedTextField(
                            value = selectedPerson?.name ?: "Select from Contacts",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Lender") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = personExpanded) },
                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                            colors = app.fynlo.ui.components.lightFieldColors(),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                        )
                        ExposedDropdownMenu(expanded = personExpanded, onDismissRequest = { personExpanded = false }) {
                            people.forEach { person ->
                                DropdownMenuItem(
                                    text = { Text(person.name) },
                                    onClick = { selectedPerson = person; personExpanded = false }
                                )
                            }
                        }
                    }
                    TextButton(onClick = { useCustomName = true }) {
                        Text("Type lender name manually instead", style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    OutlinedTextField(
                        value = customLenderName,
                        onValueChange = { customLenderName = it },
                        label = { Text("Lender Name") },
                        placeholder = { Text("e.g. SBI Bank, Relative name") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                    )
                    TextButton(onClick = { useCustomName = false; customLenderName = "" }) {
                        Text("Pick from Contacts instead", style = MaterialTheme.typography.labelSmall)
                    }
                }

                Spacer(Modifier.height(4.dp))

                // -- Deposit to account (actual accounts) ------------------
                ExposedDropdownMenuBox(expanded = expandedDest, onExpandedChange = { expandedDest = !expandedDest }) {
                        OutlinedTextField(
                            value = selectedAccount.name,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Received into Account") },
                            supportingText = {
                                Text("${selectedAccount.type} - Balance: ${CurrencyFormatter.exact(selectedAccount.balance, currencyCode, locale)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedDest) },
                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                            colors = app.fynlo.ui.components.lightFieldColors(),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                        )
                        ExposedDropdownMenu(expanded = expandedDest, onDismissRequest = { expandedDest = false }) {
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
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = { selectedAccount = acct; expandedDest = false }
                                )
                            }
                        }
                    }
                Spacer(Modifier.height(8.dp))

                Spacer(Modifier.height(12.dp))
                // -- Interest type -----------------------------------------
                // C12 (3.2.25) - display labels routed through
                // `InterestEngine.label(...)` so "Both" renders as "SI + CI"
                // per audit fix #9. Stored value (`selectedIntType`) stays
                // raw - DB schema and InterestEngine branch on the raw form.
                ExposedDropdownMenuBox(expanded = expandedIntType, onExpandedChange = { expandedIntType = !expandedIntType }) {
                    OutlinedTextField(value = app.fynlo.logic.InterestEngine.label(selectedIntType, compoundFrequency), onValueChange = {}, readOnly = true,
                        label = { Text("Interest Type") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedIntType) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    ExposedDropdownMenu(expanded = expandedIntType, onDismissRequest = { expandedIntType = false }) {
                        interestTypes.forEach { t ->
                            DropdownMenuItem(
                                text = { Text(app.fynlo.logic.InterestEngine.label(t, compoundFrequency)) },
                                onClick = { selectedIntType = t; expandedIntType = false },
                            )
                        }
                    }
                }

                if (selectedIntType == "Compound Interest") {
                    Spacer(Modifier.height(10.dp))
                    CompoundFrequencyPicker(compoundFrequency) { compoundFrequency = it }
                }
                Spacer(Modifier.height(16.dp))
                LendSoftField(rate, "Annual interest rate (%)", KeyboardType.Decimal) { rate = decimalOnly(it) }
                Spacer(Modifier.height(12.dp))
                DatePickerField(value = date, onValueChange = { date = it }, label = "Borrowed date")
                Spacer(Modifier.height(12.dp))
                DatePickerField(value = due, onValueChange = { due = it }, label = "Due date", optional = true)
                Spacer(Modifier.height(12.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Stop interest after due date", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                            Text(
                                "Use when lender gives grace time and you do not want extra interest after the due date.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = stopInterestAfterDue, onCheckedChange = { stopInterestAfterDue = it })
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = notes, onValueChange = { notes = it },
                    label = { Text("Notes / Purpose") }, modifier = Modifier.fillMaxWidth(),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))

                Spacer(Modifier.height(24.dp))

    }
}

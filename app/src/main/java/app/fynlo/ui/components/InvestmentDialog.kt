package app.fynlo.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.Wallet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.data.model.Account
import app.fynlo.data.model.Debt
import app.fynlo.data.model.Investment
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.CurrencyUtils
import app.fynlo.logic.DateUtils
import java.util.*
import app.fynlo.ui.theme.*

// ─── What the caller receives on confirm ────────────────────────────────────

data class InvestmentSaveRequest(
    val investment: Investment,
    val sourceType: String,        // "account" | "existing_debt" | "new_loan"
    val sourceAccountName: String = "",
    val sourceAccountId: String = "",
    val sourceDebt: Debt?= null,  // existing debt selected
    val newLoan: Debt?= null      // auto-created if sourceType = "new_loan"
)

// ─── Source types ────────────────────────────────────────────────────────────

private val SOURCE_ACCOUNT       = "account"
private val SOURCE_EXISTING_DEBT = "existing_debt"
private val SOURCE_NEW_LOAN      = "new_loan"

// ─── Dialog ──────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddInvestmentDialog(
    accounts: List<Account> = emptyList(),
    debts: List<Debt> = emptyList(),
    currencyCode: String = "INR",
    onDismiss: () -> Unit,
    onConfirm: (InvestmentSaveRequest, app.fynlo.delegate.EntryResult) -> Unit,
    onSplit: (() -> Unit)? = null,
    initialInvestment: Investment?= null
) {
    val currencySymbol = CurrencyUtils.symbolFor(currencyCode)
    val isNew = initialInvestment == null || initialInvestment.id.isBlank()

    var name     by remember { mutableStateOf(initialInvestment?.name     ?: "") }
    var amount   by remember { mutableStateOf(initialInvestment?.invested?.let { if (it > 0) CurrencyFormatter.input(it) else "" } ?: "") }
    var date     by remember { mutableStateOf(initialInvestment?.date?.let { DateUtils.formatToDisplay(it) } ?: java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"))) }
    var type     by remember { mutableStateOf(initialInvestment?.type     ?: "Stocks") }
    var notes    by remember { mutableStateOf(initialInvestment?.notes    ?: "") }
    val submission = remember(initialInvestment?.id) { EntrySubmission() }
    val submitting = submission.saving
    fun save(request: InvestmentSaveRequest) = submission.submit(onDismiss) { done -> onConfirm(request, done) }

    val investTypes = listOf("Stocks", "Mutual Funds", "Gold", "Fixed Deposit", "Business", "Real Estate", "Crypto", "Other")
    var typeExpanded by remember { mutableStateOf(false) }

    // ── Funding source state (only for new investments) ──────────────────────
    var sourceType by remember(initialInvestment?.id) {
        mutableStateOf(initialInvestment?.sourceType?.takeIf { it.isNotBlank() } ?: SOURCE_ACCOUNT)
    }
    var sourceExpanded by remember { mutableStateOf(false) }
    fun sourceLabel(value: String): String = when (value) {
        SOURCE_EXISTING_DEBT -> "Existing loan"
        SOURCE_NEW_LOAN -> "New loan"
        else -> "From account"
    }

    // Account picker
    val activeAccounts = accounts
    var selectedAccount by remember(activeAccounts, initialInvestment?.id, initialInvestment?.fundingSource) {
        mutableStateOf(
            activeAccounts.firstOrNull { it.name == initialInvestment?.fundingSource }
                ?: activeAccounts.firstOrNull { it.name.equals("Personal Cash", ignoreCase = true) }
                ?: activeAccounts.firstOrNull { it.type.equals("Cash", ignoreCase = true) && !it.name.contains("petty", ignoreCase = true) }
                ?: activeAccounts.firstOrNull()
        )
    }
    var accountExpanded by remember { mutableStateOf(false) }

    // Existing debt picker
    val activeDebts = debts.filter { it.status == "Active" }
    var selectedDebt by remember(activeDebts, initialInvestment?.id, initialInvestment?.linkedDebtId, initialInvestment?.fundingSource) {
        mutableStateOf(
            activeDebts.singleOrNull { it.id.isNotBlank() && it.id == initialInvestment?.linkedDebtId &&
                it.projectId == initialInvestment.projectId }
        )
    }
    var debtExpanded by remember { mutableStateOf(false) }

    // New loan fields
    var lenderName   by remember { mutableStateOf("") }
    var loanAmount   by remember { mutableStateOf("") }
    var customLoanAmount by remember { mutableStateOf(false) }
    var loanRate     by remember { mutableStateOf("") }
    var loanIntType  by remember { mutableStateOf("Simple Interest") }
    var loanDue      by remember { mutableStateOf("") }
    var loanTypeExpanded by remember { mutableStateOf(false) }

    // Keep loanAmount in sync with invested amount when user types
    LaunchedEffect(amount) {
        if (!customLoanAmount) loanAmount = amount
    }

    val amountDouble = amount.toDoubleOrNull() ?: 0.0
    // C17 (3.2.42) — compute the disabled reason first; canSave just checks
    // the reason for null. Lets us surface which field is missing inline.
    val disabledReason: String?= when {
        name.isBlank()        -> "Enter an investment name to continue"
        amountDouble <= 0.0   -> "Enter the invested amount to continue"
        sourceType == SOURCE_ACCOUNT && selectedAccount == null && activeAccounts.isNotEmpty() ->
            "Pick a source account to continue"
        sourceType == SOURCE_EXISTING_DEBT && selectedDebt == null ->
            "Pick the debt that funded this investment"
        sourceType == SOURCE_NEW_LOAN && lenderName.isBlank() ->
            "Enter the lender's name to continue"
        isNew && sourceType == SOURCE_NEW_LOAN && loanAmount.toDoubleOrNull() != amountDouble ->
            "For unused borrowing, record the full deposit in Debts first. For partial financing, choose Split across funding sources."
        else -> null
    }
    val canSave = disabledReason == null

    FormDialog(
        title = if (isNew) "Add Investment" else "Edit Investment",
        onDismiss = onDismiss,
        saving = submitting,
        footer = {
            Column {
                submission.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    FormPrimaryButton(
                        review = if (!isNew) null else EntryReview("Review investment",
                            app.fynlo.logic.CurrencyFormatter.exact(amountDouble, currencyCode),
                            listOf("Asset" to name.trim(), "Type" to type, "Date" to date,
                                "Funding" to sourceLabel(sourceType), "Source" to when (sourceType) {
                                    SOURCE_ACCOUNT -> selectedAccount?.name.orEmpty()
                                    SOURCE_EXISTING_DEBT -> selectedDebt?.name.orEmpty()
                                    SOURCE_NEW_LOAN -> lenderName
                                    else -> ""
                                }), "Confirm investment",
                            if (sourceType == SOURCE_NEW_LOAN) "This also creates a loan for the invested amount." else ""),
                        saving = submitting,
                        text = if (submitting) "Saving…" else if (isNew) "Save investment" else "Update",
                        onClick = {
                            if (!submitting) {
                                val now = System.currentTimeMillis()
                                val parsedDate = DateUtils.parseInput(date)
                                val finalId = initialInvestment?.id?.takeIf { it.isNotBlank() } ?: app.fynlo.logic.Ids.newId()
                                val investment = (initialInvestment ?: Investment(
                                    id = finalId,
                                    name = name.trim(),
                                    type = type,
                                    invested = 0.0,
                                    currentVal = amountDouble,
                                    date = parsedDate,
                                )).copy(
                                    id = finalId,
                                    name = name.trim(),
                                    type = type,
                                    invested = amountDouble,
                                    currentVal = if (isNew) amountDouble else initialInvestment.currentVal,
                                    date = parsedDate,
                                    notes = notes.trim(),
                                    sourceType = if (isNew) "" else sourceType,
                                    fundingSource = when {
                                        !isNew && sourceType == SOURCE_ACCOUNT -> selectedAccount?.name.orEmpty()
                                        !isNew && sourceType == SOURCE_EXISTING_DEBT -> selectedDebt?.name.orEmpty()
                                        else -> initialInvestment?.fundingSource.orEmpty()
                                    },
                                    linkedDebtId = when {
                                        !isNew && sourceType == SOURCE_EXISTING_DEBT -> selectedDebt?.id.orEmpty()
                                        !isNew && sourceType == SOURCE_ACCOUNT -> ""
                                        else -> initialInvestment?.linkedDebtId.orEmpty()
                                    },
                                    updatedAt = now,
                                    createdAt = initialInvestment?.createdAt ?: now,
                                )

                                if (!isNew) {
                                    save(
                                        InvestmentSaveRequest(
                                            investment = investment,
                                            sourceType = sourceType,
                                            sourceAccountName = selectedAccount?.name.orEmpty(),
                                            sourceAccountId = selectedAccount?.id.orEmpty(),
                                            sourceDebt = selectedDebt,
                                        )
                                    )
                                } else {
                                    val req = when (sourceType) {
                                        SOURCE_ACCOUNT -> InvestmentSaveRequest(
                                            investment = investment,
                                            sourceType = SOURCE_ACCOUNT,
                                            sourceAccountName = selectedAccount?.name ?: "Cash",
                                            sourceAccountId = selectedAccount?.id ?: ""
                                        )
                                        SOURCE_EXISTING_DEBT -> InvestmentSaveRequest(
                                            investment = investment,
                                            sourceType = SOURCE_EXISTING_DEBT,
                                            sourceDebt = selectedDebt
                                        )
                                        SOURCE_NEW_LOAN -> {
                                            val loanAmt = loanAmount.toDoubleOrNull() ?: amountDouble
                                            val newDebt = Debt(
                                                id      = app.fynlo.logic.Ids.newId(),
                                                name    = lenderName.trim(),
                                                type    = "Bank / NBFC Loan",
                                                amount  = loanAmt,
                                                rate    = loanRate.toDoubleOrNull() ?: 0.0,
                                                intType = loanIntType,
                                                date    = parsedDate,
                                                due     = DateUtils.parseInput(loanDue).takeIf { loanDue.isNotBlank() } ?: "",
                                                notes   = "Auto-created: funded investment in ${name.trim()}"
                                            )
                                            InvestmentSaveRequest(investment = investment, sourceType = SOURCE_NEW_LOAN, newLoan = newDebt)
                                        }
                                        else -> InvestmentSaveRequest(investment, sourceType = "")
                                    }
                                    save(req)
                                }
                            }
                        },
                        enabled = canSave && !submitting,
                    )
                DisabledButtonHint(disabledReason)
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
                FormSectionLabel("Investment")
                LightGroup {

                // Asset name
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Asset Name") },
                    placeholder = { Text("e.g. HDFC Nifty ETF, SGB 2025…") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                )

                // Asset type
                ExposedDropdownMenuBox(expanded = typeExpanded, onExpandedChange = { typeExpanded = !typeExpanded }) {
                    OutlinedTextField(
                        value = type, onValueChange = {}, readOnly = true,
                        label = { Text("Asset Type") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = typeExpanded) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                    )
                    ExposedDropdownMenu(expanded = typeExpanded, onDismissRequest = { typeExpanded = false }) {
                        investTypes.forEach { t ->
                            DropdownMenuItem(text = { Text(t) }, onClick = { type = t; typeExpanded = false })
                        }
                    }
                }

                }
                LightGroup {
                    LightAmount(amount, currencyCode, "Amount invested") {
                        amount = it.filter { ch -> ch.isDigit() || ch == '.' }
                    }
                }
                DatePickerField(value = date, onValueChange = { date = it }, label = "Investment date")
                LightDisclosure("Add a note", notes.isNotBlank()) {
                OutlinedTextField(
                    value = notes, onValueChange = { notes = it },
                    label = { Text("Notes (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                )
                }
                run {
                    FormSectionLabel("Funding source")
                if (isNew && onSplit != null) OutlinedButton(onSplit) { Text("Split across funding sources") }

                    ExposedDropdownMenuBox(
                        expanded = sourceExpanded,
                        onExpandedChange = { sourceExpanded = !sourceExpanded },
                    ) {
                        OutlinedTextField(
                            value = sourceLabel(sourceType),
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Funding source") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sourceExpanded) },
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                                .fillMaxWidth(),
                            colors = app.fynlo.ui.components.lightFieldColors(),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                        )
                        ExposedDropdownMenu(
                            expanded = sourceExpanded,
                            onDismissRequest = { sourceExpanded = false },
                        ) {
                            val sourceOptions = if (isNew) {
                                listOf(SOURCE_ACCOUNT, SOURCE_EXISTING_DEBT, SOURCE_NEW_LOAN)
                            } else {
                                listOf(SOURCE_ACCOUNT, SOURCE_EXISTING_DEBT)
                            }
                            sourceOptions.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(sourceLabel(option)) },
                                    onClick = {
                                        sourceType = option
                                        sourceExpanded = false
                                    },
                                )
                            }
                        }
                    }

                    // ── Account picker ────────────────────────────────────────
                    if (sourceType == SOURCE_ACCOUNT) {
                        if (activeAccounts.isEmpty()) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Info, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(8.dp))
                                    Text("No accounts set up yet. Add accounts first for full money tracking.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        } else {
                            ExposedDropdownMenuBox(expanded = accountExpanded, onExpandedChange = { accountExpanded = !accountExpanded }) {
                                OutlinedTextField(
                                    value = selectedAccount?.name ?: "",
                                    onValueChange = {}, readOnly = true,
                                    label = { Text("Deduct from which account?") },
                                    supportingText = selectedAccount?.let { acct ->
                                        { Text("${acct.type}  •  Balance: ${CurrencyFormatter.exact(acct.balance, currencyCode)}", style = MaterialTheme.typography.labelSmall) }
                                    },
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = accountExpanded) },
                                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                                    colors = app.fynlo.ui.components.lightFieldColors(),
                                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                )
                                ExposedDropdownMenu(expanded = accountExpanded, onDismissRequest = { accountExpanded = false }) {
                                    activeAccounts.forEach { acct ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(
                                                            when (acct.type.lowercase()) { "cash" -> Icons.Default.Wallet; "upi" -> Icons.Default.MonetizationOn; else -> Icons.Default.AccountBalance },
                                                            null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary
                                                        )
                                                        Spacer(Modifier.width(10.dp))
                                                        Column {
                                                            Text(acct.name, fontWeight = FontWeight.Medium)
                                                            Text(acct.type, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                        }
                                                    }
                                                    Text(
                                                        CurrencyFormatter.exact(acct.balance, currencyCode),
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = if (acct.balance >= 0) Emerald500 else MaterialTheme.colorScheme.error
                                                    )
                                                }
                                            },
                                            onClick = { selectedAccount = acct; accountExpanded = false }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ── Existing debt picker ──────────────────────────────────
                    if (sourceType == SOURCE_EXISTING_DEBT) {
                        if (activeDebts.isEmpty()) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Info, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(8.dp))
                                    Text("No active loans found. Add a debt first, or choose 'Took a new loan'.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        } else {
                            ExposedDropdownMenuBox(expanded = debtExpanded, onExpandedChange = { debtExpanded = !debtExpanded }) {
                                OutlinedTextField(
                                    value = selectedDebt?.let { it.name + " #" + it.id.takeLast(6) } ?: "",
                                    onValueChange = {}, readOnly = true,
                                    label = { Text("Which loan funded this?") },
                                    supportingText = selectedDebt?.let { d ->
                                        { Text("${d.date} | Principal ${CurrencyFormatter.detail(d.amount, currencyCode)}", style = MaterialTheme.typography.labelSmall) }
                                    },
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = debtExpanded) },
                                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                                    colors = app.fynlo.ui.components.lightFieldColors(),
                                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                )
                                ExposedDropdownMenu(expanded = debtExpanded, onDismissRequest = { debtExpanded = false }) {
                                    activeDebts.forEach { d ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Text("${d.name} #${d.id.takeLast(6)} | ${d.date}", fontWeight = FontWeight.Medium)
                                                    Text(CurrencyFormatter.detail(d.amount, currencyCode), color = MaterialTheme.colorScheme.error)
                                                }
                                            },
                                            onClick = { selectedDebt = d; debtExpanded = false }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ── New loan fields ───────────────────────────────────────
                    if (sourceType == SOURCE_NEW_LOAN) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "New loan details — will be auto-added to your Debt section",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                OutlinedTextField(
                                    value = lenderName, onValueChange = { lenderName = it },
                                    label = { Text("Lender / Bank name") },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = app.fynlo.ui.components.lightFieldColors(),
                                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                )
                                OutlinedTextField(
                                    value = loanAmount, onValueChange = { loanAmount = it; customLoanAmount = true },
                                    label = { Text("Loan Amount ($currencySymbol)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = app.fynlo.ui.components.lightFieldColors(),
                                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = loanRate, onValueChange = { loanRate = it },
                                        label = { Text("Interest Rate %") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f),
                                        colors = app.fynlo.ui.components.lightFieldColors(),
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                    )
                                    ExposedDropdownMenuBox(
                                        expanded = loanTypeExpanded,
                                        onExpandedChange = { loanTypeExpanded = !loanTypeExpanded },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        OutlinedTextField(
                                            value = loanIntType, onValueChange = {}, readOnly = true,
                                            label = { Text("Type") },
                                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = loanTypeExpanded) },
                                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
                                            colors = app.fynlo.ui.components.lightFieldColors(),
                                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                        )
                                        ExposedDropdownMenu(expanded = loanTypeExpanded, onDismissRequest = { loanTypeExpanded = false }) {
                                            listOf("Simple Interest", "Compound Interest").forEach { t ->
                                                DropdownMenuItem(text = { Text(t) }, onClick = { loanIntType = t; loanTypeExpanded = false })
                                            }
                                        }
                                    }
                                }
                                DatePickerField(value = loanDue, onValueChange = { loanDue = it }, label = "Due Date (optional)")
                            }
                        }
                    }

                    // ── Info note ─────────────────────────────────────────────
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Current market value can be updated anytime via the 'Update Value' button on each investment card.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    InvestmentMoneyMovementPreview(
                        isNew = isNew,
                        amount = amountDouble,
                        currencyCode = currencyCode,
                        sourceType = sourceType,
                        selectedAccount = selectedAccount,
                        selectedDebt = selectedDebt,
                        lenderName = lenderName,
                        initialInvestment = initialInvestment,
                        selectedDate = DateUtils.parseInput(date),
                    )
                }

        }
    }
}

@Composable
private fun InvestmentMoneyMovementPreview(
    isNew: Boolean,
    amount: Double,
    currencyCode: String,
    sourceType: String,
    selectedAccount: Account?,
    selectedDebt: Debt?,
    lenderName: String,
    initialInvestment: Investment?,
    selectedDate: String,
) {
    if (amount <= 0.0) return
    val money = CurrencyFormatter.detail(amount, currencyCode)
    val sourceText = when (sourceType) {
        SOURCE_EXISTING_DEBT -> {
            val debtName = selectedDebt?.name ?: "selected debt"
            "If the loan from $debtName was deposited into an account, a new investment will use $money from that account. Direct loans leave cash unchanged."
        }
        SOURCE_NEW_LOAN -> {
            val lender = lenderName.ifBlank { "new lender" }
            "$money will create a debt from $lender and fund this investment. Account cash will not change."
        }
        else -> {
            val accountName = selectedAccount?.name ?: "selected account"
            "$money will move from $accountName to this investment."
        }
    }
    val sensitiveChange = !isNew && initialInvestment != null && (
        kotlin.math.abs(initialInvestment.invested - amount) > 0.01 ||
            initialInvestment.sourceType.ifBlank { SOURCE_ACCOUNT } != sourceType ||
            initialInvestment.date != selectedDate
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "Review before saving",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                sourceText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (sensitiveChange) {
                Text(
                    "This correction updates the saved money path. Existing payment history will stay as it is.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Home and Portfolio must route the exact same funding request. */
internal fun app.fynlo.FinanceViewModel.saveHolding(
    request: InvestmentSaveRequest, editing: Boolean, completed: app.fynlo.delegate.EntryResult,
) {
    val item = request.investment
    val account = request.sourceAccountName
    val id = request.sourceAccountId
    if (editing) {
        when (request.sourceType) {
            SOURCE_ACCOUNT -> updateInvestmentFundedByAccount(item, account, id, completed)
            SOURCE_EXISTING_DEBT -> request.sourceDebt?.let { updateInvestmentFundedByExistingDebt(item, it, completed) }
                ?: updateInvestment(item, completed)
            else -> updateInvestment(item, completed)
        }
    } else {
        when (request.sourceType) {
            SOURCE_ACCOUNT -> addInvestmentFundedByAccount(item, account, id, completed)
            SOURCE_EXISTING_DEBT -> request.sourceDebt?.let { addInvestmentFundedByExistingDebt(item, it, completed) }
                ?: completed("Choose the debt that funded this investment.")
            SOURCE_NEW_LOAN -> request.newLoan?.let { addInvestmentFundedByNewLoan(item, it, completed) }
                ?: completed("Check the loan details and try again.")
            else -> addInvestmentWithSource(item, account, completed)
        }
    }
}

package app.fynlo.ui.components

import app.fynlo.logic.needsDedicatedForm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.data.model.Transaction
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.CurrencyUtils
import app.fynlo.logic.DateUtils
import app.fynlo.ui.theme.Emerald500
import app.fynlo.ui.theme.SemanticRed
import app.fynlo.ui.theme.TemplateSegmentedSelector
import java.util.*

internal fun needsProofReminder(amount: Double, selected: Boolean): Boolean =
    amount.isFinite() && amount >= 50_000.0 && !selected

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTransactionDialog(
    onDismiss: () -> Unit,
    onConfirm: (Transaction, Set<String>, Boolean, (String?) -> Unit) -> Unit,
    accountIds: Map<String, String>,
    projectId: String,
    balances: Map<String, Double> = emptyMap(),
    attach: ((String, String, String, String) -> Unit)? = null,
    initialIsIncome: Boolean = false,
    allowTypeSwitch: Boolean = true,
    // C04: optional recency hooks. Default no-ops keep the dialog
    // testable and previewable without a ViewModel; production call
    // sites wire `viewModel::rememberLastTransactionCategory` and
    // `viewModel::recordTransactionCategory` to enable the smart
    // defaults behaviour. The boolean argument is `isIncome` so the
    // tracker can scope category recency by transaction type - same
    // boundary C05 enforces on the chip list itself.
    rememberLastCategory: suspend (Boolean) -> String?= { null },
    onRecordCategory: (Boolean, String) -> Unit = { _, _ -> },
    // 3.2.59 - orphan-account bug fix. Before this, the Bank / Investment /
    // Debts source chip surfaced a free-text "Bank account" input. Users
    // could type "hdfc" while their account was named "HDFC Bank"; the
    // transaction saved fine, but `dao.updateAccountBalance(name=hdfc, ...)`
    // matched zero rows so the balance never changed. The transaction
    // became an orphan visible in history and the budget (because the
    // budget joins on category) but invisible in account balances and net
    // worth. Surfacing the actual lists here drives an ExposedDropdownMenu
    // so the user picks an existing entity by default; "Create new..."
    // is appended so genuinely-new accounts/investments/debts can still
    // be created. Defaults are empty so test/preview call sites still
    // construct cleanly - they just see the free-text fallback.
    cashAccounts:    List<String> = emptyList(),
    bankAccounts:    List<String> = emptyList(),
    investmentNames: List<String> = emptyList(),
    debtNames:       List<String> = emptyList(),
    existingTransactions: List<Transaction> = emptyList(),
    currencyCode: String = "INR",
) {
    var isIncome by remember { mutableStateOf(initialIsIncome) }
    var amount by remember { mutableStateOf("") }
    var customCategory by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"))) }
    var notes by remember { mutableStateOf("") }
    // C13 #7 (3.2.81) - Tags. The `Transaction.tags` column has existed
    // since the entity was first defined; just no UI to read/write it.
    // Free-text, comma-separated convention so the same column can power
    // a future tag-filter pill row without migration.
    var tags by remember { mutableStateOf("") }
    // C13 #5 (3.2.81) - Recurring toggle state.
    var repeatMonthly by remember { mutableStateOf(false) }

    // C05: the visible category list is driven by the Income/Expense toggle.
    // Recomputed via `remember(isIncome)` so the chip row updates the moment
    // the user flips the toggle, and the previously-selected value is cleared
    // (see the LaunchedEffect below) so e.g. "Food" can't be carried into an
    // Income transaction. "Custom" stays appended as the trailing affordance
    // for user-supplied categories.
    val categories = remember(isIncome) {
        (if (isIncome) app.fynlo.data.Categories.INCOME
         else          app.fynlo.data.Categories.EXPENSE).filterNot(::needsDedicatedForm) + "Custom"
    }
    var selectedCategory by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    // C04 (subsuming C05's reset, completed by Stage 2.5): on every toggle
    // flip - and on initial open - ask the recency layer for the user's
    // most-recently-used category for the new type. Three cases:
    //   1. No recency yet (fresh install or first time using this type)
    //      -> leave both fields blank so the user picks fresh.
    //   2. Recent value is in the curated chip list (`Categories.INCOME`
    //      / `Categories.EXPENSE`) -> pre-select the chip, clear any
    //      lingering `customCategory` from a previous toggle flip.
    //   3. Recent value is a Custom-typed string (e.g. user typed
    //      "Charity") -> set `selectedCategory = "Custom"` AND restore
    //      `customCategory = recent` together so the user sees their
    //      previously-typed value re-rendered in the text input below
    //      the chip row. This is the Stage 2.5 fix; without it the
    //      Custom-path recency was silently dropped.
    LaunchedEffect(initialIsIncome, allowTypeSwitch) {
        if (!allowTypeSwitch) isIncome = initialIsIncome
    }

    LaunchedEffect(isIncome) {
        val recent = rememberLastCategory(isIncome)?.takeUnless(::needsDedicatedForm)
        when {
            recent == null -> {
                selectedCategory = ""
                customCategory = ""
            }
            recent in categories -> {
                selectedCategory = recent
                customCategory = ""
            }
            else -> {
                selectedCategory = "Custom"
                customCategory = recent
            }
        }
    }

    val sources = listOf("Cash", "Bank", "Investment", "Debts", "Custom")
    var selectedSrc by remember { mutableStateOf(sources[0]) }
    var sourceDetailName by remember { mutableStateOf("") }
    val resolvedCashAccounts = remember(cashAccounts) {
        cashAccounts.distinct().ifEmpty { listOf("Personal Cash") }
    }

    val accent = MaterialTheme.colorScheme.primary
    val dialogTitle = if (isIncome) "Add income" else "Add expense"
    var proof by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    val previewAmount = amount.toDoubleOrNull() ?: 0.0
    val previewAccount = when (selectedSrc) {
        "Cash" -> sourceDetailName.ifBlank { resolvedCashAccounts.first() }
        "Custom" -> sourceDetailName
        else -> sourceDetailName.ifEmpty { selectedSrc }
    }
    val previewCategory =
        if (selectedCategory == "Custom") customCategory.trim() else selectedCategory.trim()
    val parsedPreviewDate = remember(date) {
        runCatching { DateUtils.parseInput(date) }.getOrDefault(date)
    }
    val draftId = remember(projectId) { app.fynlo.logic.Ids.newId() }
    val draft = Transaction(
        id = draftId, projectId = projectId, date = parsedPreviewDate,
        type = if (isIncome) "Income" else "Expense",
        amount = previewAmount, category = previewCategory, desc = desc, notes = notes,
        tags = tags.trim(), fromAcct = if (isIncome) "" else previewAccount,
        toAcct = if (isIncome) previewAccount else "",
        fromAcctId = if (isIncome) "" else accountIds[previewAccount].orEmpty(),
        toAcctId = if (isIncome) accountIds[previewAccount].orEmpty() else "",
    )
    val review = remember(existingTransactions) { app.fynlo.logic.DuplicateReview(existingTransactions) }
    val matches = remember(draft, review) { review.matches(draft) }
    var accepted by remember(matches) { mutableStateOf(emptySet<String>()) }

    FormDialog(title = dialogTitle, onDismiss = onDismiss, saving = submitting,
        footer = {
            Column {
                // Advisory only. Keep the reminder visible even if the picker has scrolled offscreen.
                if (needsProofReminder(previewAmount, proof != null)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AttachFile, contentDescription = null,
                            modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(
                            if (attach != null) "Large entry. Attach proof now or later in account history."
                            else "Large entry. Attach proof in account history after saving.",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (previewAmount.isFinite() && previewAmount > 0.0 && previewAccount.isNotBlank()) {
                    val balance = balances[previewAccount]
                    val delta = if (isIncome) previewAmount else -previewAmount
                    val shown = if (balance != null) balance + delta else delta
                    Surface(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (balance == null) "Account change" else if (isIncome) "Balance after income" else "Balance after expense",
                                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(CurrencyFormatter.exact(shown, currencyCode),
                                modifier = Modifier.weight(1.1f), textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                color = if (balance != null && shown < 0.0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FormPrimaryButton(
                    saving = submitting,
                    text = when {
                        submitting -> "Saving…"
                        saveError != null -> "Retry"
                        isIncome -> "Save income"
                        else -> "Save expense"
                    },
                    onClick = {
                        if (submitting) return@FormPrimaryButton
                        submitting = true
                        saveError = null
                        onConfirm(draft.copy(date = DateUtils.parseInput(date)), accepted, repeatMonthly) { error ->
                            if (error == null) {
                                onRecordCategory(isIncome, previewCategory)
                                proof?.let { (label, type, uri) -> attach?.invoke(draft.id, label, type, uri) }
                                onDismiss()
                            } else {
                                saveError = error
                                submitting = false
                            }
                        }
                    },
                    enabled = run {
                        val amt = amount.toDoubleOrNull() ?: 0.0
                        amt > 0.0 && !needsDedicatedForm(previewCategory) && selectedCategory.isNotBlank() &&
                            (selectedCategory != "Custom" || customCategory.isNotBlank()) &&
                            matches.all { it.key in accepted } && !submitting
                    },
                )
                run {
                    val amt = amount.toDoubleOrNull() ?: 0.0
                    val reason: String?= when {
                        amt <= 0.0                                            -> "Enter an amount to continue"
                        selectedCategory.isBlank()                            -> "Pick a category to continue"
                        selectedCategory == "Custom" && customCategory.isBlank() -> "Type a custom category to continue"
                        needsDedicatedForm(previewCategory) -> "Use Add on Home to choose the loan, investment or transfer."
                        matches.any { it.key !in accepted } -> "Review possible duplicates before saving."
                        else                                                  -> null
                    }
                    DisabledButtonHint(reason)
                }
            }
        },
    ) {
                // -- Expense / Income toggle -----------------------------------
                if (allowTypeSwitch) {
                    TemplateSegmentedSelector(
                        options = listOf("Expense", "Income"),
                        selectedIndex = if (isIncome) 1 else 0,
                        onSelected = { index -> isIncome = index == 1 },
                    )
                    Spacer(Modifier.height(8.dp))
                }

                // -- Big amount input (hero) -----------------------------------
                LightAmount(amount, currencyCode, if (isIncome) "Amount received" else "Amount spent") {
                    amount = it.filter { ch -> ch.isDigit() || ch == '.' }
                }
                LightGroup {
                FynloChoiceDropdown(
                    label = "Category",
                    options = categories,
                    selected = selectedCategory,
                    onPick = { selectedCategory = it },
                    placeholder = if (isIncome) "Select income type" else "Select expense type",
                )
                if (selectedCategory == "Custom") {
                    Spacer(Modifier.height(10.dp))
                    SoftField(customCategory, "Custom category name") { customCategory = it }
                }

                HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .42f))
                FynloChoiceDropdown(
                    label = if (isIncome) "Deposit to" else "Pay from",
                    options = sources,
                    selected = selectedSrc,
                    onPick = {
                        if (selectedSrc != it) sourceDetailName = ""
                        selectedSrc = it
                    },
                )
                val sourceLabel = when (selectedSrc) {
                    "Cash" -> "Cash account"
                    "Bank" -> "Bank account"
                    "Investment" -> "Investment account"
                    "Debts" -> "Loan or debt"
                    "Custom" -> "Custom source name"
                    else -> ""
                }
                // 3.2.59 - for Bank / Investment / Debts, pick the right
                // backing list and render a dropdown of existing entities
                // plus a sentinel "Create new..." entry. Custom stays as
                // free-text (it's the affordance for user-supplied names).
                // When the relevant list is empty (fresh install, no
                // accounts/investments/debts yet) the dropdown collapses
                // to free-text so the user can still create one inline.
                val sourceList: List<String> = when (selectedSrc) {
                    "Cash"       -> resolvedCashAccounts
                    "Bank"       -> bankAccounts
                    "Investment" -> investmentNames
                    "Debts"      -> debtNames
                    else         -> emptyList()
                }
                if (sourceLabel.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .42f))
                    if (sourceList.isNotEmpty() && selectedSrc != "Custom") {
                        SourceDropdown(
                            label    = sourceLabel,
                            options  = sourceList,
                            selected = sourceDetailName,
                            onPick   = { sourceDetailName = it },
                        )
                    } else {
                        SoftField(sourceDetailName, sourceLabel) { sourceDetailName = it }
                    }
                }
                Spacer(Modifier.height(4.dp))
                DatePickerField(value = date, onValueChange = { date = it }, label = "Date")
                }
                Spacer(Modifier.height(16.dp))
                SoftField(desc, "Description (optional)") { next ->
                    desc = next
                    val suggestion = suggestTransactionCategory(next, existingTransactions, isIncome)
                    if (suggestion.isNotBlank() && selectedCategory.isBlank() && suggestion in categories) {
                        selectedCategory = suggestion
                    }
                }

                Spacer(Modifier.height(12.dp))
                if (attach != null) {
                    ProofPicker(proof?.first, onSelected = { proof = it }, remove = { proof = null })
                    Spacer(Modifier.height(8.dp))
                }
                LightDisclosure("More options") {
                SoftField(notes, "Notes (optional)") { notes = it }

                // C13 #7 (3.2.81) - Tags field. Comma-separated, free-text
                // by design - keeps the data model identical to legacy
                // exports and lets the user paste from notes apps.
                Spacer(Modifier.height(12.dp))
                SoftField(tags, "Tags (comma-separated, optional)") { tags = it }

                // C13 #5 (3.2.81) - Repeat monthly toggle. Auto-derives
                // dayOfMonth from the txn date (clamped to 1..31). When the
                // user picks a date late in February (e.g. the 28th) the
                // RecurringWorker's last-day clamp at run time still does
                // the right thing for shorter months.
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Repeat monthly?",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            "Also save as a recurring template (fires on day ${runCatching { DateUtils.parseInput(date).takeLast(2).toInt() }.getOrDefault(1)} each month)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = repeatMonthly,
                        onCheckedChange = { repeatMonthly = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor    = androidx.compose.ui.graphics.Color.White,
                            checkedTrackColor    = MaterialTheme.colorScheme.primary,
                            uncheckedThumbColor  = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedTrackColor  = MaterialTheme.colorScheme.surface,
                            uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    )
                }

                }
                matches.forEach { pair ->
                    Spacer(Modifier.height(10.dp))
                    DuplicateComparison(pair, currencyCode, "New entry", pair.key in accepted, {
                        accepted = if (pair.key in accepted) accepted - pair.key else accepted + pair.key
                    }, candidatePending = true)
                }

                Spacer(Modifier.height(24.dp))

                // -- Save ------------------------------------------------------
    }
}

@Composable
fun AccountImpactPreview(
    lines: List<String>,
    title: String = "Balance impact",
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            lines.forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun suggestTransactionCategory(
    description: String,
    history: List<Transaction>,
    isIncome: Boolean,
): String {
    val text = description.trim()
    if (text.length < 3) return ""

    val historical = history
        .filter { it.type.equals(if (isIncome) "Income" else "Expense", ignoreCase = true) }
        .filter { it.category.isNotBlank() && !it.category.equals("Uncategorized", ignoreCase = true) }
        .filter { txn ->
            val old = txn.desc.trim()
            old.length >= 3 && (old.contains(text, ignoreCase = true) || text.contains(old, ignoreCase = true))
        }
        .groupBy { it.category }
        .maxByOrNull { it.value.size }
        ?.key
    if (!historical.isNullOrBlank()) return historical

    val keywords = if (isIncome) {
        mapOf(
            "salary" to "Salary",
            "freelance" to "Freelance",
            "refund" to "Refund",
            "dividend" to "Dividend",
            "interest" to "Interest",
            "rent" to "Rent",
        )
    } else {
        mapOf(
            "zomato" to "Food",
            "swiggy" to "Food",
            "grocery" to "Food",
            "petrol" to "Fuel",
            "diesel" to "Fuel",
            "fuel" to "Fuel",
            "amazon" to "Shopping",
            "flipkart" to "Shopping",
            "uber" to "Transport",
            "ola" to "Transport",
            "electricity" to "Bills",
            "jio" to "Bills",
            "airtel" to "Bills",
            "netflix" to "Entertainment",
            "spotify" to "Entertainment",
            "emi" to "Debt Repayment",
            "interest" to "Interest Expense",
        )
    }
    return keywords.firstNotNullOfOrNull { (keyword, category) ->
        category.takeIf { text.contains(keyword, ignoreCase = true) }
    }.orEmpty()
}

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun SourceDropdown(
    label: String,
    options: List<String>,
    selected: String,
    onPick: (String) -> Unit,
) {
    val createNew = "+ Create new..."
    var expanded by remember { mutableStateOf(false) }
    var createMode by remember(options) {
        // If the current value isn't in the option list AND isn't blank,
        // the caller is editing an entry that pre-dates the dropdown
        // (e.g. an orphan transaction's free-text name). Start in create
        // mode so they can keep the typed value visible.
        mutableStateOf(selected.isNotBlank() && selected !in options)
    }
    // Auto-fill the first option when nothing's selected yet so the
    // user can tap Save immediately and still get a valid account.
    LaunchedEffect(options) {
        if (!createMode && selected.isBlank() && options.isNotEmpty()) {
            onPick(options.first())
        }
    }

    if (createMode) {
        SoftField(selected, label, onPick)
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = { createMode = false; if (options.isNotEmpty()) onPick(options.first()) }) {
            Text("Pick from existing", style = MaterialTheme.typography.labelSmall)
        }
    } else {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = !expanded },
        ) {
            LightChoiceRow(label, selected.ifBlank { options.firstOrNull().orEmpty() },
                Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true), expanded)
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text    = { Text(opt) },
                        onClick = { onPick(opt); expanded = false }
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text    = { Text(createNew, color = MaterialTheme.colorScheme.primary) },
                    onClick = { onPick(""); createMode = true; expanded = false }
                )
            }
        }
    }
}

@Composable
private fun SoftField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
            focusedLabelColor = MaterialTheme.colorScheme.primary,
            cursorColor = MaterialTheme.colorScheme.primary
        )
    )
}

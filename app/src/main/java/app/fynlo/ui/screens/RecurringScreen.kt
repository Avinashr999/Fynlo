package app.fynlo.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.Categories
import app.fynlo.data.model.RecurringTransaction
import app.fynlo.ui.components.FynloConfirmDialog
import app.fynlo.ui.theme.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import java.time.LocalDate
import app.fynlo.logic.RecurringSchedule
import java.time.temporal.ChronoUnit


@Composable
fun RecurringScreen(viewModel: FinanceViewModel) {
    val haptic = LocalHapticFeedback.current
    val recurringList by viewModel.recurringTransactions.collectAsState()
    var editing by remember { mutableStateOf<RecurringTransaction?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val accounts by viewModel.accounts.collectAsState()
    val project by viewModel.currentProject.collectAsState()

    if (showAddDialog) {
        AddRecurringDialog(
            original = editing,
            accountNames = accounts.map { it.name },
            onDismiss = { showAddDialog = false; editing = null },
            onConfirm = { r, done ->
                viewModel.addRecurringTransaction(r) { error ->
                    if (error == null) viewModel.recordRecurringCategory(r.type == "Income", r.category)
                    done(error)
                }
            },
            rememberLastCategory = { isIncome -> viewModel.rememberLastRecurringCategory(isIncome) },
        )
    }

    val dueCount = recurringList.count { RecurringSchedule.due(it, today) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
        if (recurringList.isEmpty()) {
            // C07 fix: shared EmptyState replaces the bespoke empty layout.
            // Header `+` is hidden (see PremiumScreenHeader action above), so
            // this is the single unambiguous CTA.
            EmptyState(
                icon = Icons.Default.Repeat,
                title = "No recurring transactions",
                subtitle = "Add salary, rent, EMIs to auto-log",
                actionLabel = "Add First Recurring",
                onAction = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showAddDialog = true
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(top = 12.dp, bottom = FabBottomPadding)
            ) {
                if (dueCount > 0) {
                    item {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(SemanticAmber.copy(alpha = 0.08f))
                                    .padding(14.dp),
                                Arrangement.SpaceBetween, Alignment.CenterVertically
                            ) {
                                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Default.NotificationImportant, null, Modifier.size(20.dp), tint = SemanticAmber)
                                    Column {
                                        Text("$dueCount due today",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                            color = SemanticAmber)
                                        Text("Will auto-log on next app open",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Button(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        viewModel.triggerDueRecurring()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) { Text("Run Now", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)) }
                            }
                    }
                }
                itemsIndexed(recurringList, key = { _, it -> it.id }) { index, r ->
                    val nd = RecurringSchedule.next(r, today)
                    val isDue = RecurringSchedule.due(r, today)
                    val daysUntil = ChronoUnit.DAYS.between(today, nd)
                    RecurringCard(r, project?.currency ?: "INR", isDue = isDue, daysUntil = daysUntil, onEdit = { editing = r; showAddDialog = true },
                        onDelete = {
                            viewModel.deleteRecurringTransaction(r)

                        })
                    if (index < recurringList.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
                    }
                }
            }
            // C22 Stage 2 smoke-surface fix (3.2.48) — add proper FAB to the
            // populated state, matching LendingScreen / DebtScreen / GoalScreen
            // / SpendScreen / PeopleScreen convention. Pre-3.2.48 the only
            // populated-state entry point was the small `+` IconButton in
            // the header — easy to miss. Empty state still uses the inline
            // EmptyState CTA (no FAB) so the audit C07 "no triple entry
            // point" rule still holds.
            FloatingActionButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showAddDialog = true
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp).size(54.dp),
                shape = RoundedCornerShape(14.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add Recurring")
            }
        }
        }
    }
}

@Composable
private fun RecurringCard(r: RecurringTransaction, currency: String, isDue: Boolean = false, daysUntil: Long = 0, onEdit: () -> Unit, onDelete: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    if (showDeleteConfirm) {
        FynloConfirmDialog(
            title = "Delete recurring entry?",
            message = "Stop auto-logging \"${r.name}\"? Past transactions it created are kept. This cannot be undone.",
            confirmText = "Delete",
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onDelete()
                showDeleteConfirm = false
            },
        )
    }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).animateContentSize()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp)).padding(16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(Modifier.size(44.dp), RoundedCornerShape(8.dp),
                    color = if (r.type == "Income") Emerald500.copy(0.1f) else SemanticRed.copy(0.1f)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (r.type == "Income") Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                            null, tint = if (r.type == "Income") Emerald500 else SemanticRed,
                            modifier = Modifier.size(22.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                    Text("${r.frequency} " + if (r.amount > 0) "• ${app.fynlo.logic.CurrencyFormatter.exact(r.amount, currency)}" else "• Amount on run",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(r.category.ifBlank { r.type }, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outlineVariant)
                    val dueLabel = when {
                        !r.isActive -> "Paused"
                        r.amount <= 0 -> "Amount required"
                        isDue -> "Due today"
                        daysUntil == 1L -> "Due tomorrow"
                        else -> "In $daysUntil days"
                    }
                    Text(dueLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isDue) SemanticRed else Emerald500)
                }
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, "Edit recurring entry", Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); showDeleteConfirm = true }) {
                // 3.2.65 — was Color.Red; theme-aware error token.
                Icon(Icons.Default.Delete, "Delete recurring entry", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
            }
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddRecurringDialog(
    original: RecurringTransaction?,
    accountNames: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (RecurringTransaction, app.fynlo.delegate.EntryResult) -> Unit,
    // C04 Stage 3: optional recency hook. Default no-op keeps the dialog
    // testable / previewable in isolation; the production call site wires
    // `viewModel::rememberLastRecurringCategory`. Boolean arg mirrors the
    // AddTransactionDialog contract so the tracker scopes recency by type.
    rememberLastCategory: suspend (Boolean) -> String? = { null },
) {
    var name       by remember { mutableStateOf(original?.name ?: "") }
    var type       by remember { mutableStateOf(original?.type ?: "Expense") }
    var amount     by remember { mutableStateOf(original?.amount?.takeIf { it > 0.0 }?.toBigDecimal()?.stripTrailingZeros()?.toPlainString() ?: "") }
    var customCategory by remember { mutableStateOf("") }
    var fromAcct   by remember { mutableStateOf(original?.let { if (it.type == "Income") it.toAcct else it.fromAcct } ?: "") }
    var frequency  by remember { mutableStateOf(original?.frequency ?: "Monthly") }
    var dayOfMonth by remember { mutableStateOf(original?.dayOfMonth?.toString() ?: "1") }

    // C04 Stage 3: chip-picker category list, driven by the Income/Expense
    // toggle. Mirrors AddTransactionDialog: curated list from `Categories`
    // plus a trailing "Custom" sentinel for user-supplied values. Recomputed
    // via `remember(type)` so toggling Income/Expense swaps the chip set
    // immediately.
    val isIncome = type == "Income"
    val categories = remember(isIncome) {
        (if (isIncome) Categories.INCOME else Categories.EXPENSE) + "Custom"
    }
    var selectedCategory by remember { mutableStateOf("") }

    // C04 Stage 3: prefill the chip from recency on initial open and on every
    // Income/Expense toggle flip. Three-case `when` mirrors Stage 2.5 logic
    // from AddTransactionDialog:
    //   1. null (no recency yet) → clear both fields, let the user pick fresh.
    //   2. recent value is in the curated chip list → pre-select chip, clear
    //      any lingering custom string from a prior toggle flip.
    //   3. recent value is a user-typed Custom string → select "Custom" AND
    //      restore the typed value into `customCategory` so it re-renders in
    //      the text input below the chip row.
    LaunchedEffect(isIncome) {
        val recent = if (original?.type == type) original.category.takeIf { it.isNotBlank() } else rememberLastCategory(isIncome)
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

    // C22 dialog universalization (3.2.55) — migrated to canonical FormDialog.
    // This is the most complex form (10 fields across conditional branches),
    // so the bold section labels are especially important for scannability.
    val submission = remember { app.fynlo.ui.components.EntrySubmission() }
    fun save(item: RecurringTransaction) = submission.submit(onDismiss) { done -> onConfirm(item, done) }
    app.fynlo.ui.components.FormDialog(
        title = if (original == null) "Add recurring entry" else "Edit recurring entry",
        onDismiss = onDismiss,
        saving = submission.saving,
        footer = {
            Column {
                submission.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                app.fynlo.ui.components.FormPrimaryButton(
                    text = if (submission.saving) "Saving…" else "Save recurring entry",
                    saving = submission.saving,
                    onClick = {
                        if (name.isNotBlank()) {
                            val finalCategory =
                                if (selectedCategory == "Custom") customCategory else selectedCategory
                            save((original ?: RecurringTransaction()).copy(
                                fromAcctId = if (type == "Expense" && original?.fromAcct == fromAcct) original.fromAcctId else "",
                                toAcctId = if (type == "Income" && original?.toAcct == fromAcct) original.toAcctId else "",
                                name       = name,
                                type       = type,
                                amount     = amount.toDoubleOrNull() ?: 0.0,
                                category   = finalCategory,
                                fromAcct   = if (type == "Expense") fromAcct else "",
                                toAcct     = if (type == "Income") fromAcct else "",
                                frequency  = frequency,
                                dayOfMonth = dayOfMonth.toIntOrNull()?.coerceIn(1, 31) ?: 1
                            ))
                        }
                    },
                    enabled = name.isNotBlank() && (amount.isBlank() ||
                        (amount.toDoubleOrNull()?.let { it.isFinite() && it > 0.0 } == true && fromAcct in accountNames)),
                )
                app.fynlo.ui.components.DisabledButtonHint(
                    if (name.isBlank()) "Enter a name to continue" else null
                )
            }
        },
    ) {
        app.fynlo.ui.components.FormSectionLabel("Name")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = name, onValueChange = { name = it },
            placeholder = { Text("e.g. Monthly Rent") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Type")
        Spacer(Modifier.height(6.dp))
        val typeOptions = listOf("Income", "Expense")
        TemplateSegmentedSelector(
            options = typeOptions,
            selectedIndex = typeOptions.indexOf(type).coerceAtLeast(0),
            onSelected = { idx -> type = typeOptions[idx] },
        )

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Amount")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = amount, onValueChange = { amount = it },
            placeholder = { Text("Leave blank to enter each time") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Category")
        Spacer(Modifier.height(8.dp))
        app.fynlo.ui.components.FynloChoiceDropdown(
            label = "Choose category",
            options = categories,
            selected = selectedCategory,
            onPick = { selectedCategory = it },
            placeholder = if (type == "Income") "Select income type" else "Select expense type",
        )
        if (selectedCategory == "Custom") {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = customCategory, onValueChange = { customCategory = it },
                placeholder = { Text("Custom category name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                colors = app.fynlo.ui.components.lightFieldColors()
            )
        }

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FynloChoiceDropdown(
            label = "Account", options = accountNames, selected = fromAcct,
            onPick = { fromAcct = it }, placeholder = "Select account"
        )
        if (accountNames.isEmpty()) Text("Add an account before scheduling a payment.")

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Frequency")
        Spacer(Modifier.height(6.dp))
        val freqOptions = listOf("Daily", "Weekly", "Monthly", "Yearly")
        TemplateSegmentedSelector(
            options = freqOptions,
            selectedIndex = freqOptions.indexOf(frequency).coerceAtLeast(0),
            onSelected = { idx -> frequency = freqOptions[idx] },
        )

        if (frequency == "Monthly" || frequency == "Yearly") {
            // C22 Stage 2 (3.2.47) — "last day of month" support (audit
            // §C22 #218). When checked, dayOfMonth is forced to 31 (sentinel
            // — RecurringWorker clamps it to today.lengthOfMonth()).
            val isLastDay = dayOfMonth.toIntOrNull() == 31
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Checkbox(
                    checked = isLastDay,
                    onCheckedChange = { checked ->
                        dayOfMonth = if (checked) "31" else "1"
                    }
                )
                Text(
                    "Use last day of month",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = dayOfMonth,
                onValueChange = { newVal ->
                    val n = newVal.toIntOrNull()
                    if (newVal.isEmpty() || (n != null && n in 1..31)) {
                        dayOfMonth = newVal
                    }
                },
                placeholder = { Text("Day of month (1-31)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                enabled = !isLastDay,
                colors = app.fynlo.ui.components.lightFieldColors()
            )
        }

        // C22 Stage 2 (3.2.47) — preview next 3 occurrences (audit §C22 #220).
        val previewDates = remember(frequency, dayOfMonth) {
            val today  = java.time.LocalDate.now()
            val template = RecurringTransaction(frequency = frequency, dayOfMonth = dayOfMonth.toIntOrNull() ?: 1)
            generateSequence(RecurringSchedule.next(template, today.plusDays(1))) {
                RecurringSchedule.next(template, it.plusDays(1))
            }.take(3).toList()
        }
        if (previewDates.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")
            Text(
                "Next occurrences: " + previewDates.joinToString(" · ") { it.format(fmt) },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(20.dp))
    }
}

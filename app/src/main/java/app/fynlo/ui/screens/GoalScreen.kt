package app.fynlo.ui.screens
import androidx.compose.foundation.background

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.Goal
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.ui.components.FynloConfirmDialog
import java.util.*
import app.fynlo.ui.theme.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale


@Composable
fun GoalScreen(viewModel: FinanceViewModel) {
    val haptic = LocalHapticFeedback.current
    val goals by viewModel.goals.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val currencySymbol = app.fynlo.logic.CurrencyUtils.symbolFor(currencyCode)
    val locale = LocalLocale.current.platformLocale
    var editing by remember(currentProject?.id) { mutableStateOf<Goal?>(null) }
    var showAddDialog by remember(currentProject?.id) { mutableStateOf(false) }

    if (showAddDialog) {
        AddGoalDialog(
            original = editing,
            currencySymbol = currencySymbol,
            accounts = accounts.map { it.name },
            onDismiss = { showAddDialog = false; editing = null },
            onConfirm = { goal, done ->
                viewModel.addGoal(goal) { error ->
                    done(error)
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            // C07 fix (UX_AUDIT §C07): on empty state show ONLY the shared
            // EmptyState CTA, hiding both the list AND the FAB so the user
            // sees one unambiguous "Add First Goal" entry point — not the
            // pre-3.2.12 triple of header FAB + inline button + Scaffold FAB.
            if (goals.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.Star,
                    title = "No savings goals yet",
                    subtitle = "Set targets for big purchases or milestones",
                    actionLabel = "Add First Goal",
                    onAction = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showAddDialog = true
                    },
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = FabBottomPadding)
                ) {
                    itemsIndexed(goals, key = { _, g -> g.id }) { index, goal ->
                        GoalCard(goal, currencyCode, locale, onEdit = { editing = goal; showAddDialog = true }, onDelete = {
                            viewModel.deleteGoal(goal)

                        })
                        if (index < goals.lastIndex) {
                            HorizontalDivider(thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
                        }
                    }
                }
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
                    Icon(Icons.Default.Add, contentDescription = "Add Goal")
                }
            }
        }
    }
}

@Composable
fun GoalCard(goal: Goal, currencyCode: String, locale: Locale, onEdit: () -> Unit, onDelete: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    if (showDeleteConfirm) {
        FynloConfirmDialog(
            title = "Delete goal?",
            message = "Remove the \"${goal.name}\" savings goal? This cannot be undone.",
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
    val progress    = if (goal.targetAmount > 0) (goal.savedAmount / goal.targetAmount).toFloat().coerceIn(0f, 1f) else 0f
    val pct         = (progress * 100).toInt()
    val isComplete  = pct >= 100
    val accentColor = if (isComplete) Emerald500 else MaterialTheme.colorScheme.primary

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).animateContentSize()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp)).padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // C22 (3.2.55) — render the user-picked icon (defaults to
                    // Star for legacy goals). iconFor() falls back to Star on
                    // unknown keys so a future-version goal opened on an older
                    // build still renders.
                    Icon(
                        app.fynlo.ui.components.GoalIcons.iconFor(goal.iconKey),
                        null, Modifier.size(20.dp), tint = SemanticAmber
                    )
                    Text(goal.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    if (isComplete) {
                        Surface(color = Emerald500.copy(alpha = 0.12f), shape = RoundedCornerShape(6.dp)) {
                            Text("COMPLETE", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Emerald500,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                        }
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, "Edit goal", Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); showDeleteConfirm = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Delete, "Delete goal", Modifier.size(18.dp), tint = SemanticRed.copy(alpha = 0.6f))
                }
            }

            Spacer(Modifier.height(12.dp))

            LinearProgressIndicator(
                progress     = { progress },
                modifier     = Modifier.fillMaxWidth().height(8.dp),
                color        = if (isComplete) Emerald500 else MaterialTheme.colorScheme.primary,
                trackColor   = accentColor.copy(alpha = 0.15f),
                strokeCap    = androidx.compose.ui.graphics.StrokeCap.Round
            )

            Spacer(Modifier.height(8.dp))

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${CurrencyFormatter.detail(goal.savedAmount, currencyCode, locale)} saved",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Emerald500)
                Text("${CurrencyFormatter.detail(goal.targetAmount, currencyCode, locale)} target • $pct%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // C22 Stage 2 — surface target date when set so the user sees
            // their deadline at a glance. Empty deadline stays hidden.
            if (goal.deadline.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Target by ${app.fynlo.logic.DateUtils.formatToDisplay(goal.deadline)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // C22 (3.2.55) — linkedAccount badge. Saved-amount math is
            // unchanged for this stage; the badge is informational only.
            if (goal.linkedAccount.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Linked to: ${goal.linkedAccount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AddGoalDialog(
    original: Goal? = null,
    currencySymbol: String,
    accounts: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (Goal, app.fynlo.delegate.EntryResult) -> Unit,
) {
    var name by remember { mutableStateOf(original?.name ?: "") }
    var target by remember { mutableStateOf(original?.targetAmount?.toBigDecimal()?.stripTrailingZeros()?.toPlainString() ?: "") }
    var saved by remember { mutableStateOf(original?.savedAmount?.toBigDecimal()?.stripTrailingZeros()?.toPlainString() ?: "") }
    // C22 Stage 2 (3.2.47) — target-date field per audit §C22 #207.
    var deadline by remember { mutableStateOf(original?.deadline ?: "") }
    // C22 (3.2.55) — icon picker + linked-account dropdown.
    var iconKey by remember { mutableStateOf(original?.iconKey ?: "star") }
    var linkedAccount by remember { mutableStateOf(original?.linkedAccount ?: "") }
    var acctExpanded by remember { mutableStateOf(false) }

    // C22 dialog universalization (3.2.53) — migrated from AlertDialog to
    // the canonical FormDialog pattern (Lending-style). Bold section labels,
    // bottom full-width primary button, top-right X close. Matches every
    // other migrated form dialog visually.
    val submission = remember { app.fynlo.ui.components.EntrySubmission() }
    fun save(item: Goal) = submission.submit(onDismiss) { done -> onConfirm(item, done) }
    val targetNum  = target.toDoubleOrNull() ?: 0.0
    val disabledReason: String? = when {
        name.isBlank()  -> "Enter a goal name to continue"
        saved.isNotBlank() && saved.toDoubleOrNull()?.let { it.isFinite() && it >= 0.0 } != true -> "Enter a valid saved amount"
        !targetNum.isFinite() || targetNum <= 0.0 -> "Enter a positive target amount to continue"
        else            -> null
    }
    app.fynlo.ui.components.FormDialog(
        title = if (original == null) "Add Savings Goal" else "Edit savings goal",
        onDismiss = onDismiss,
        saving = submission.saving,
        footer = {
            Column {
                submission.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                app.fynlo.ui.components.FormPrimaryButton(
                    text = if (submission.saving) "Saving…" else "Save goal",
                    saving = submission.saving,
                    onClick = {
                        save((original ?: Goal(id = app.fynlo.logic.Ids.newId(), name = "", targetAmount = 0.0)).copy(
                            name = name.trim(),
                            targetAmount = targetNum,
                            savedAmount = saved.toDoubleOrNull() ?: 0.0,
                            deadline = deadline.trim(),
                            iconKey = iconKey,
                            linkedAccount = linkedAccount.trim(),
                        ))
                    },
                    enabled = disabledReason == null,
                )
                app.fynlo.ui.components.DisabledButtonHint(disabledReason)
            }
        },
    ) {

        app.fynlo.ui.components.LightAmount(target, "", "Target amount", symbol = currencySymbol) {
            target = it.filter { ch -> ch.isDigit() || ch == '.' }
        }
        app.fynlo.ui.components.LightGroup {
        app.fynlo.ui.components.FormSectionLabel("Goal name")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = name, onValueChange = { name = it },
            placeholder = { Text("e.g. New Car") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Already saved ($currencySymbol, optional)")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = saved, onValueChange = { saved = it },
            placeholder = { Text("0") },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal
            ),
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Target date (optional)")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = deadline, onValueChange = { deadline = it },
            placeholder = { Text("e.g. 2026-12-31") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        }
        Spacer(Modifier.height(16.dp))
        if (targetNum.isFinite() && targetNum > 0) {
            val progress = ((saved.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0) / targetNum).coerceIn(0.0, 1.0)
            app.fynlo.ui.components.LightGroup {
                app.fynlo.ui.components.LightPair("Progress", (progress * 100).toInt().toString() + "%")
                androidx.compose.material3.LinearProgressIndicator(progress = { progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(16.dp))
        }
        app.fynlo.ui.components.LightDisclosure("Choose goal icon") {
        app.fynlo.ui.components.FormSectionLabel("Icon")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            app.fynlo.ui.components.GoalIcons.all.forEach { opt ->
                val selected = iconKey == opt.key
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) SemanticAmber.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    onClick = { iconKey = opt.key },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            opt.icon,
                            contentDescription = opt.label,
                            tint = if (selected) SemanticAmber
                                   else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        }

        // C22 (3.2.55) — linked account dropdown. Optional; "None" means no
        // link. When an account is picked, the goal card surfaces a "Linked
        // to: X" badge. Auto-deduct on contribution is a separate stage —
        // for now this is metadata-only.
        if (accounts.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            app.fynlo.ui.components.FormSectionLabel("Linked account (optional)")
            Spacer(Modifier.height(6.dp))
            ExposedDropdownMenuBox(
                expanded = acctExpanded,
                onExpandedChange = { acctExpanded = !acctExpanded }
            ) {
                OutlinedTextField(
                    value = linkedAccount.ifBlank { "None" },
                    onValueChange = {},
                    readOnly = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = acctExpanded) },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                        .fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    colors = app.fynlo.ui.components.lightFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = acctExpanded,
                    onDismissRequest = { acctExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("None") },
                        onClick = { linkedAccount = ""; acctExpanded = false }
                    )
                    accounts.forEach { acct ->
                        DropdownMenuItem(
                            text = { Text(acct) },
                            onClick = { linkedAccount = acct; acctExpanded = false }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

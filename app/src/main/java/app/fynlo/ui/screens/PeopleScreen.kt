package app.fynlo.ui.screens
import androidx.compose.foundation.background

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Payment
import app.fynlo.data.model.Person
import app.fynlo.logic.DebtLiabilityCalculator
import app.fynlo.logic.InterestEngine
import app.fynlo.ui.components.FynloConfirmDialog
import app.fynlo.ui.theme.*
import java.text.NumberFormat
import java.util.Locale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId


// ── Country code data ─────────────────────────────────────────────────────────
data class CountryCode(val code: String, val name: String) {
    val display get() = code
    val full    get() = "$code $name"
}

val COUNTRY_CODES = listOf(
    CountryCode("+91", "India"),
    CountryCode("+1", "USA/Canada"),
    CountryCode("+44", "UK"),
    CountryCode("+61", "Australia"),
    CountryCode("+971", "UAE"),
    CountryCode("+65", "Singapore"),
    CountryCode("+60", "Malaysia"),
    CountryCode("+966", "Saudi Arabia"),
    CountryCode("+974", "Qatar"),
    CountryCode("+968", "Oman"),
    CountryCode("+973", "Bahrain"),
    CountryCode("+49", "Germany"),
    CountryCode("+33", "France"),
    CountryCode("+81", "Japan"),
    CountryCode("+86", "China")
)

private fun displayContactId(name: String, id: String): String {
    val namePart = name
        .filter { it.isLetterOrDigit() }
        .take(8)
        .uppercase()
        .ifBlank { "CONTACT" }
    val idPart = id
        .filter { it.isLetterOrDigit() }
        .takeLast(4)
        .uppercase()
        .ifBlank { "0000" }
    return "$namePart-$idPart"
}

/** Parse a saved phone string into (CountryCode, localNumber).
 *  e.g. "+919876543210" becomes ("+91 India", "9876543210")
 *  Falls back to +91 India if no match. */
fun parsePhone(saved: String): Pair<CountryCode, String> {
    val clean = saved.trim()
    // Try longest prefix first so +971 beats +97
    val match = COUNTRY_CODES.sortedByDescending { it.code.length }
        .firstOrNull { clean.startsWith(it.code) }
    return if (match != null) {
        Pair(match, clean.removePrefix(match.code).trimStart())
    } else {
        Pair(COUNTRY_CODES.first(), clean)   // default India, keep as-is
    }
}

// ── Screens ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PeopleScreen(viewModel: FinanceViewModel) {
    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val people by viewModel.people.collectAsState()
    val borrowers by viewModel.borrowers.collectAsState()
    val debts by viewModel.debts.collectAsState()
    val payments by viewModel.payments.collectAsState()
    val debtPayments by viewModel.debtPayments.collectAsState()
    var searchQuery by remember { mutableStateOf("") }

    // C22 (3.2.71) — contacts import state. `loadedContacts` non-null
    // triggers the multi-select dialog. The permission launcher is wired
    // below; on grant it reads contacts off the IO dispatcher and pops
    // the dialog with the result.
    var loadedContacts by remember { mutableStateOf<List<app.fynlo.logic.ContactsReader.Entry>?>(null) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scope.launch(Dispatchers.IO) {
                val list = app.fynlo.logic.ContactsReader.read(context)
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    loadedContacts = list
                    if (list.isEmpty()) {
                        android.widget.Toast.makeText(
                            context,
                            "No contacts with phone numbers found on this device.",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        } else {
            android.widget.Toast.makeText(
                context,
                "Can't import without Contacts permission. Add contacts manually instead.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    // Existing people indexed by normalised phone digits so the import
    // dialog can hide rows that are already in the contact book.
    val existingPhones = remember(people) {
        people.map { it.phone.filter(Char::isDigit) }.filter { it.isNotEmpty() }.toSet()
    }
    val filteredPeople = remember(people, searchQuery) {
        if (searchQuery.isBlank()) people
        else people.filter {
            it.name.contains(searchQuery, ignoreCase = true) ||
            it.phone.contains(searchQuery, ignoreCase = true)
        }
    }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingPerson by remember { mutableStateOf<Person?>(null) }
    var historyPerson by remember { mutableStateOf<Person?>(null) }

    if (showAddDialog || editingPerson != null) {
        AddPersonDialog(
            initial   = editingPerson,
            onDismiss = { showAddDialog = false; editingPerson = null },
            onConfirm = { person, completed ->
                if (editingPerson != null) viewModel.updatePerson(person, completed)
                else viewModel.addPerson(person, completed)
            },
        )
    }

    historyPerson?.let { person ->
        PersonMoneyHistoryDialog(
            person = person,
            borrowers = borrowers,
            debts = debts,
            payments = payments,
            debtPayments = debtPayments,
            onDismiss = { historyPerson = null },
        )
    }

    // C22 (3.2.71) — contacts import multi-select dialog.
    loadedContacts?.let { contacts ->
        ImportContactsDialog(
            contacts = contacts,
            existingPhoneDigits = existingPhones,
            onDismiss = { loadedContacts = null },
            onImport = { picks ->
                scope.launch(Dispatchers.IO) {
                    picks.forEach { entry ->
                        viewModel.addPerson(Person(
                            // C03b Stage #4 (3.2.91) — switched from
                            // "P-${timestamp}-${hashSuffix}" (collision-prone
                            // under fast inserts; format-inconsistent with
                            // the rest of the codebase) to the canonical
                            // UUID v4 emitted by `Ids.newId()`.
                            id    = app.fynlo.logic.Ids.newId(),
                            name  = entry.name.trim(),
                            phone = entry.phone.trim(),
                        ))
                    }
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            "Imported ${picks.size} contact${if (picks.size == 1) "" else "s"}.",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        loadedContacts = null
                    }
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
        Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search contacts") },
            leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(20.dp)) },
            trailingIcon = { if (searchQuery.isNotEmpty()) IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Clear, "Clear search") } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            singleLine = true,
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        // C22 (3.2.71) — import from system Contacts. Permission requested
        // on tap; the contract auto-skips the prompt and proceeds straight
        // to read if it's already granted.
        TextButton(
            onClick = {
                permLauncher.launch(android.Manifest.permission.READ_CONTACTS)
            },
            modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 4.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        ) {
            Icon(Icons.Default.Contacts, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Import from Contacts", style = MaterialTheme.typography.labelMedium)
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .semantics { testTagsAsResourceId = true }
                .testTag("people_list"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = FabBottomPadding)
        ) {
            // C19 (3.2.43) — sub-header text only shown when the list has
            // contacts. On empty state the shared EmptyState body says the
            // same thing — removing the redundant double-explanation
            // (audit C19 "Contact Book: redundant double-explanation").

            if (people.isEmpty()) {
                item { EmptyPeopleState(onAdd = { showAddDialog = true }) }
            } else if (filteredPeople.isEmpty()) {
                item { EmptyPeopleSearchState(onClear = { searchQuery = "" }) }
            } else {
                itemsIndexed(filteredPeople, key = { _, p -> p.id }) { index, person ->
                    PersonCard(
                        person   = person,
                        onOpenHistory = { historyPerson = person },
                        onEdit   = { editingPerson = person },
                        onDelete = {
                            viewModel.deletePerson(person)

                        }
                    )
                    if (index < filteredPeople.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
                    }
                }
            }
        }
        } // close search Column
        FloatingActionButton(
            onClick = { showAddDialog = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp).size(54.dp),
            shape = RoundedCornerShape(8.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ) { Icon(Icons.Default.Add, contentDescription = "Add Contact") }
        }
    }
}

// ── PersonCard ────────────────────────────────────────────────────────────────

@Composable
fun PersonCard(person: Person, onOpenHistory: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    if (showDeleteConfirm) {
        FynloConfirmDialog(
            title = "Delete contact?",
            message = "Remove \"${person.name}\" from your contact book? Loans already linked to this contact are not affected. This cannot be undone.",
            confirmText = "Delete",
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                onDelete()
                showDeleteConfirm = false
            },
        )
    }
    // Parse stored phone for clean display
    val (countryCode, localNumber) = remember(person.phone) { parsePhone(person.phone) }
    val displayPhone = when {
        person.phone.isBlank()    -> null
        localNumber.isNotBlank()  -> "${countryCode.display} $localNumber"
        else                      -> person.phone
    }

        Row(
            modifier              = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface)
                .clickable(onClick = onOpenHistory)
                .padding(16.dp),
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                // Avatar
                Surface(
                    shape    = RoundedCornerShape(8.dp),
                    color    = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            person.name.take(1).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        person.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (person.id.isNotBlank()) {
                        Text(
                            displayContactId(person.name, person.id),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (displayPhone != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Phone,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                displayPhone,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            "No phone - tap edit to add",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, "More", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Money history") }, onClick = { menuOpen = false; onOpenHistory() })
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { menuOpen = false; onEdit() })
                    DropdownMenuItem(text = { Text("Delete", color = SemanticRed) },
                        onClick = { menuOpen = false; haptic.performHapticFeedback(HapticFeedbackType.LongPress); showDeleteConfirm = true })
                }
            }
        }
}

// ── AddPersonDialog ───────────────────────────────────────────────────────────

private data class PersonMoneyEntry(
    val date: String,
    val createdAt: Long,
    val title: String,
    val subtitle: String,
    val amount: Double,
    val positive: Boolean,
)

private fun personMatches(person: Person, peopleId: String, name: String, phone: String = ""): Boolean {
    if (peopleId.isNotBlank() && peopleId == person.id) return true
    val personPhone = person.phone.filter(Char::isDigit)
    val rowPhone = phone.filter(Char::isDigit)
    if (personPhone.isNotBlank() && rowPhone.isNotBlank() && personPhone == rowPhone) return true
    return name.equals(person.name, ignoreCase = true)
}

private fun moneyFormat(amount: Double): String {
    val fmt = NumberFormat.getCurrencyInstance(Locale.Builder().setLanguage("en").setRegion("IN").build())
    fmt.maximumFractionDigits = 0
    return fmt.format(amount)
}

@Composable
private fun PersonMoneyHistoryDialog(
    person: Person,
    borrowers: List<Borrower>,
    debts: List<Debt>,
    payments: List<Payment>,
    debtPayments: List<DebtPayment>,
    onDismiss: () -> Unit,
) {
    val personLoans = remember(person, borrowers) {
        borrowers.filter { personMatches(person, it.peopleId, it.name, it.phone) }
    }
    val personDebts = remember(person, debts) {
        debts.filter { personMatches(person, it.peopleId, it.name, it.phone) }
    }
    val loanIds = remember(personLoans) { personLoans.map { it.id }.toSet() }
    val debtIds = remember(personDebts) { personDebts.map { it.id }.toSet() }
    val personPayments = remember(payments, loanIds) { payments.filter { it.loanId in loanIds } }
    val personDebtPayments = remember(debtPayments, debtIds) { debtPayments.filter { it.debtId in debtIds } }

    val totalLent = personLoans.sumOf { it.amount }
    val totalBorrowed = personDebts.sumOf { it.amount }
    val receivableNow = personLoans.sumOf { loan ->
        if (loan.status == "WrittenOff") 0.0
        else app.fynlo.logic.InterestPolicy.borrowerPrincipalOutstanding(loan, personPayments.filter { it.loanId == loan.id }) +
            app.fynlo.logic.InterestPolicy.borrowerBreakdown(loan, personPayments.filter { it.loanId == loan.id }).due
    }
    val payableNow = personDebts.sumOf { debt ->
        app.fynlo.logic.InterestPolicy.debtPrincipalOutstanding(debt, personDebtPayments.filter { it.debtId == debt.id }) +
            app.fynlo.logic.InterestPolicy.debtBreakdown(debt, personDebtPayments.filter { it.debtId == debt.id }).due
    }
    val entries = remember(personLoans, personDebts, personPayments, personDebtPayments) {
        buildList {
            personLoans.forEach { loan ->
                add(PersonMoneyEntry(
                    date = loan.date,
                    createdAt = loan.createdAt,
                    title = "Loan given",
                    subtitle = listOfNotNull(
                        loan.sourceAccount.takeIf { it.isNotBlank() }?.let { "From $it" },
                        loan.intType.takeIf { it.isNotBlank() },
                        loan.status.takeIf { it.isNotBlank() },
                    ).joinToString(" • "),
                    amount = loan.amount,
                    positive = true,
                ))
            }
            personPayments.forEach { payment ->
                add(PersonMoneyEntry(
                    date = payment.date,
                    createdAt = payment.createdAt,
                    title = "Loan repayment received",
                    subtitle = listOf(payment.type, payment.mode, payment.notes).filter { it.isNotBlank() }.joinToString(" • "),
                    amount = payment.amount,
                    positive = false,
                ))
            }
            personDebts.forEach { debt ->
                add(PersonMoneyEntry(
                    date = debt.date,
                    createdAt = debt.createdAt,
                    title = "Debt taken",
                    subtitle = listOf(debt.type, debt.status, debt.notes).filter { it.isNotBlank() }.joinToString(" • "),
                    amount = debt.amount,
                    positive = false,
                ))
            }
            personDebtPayments.forEach { payment ->
                add(PersonMoneyEntry(
                    date = payment.date,
                    createdAt = payment.createdAt,
                    title = "Debt payment made",
                    subtitle = listOf(payment.type, payment.mode, payment.notes).filter { it.isNotBlank() }.joinToString(" • "),
                    amount = payment.amount,
                    positive = true,
                ))
            }
        }.sortedWith(compareByDescending<PersonMoneyEntry> { it.date }.thenByDescending { it.createdAt })
    }

    app.fynlo.ui.components.FormDialog(
        title = "${person.name} history",
        subtitle = "Loans, debts, and payments linked to this contact",
        onDismiss = onDismiss,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonHistoryMetric("You lent", moneyFormat(totalLent), Modifier.weight(1f))
            PersonHistoryMetric("You owe", moneyFormat(totalBorrowed), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonHistoryMetric("Receivable", moneyFormat(receivableNow), Modifier.weight(1f), Emerald600)
            PersonHistoryMetric("Payable", moneyFormat(payableNow), Modifier.weight(1f), SemanticRed)
        }

        Spacer(Modifier.height(16.dp))
        app.fynlo.ui.components.FormSectionLabel("Timeline")
        Spacer(Modifier.height(8.dp))
        if (entries.isEmpty()) {
            Text(
                "No loan or debt records are linked to this contact yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 18.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries) { entry -> PersonHistoryRow(entry) }
            }
        }
    }
}

@Composable
private fun PersonHistoryMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = valueColor)
        }
    }
}

@Composable
private fun PersonHistoryRow(entry: PersonMoneyEntry) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (entry.positive) Emerald500.copy(alpha = 0.12f) else SemanticRed.copy(alpha = 0.10f),
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.Person,
                        contentDescription = null,
                        tint = if (entry.positive) Emerald600 else SemanticRed,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                Text(
                    listOf(entry.date, entry.subtitle).filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                moneyFormat(entry.amount),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = if (entry.positive) Emerald600 else SemanticRed,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPersonDialog(initial: Person? = null, onDismiss: () -> Unit, onConfirm: (Person, app.fynlo.delegate.EntryResult) -> Unit) {
    val submission = remember { app.fynlo.ui.components.EntrySubmission() }
    val isEdit = initial != null
    var name  by remember { mutableStateOf(initial?.name ?: "") }
    val id = remember(initial?.id) { initial?.id ?: app.fynlo.logic.Ids.newId() }
    val displayId = remember(name, id) { displayContactId(name, id) }

    // Parse existing phone
    val (initCode, initNumber) = remember { parsePhone(initial?.phone ?: "") }
    var selectedCode by remember { mutableStateOf(initCode) }
    var phoneNumber  by remember { mutableStateOf(initNumber) }
    var codeExpanded by remember { mutableStateOf(false) }

    // Live preview of the full number
    val fullPhone = if (phoneNumber.isNotBlank()) "${selectedCode.code}$phoneNumber" else ""

    // C22 dialog universalization (3.2.54) — migrated to canonical FormDialog.
    app.fynlo.ui.components.FormDialog(
        title = if (isEdit) "Edit contact" else "Add contact",
        saving = submission.saving,
        onDismiss = onDismiss,
        footer = {
            Column {
                submission.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                app.fynlo.ui.components.FormPrimaryButton(
                    text = if (submission.saving) "Saving…" else if (isEdit) "Update contact" else "Save contact",
                    enabled = name.isNotBlank(),
                    saving = submission.saving,
                    onClick = {
                        submission.submit(onDismiss) { done ->
                            onConfirm(Person(id = id, name = name.trim(), phone = fullPhone.trim()), done)
                        }
                    },
                )
                app.fynlo.ui.components.DisabledButtonHint(
                    if (name.isBlank()) "Enter a name to continue" else null
                )
            }
        },
    ) {
        app.fynlo.ui.components.LightGroup {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                contentAlignment = Alignment.Center) {
                Text(name.trim().split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "＋" },
                    style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
            }
        app.fynlo.ui.components.FormSectionLabel("Full name")
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = name, onValueChange = { name = it },
            placeholder = { Text("e.g. Priya Sharma") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = app.fynlo.ui.components.lightFieldColors()
        )

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Phone number (for WhatsApp / SMS)")
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExposedDropdownMenuBox(
                expanded = codeExpanded,
                onExpandedChange = { codeExpanded = !codeExpanded },
                modifier = Modifier.width(120.dp)
            ) {
                OutlinedTextField(
                    value = selectedCode.display,
                    onValueChange = {},
                    readOnly = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = codeExpanded) },
                    singleLine = true,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                        .width(120.dp),
                    colors = app.fynlo.ui.components.lightFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = codeExpanded,
                    onDismissRequest = { codeExpanded = false }
                ) {
                    COUNTRY_CODES.forEach { cc ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    cc.full,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            onClick = { selectedCode = cc; codeExpanded = false }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = phoneNumber,
                onValueChange = { phoneNumber = it.filter { c -> c.isDigit() } },
                placeholder = { Text("9876543210") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f),
                colors = app.fynlo.ui.components.lightFieldColors()
            )
        }

        if (phoneNumber.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                shape = RoundedCornerShape(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Default.Phone,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "WhatsApp will use: $fullPhone",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        }
        Spacer(Modifier.height(16.dp))
        app.fynlo.ui.components.LightGroup {
            app.fynlo.ui.components.LightPair("Contact ID", displayId)
        }
        Spacer(Modifier.height(16.dp))
        Text("Saving this contact won’t send a message.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
    }
}

// ── Empty state ───────────────────────────────────────────────────────────────

/**
 * C19 (3.2.43) — bespoke EmptyPeopleState migrated to the shared
 * [EmptyState] composable per audit §C19. Wraps in a centred Box so the
 * EmptyState (which uses `fillMaxSize`) renders inside the LazyColumn item
 * slot without expanding to swallow the rest of the screen.
 */
@Composable
fun EmptyPeopleState(onAdd: () -> Unit = {}) {
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp)) {
        app.fynlo.ui.theme.EmptyState(
            icon        = Icons.Default.Person,
            title       = "No contacts yet",
            subtitle    = "Contacts link loans to people and enable WhatsApp / SMS reminders.",
            actionLabel = "Add contact",
            onAction    = onAdd,
        )
    }
}

@Composable
fun EmptyPeopleSearchState(onClear: () -> Unit = {}) {
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                modifier = Modifier.size(44.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            )
            Text(
                "No matching contacts",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "Clear search to see everyone in your contact book.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onClear) {
                Text("Clear search")
            }
        }
    }
}

/**
 * C22 (3.2.71) — multi-select dialog for system-Contacts import.
 *
 * Surfaces every readable contact with an in-line checkbox; pre-checks
 * nothing (user opts in deliberately). Contacts whose number already
 * exists in the Fynlo contact book (matched on normalised digits) are
 * hidden — re-importing them would create duplicates, and we want the
 * dialog to focus on "what's new".
 *
 * Quick-search filter at the top so a phone with hundreds of contacts
 * stays browseable. "Select all" / "Clear" buttons act on the filtered
 * subset so the user can bulk-import a search-narrowed group.
 */
@Composable
private fun ImportContactsDialog(
    contacts: List<app.fynlo.logic.ContactsReader.Entry>,
    existingPhoneDigits: Set<String>,
    onDismiss: () -> Unit,
    onImport: (List<app.fynlo.logic.ContactsReader.Entry>) -> Unit,
) {
    // Hide already-imported contacts to keep the list focused on new ones.
    val newContacts = remember(contacts, existingPhoneDigits) {
        contacts.filter { entry ->
            val digits = entry.phone.filter(Char::isDigit)
            digits.isEmpty() || digits !in existingPhoneDigits
        }
    }
    var query by remember { mutableStateOf("") }
    val filtered = remember(newContacts, query) {
        if (query.isBlank()) newContacts
        else newContacts.filter {
            it.name.contains(query, ignoreCase = true) ||
            it.phone.contains(query)
        }
    }
    // Selection keyed by index into the unchanged `newContacts` list.
    val selected = remember(contacts) { mutableStateMapOf<Int, Boolean>() }
    val newIndexByEntry = remember(newContacts) { newContacts.withIndex().associate { (i, e) -> e to i } }
    val pickedCount = selected.count { it.value }

    app.fynlo.ui.components.FormDialog(
        title = "Import contacts",
        onDismiss = onDismiss,
    ) {
        Text(
            if (newContacts.isEmpty()) "No new contacts to import - your contact book already covers everyone with a phone number."
            else "${newContacts.size} contacts available. Tick the ones you want to add.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (newContacts.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search name or number") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                colors = app.fynlo.ui.components.lightFieldColors()
            )

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    filtered.forEach { selected[newIndexByEntry[it] ?: -1] = true }
                }) { Text("Select all (${filtered.size})", style = MaterialTheme.typography.labelSmall) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    filtered.forEach { selected[newIndexByEntry[it] ?: -1] = false }
                }) { Text("Clear", style = MaterialTheme.typography.labelSmall) }
                Spacer(Modifier.weight(1f))
                Text("$pickedCount picked",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(filtered, key = { it.name + it.phone }) { entry ->
                    val idx = newIndexByEntry[entry] ?: return@items
                    val isPicked = selected[idx] == true
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                            .clickable { selected[idx] = !isPicked }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = isPicked, onCheckedChange = { selected[idx] = it })
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                            Text(entry.phone,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                val picks = selected.filter { it.value }.keys.mapNotNull { newContacts.getOrNull(it) }
                onImport(picks)
            },
            enabled = pickedCount > 0,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(),
        ) {
            Text(
                if (pickedCount == 0) "Pick at least one contact"
                else "Import $pickedCount contact${if (pickedCount == 1) "" else "s"}",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            )
        }
    }
}

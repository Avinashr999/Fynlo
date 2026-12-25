package app.fynlo.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoneyOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.core.net.toUri
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Payment
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.DateUtils
import app.fynlo.logic.InterestEngine
import app.fynlo.logic.MoneyTrail
import app.fynlo.logic.LoanCollections
import app.fynlo.ui.components.DatePickerField
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.fynlo.ui.components.AddLendingDialog
import app.fynlo.ui.components.CollectPaymentDialog
import app.fynlo.ui.components.FynloConfirmDialog
import app.fynlo.ui.components.FormDialog
import app.fynlo.ui.components.ProofAttachmentSection
import app.fynlo.ui.components.WaiveInterestDialog
import java.util.*
import app.fynlo.ui.theme.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerDetailScreen(
    borrowerId: String,
    viewModel: FinanceViewModel,
    onNavigateBack: () -> Unit
) {
        val haptic = LocalHapticFeedback.current
val borrowers by viewModel.borrowers.collectAsState()
    val allPayments by viewModel.payments.collectAsState()
    val proofAttachments by viewModel.proofAttachments.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val transactions by viewModel.transactions.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val currencyCode = currentProject?.currency ?: "INR"
    val locale = LocalLocale.current.platformLocale

    // C11 (3.2.40) - user's Date Format pref for the loan-statement PDF.
    val dateFormat by app.fynlo.data.UserPreferences.dateFormat(androidx.compose.ui.platform.LocalContext.current)
        .collectAsState(initial = app.fynlo.logic.DateUtils.DEFAULT_COMPACT_PATTERN)

    val borrower = borrowers.find { it.id == borrowerId }

    if (borrower == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Contact not found")
        }
        return
    }

    val loanPayments = allPayments
        .filter { it.loanId == borrowerId }
        .sortedByDescending { it.date }
    val starts by viewModel.collectionStarts.collectAsState()
    val ledgerDay by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
    val collectionStart = LoanCollections.startFor(borrower, starts, ledgerDay)
    val collections = LoanCollections.calculate(borrower, loanPayments, ledgerDay.toString(), collectionStart)
    var choosingPeriod by remember(borrower.id) { mutableStateOf(false) }
    val hideCollections by viewModel.isPrivacyMode.collectAsState()
    val currentCollected = CurrencyFormatter.exact(collections.currentPeriod, currencyCode, locale)
    val lifetimeCollected = CurrencyFormatter.exact(collections.lifetime, currencyCode, locale)
    val periodStart = DateUtils.formatToDisplay(collectionStart)
    val loanProofs = proofAttachments.filter { it.ownerType == "loan" && it.ownerId == borrowerId }

    val usePaise = app.fynlo.logic.InterestPolicy.usesPaiseMethod(borrower.intType)
    val loanSnapshot = app.fynlo.logic.InterestPolicy.borrowerSnapshot(borrower, loanPayments)
    val interestBreakdown = loanSnapshot.interestBreakdown
    val interest = interestBreakdown.accrued
    val interestOutstanding = loanSnapshot.interestDue
    val advanceInterest = if (usePaise) 0.0 else interestBreakdown.paidAhead
    val principalOutstanding = loanSnapshot.principalOutstanding
    val totalOutstanding = loanSnapshot.totalReceivable
    val accountIdToName = remember(accounts) { accounts.associate { it.id to it.name } }
    val moneyTrail = remember(borrower, loanPayments, transactions, accountIdToName) {
        MoneyTrail.borrower(borrower, loanPayments, transactions, accountIdToName)
    }

    val context = androidx.compose.ui.platform.LocalContext.current

    var showEditDialog    by remember { mutableStateOf(false) }
    var showCollectDialog by remember { mutableStateOf(false) }
    var showWaiveInterestDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // C12 Stage 3 (3.2.28) - new action surfaces lifted from LendingCard.
    var showReminderPicker by remember { mutableStateOf(false) }
    var showDefaultConfirm by remember { mutableStateOf(false) }
    var showWriteOffConfirm by remember { mutableStateOf(false) }
    var showEffectiveReturn by remember { mutableStateOf(false) }
    var showPaymentHistory by remember { mutableStateOf(false) }
    var deleteInProgress by remember(borrower.id) { mutableStateOf(false) }
    var defaultInProgress by remember(borrower.id) { mutableStateOf(false) }
    var writeOffInProgress by remember(borrower.id) { mutableStateOf(false) }

    if (choosingPeriod && !hideCollections) {
        CollectionPeriodDialog(
            borrower, loanPayments, collectionStart, ledgerDay, currencyCode, locale,
            onDismiss = { choosingPeriod = false },
            onApply = { start ->
                viewModel.setCollectionStart(borrower, start)
                choosingPeriod = false
            },
        )
    }

    if (showEditDialog) {
        AddLendingDialog(
            viewModel = viewModel,
            onDismiss = { showEditDialog = false },
            onConfirm = viewModel::updateBorrowerWithSource,
            initialBorrower = borrower
        )
    }

    var targetId by remember(borrower.id, showCollectDialog) { mutableStateOf<String?>(null) }
    if (showCollectDialog) {
        var split by remember(borrower.id) { mutableStateOf(false) }
        var total by remember(borrower.id) { mutableStateOf("") }
        var pending by remember(borrower.id) { mutableStateOf<Pair<Payment, String>?>(null) }
        val first = pending
        val options = borrowers.filter {
            it.projectId == borrower.projectId && (it.id == borrower.id ||
                it.name.trim().equals(borrower.name.trim(), true) ||
                (borrower.peopleId.isNotBlank() && it.peopleId == borrower.peopleId))
        }
        val target = if (options.size == 1 && !split && targetId == null) borrower else options.singleOrNull { it.id == targetId }
        if (target == null) {
            AlertDialog(
                onDismissRequest = { showCollectDialog = false },
                title = { Text("Which loan received this payment?") },
                text = {
                    Column {
                        if (first == null) {
                            FilterChip(selected = split, onClick = { split = !split },
                                label = { Text("Split one receipt across two loans") })
                            if (split) OutlinedTextField(total, { total = it }, singleLine = true,
                                label = { Text("Full receipt amount") })
                        } else Text("First share ${first.first.amount} on ${first.first.date} into ${first.second}. Choose the second loan. Nothing saved yet.")
                        LazyColumn {
                            options.filter { it.id != first?.first?.loanId }.forEach { loan ->
                                item(key = loan.id) {
                                    TextButton(enabled = !split || total.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true, onClick = { targetId = loan.id }) {
                                        Text("${loan.name} #${loan.id.takeLast(6)} | ${loan.date} | Principal " +
                                            CurrencyFormatter.exact(loan.amount, currencyCode, locale) +
                                            " | " + loan.sourceAccount.ifBlank { "Account unknown" })
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showCollectDialog = false }) { Text("Cancel") } }
            )
        } else key(target.id) {
            CollectPaymentDialog(
                borrower = target,
                payments = allPayments.filter { it.loanId == target.id },
                accounts = if (first == null) accounts else accounts.filter { it.name == first.second },
                currencyCode = currencyCode,
                action = if (!split) "Record" else if (first == null) "Next with" else "Preview split",
                onDismiss = { showCollectDialog = false },
                onConfirm = { payment, dest, completed ->
                    if (split && first == null) {
                        pending = payment.copy(projectId = target.projectId) to dest
                        targetId = null
                    } else {
                        if (first == null) viewModel.collectLoanPayment(payment, dest, completed)
                        else {
                            val full = total.toDouble()
                            viewModel.bookRepairDelegate.preview("Split $full into ${first.second} | #${first.first.loanId.takeLast(6)} and #${target.id.takeLast(6)}") {
                                previewSplitReceipt(first.first, payment.copy(projectId = target.projectId), first.second, full)
                            }
                            showCollectDialog = false
                        }
                    }
                }
            )
        }
    }

    if (showWaiveInterestDialog) {
        WaiveInterestDialog(
            title = "Waive interest",
            subtitle = "For: ${borrower.name}",
            maxWaivable = interestOutstanding,
            onDismiss = { showWaiveInterestDialog = false },
            onConfirm = { amount, reason ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel.waiveBorrowerInterest(borrower, amount, reason)

                showWaiveInterestDialog = false
            },
            currencyCode = currencyCode,
        )
    }

    if (showDeleteConfirm) {
        FynloConfirmDialog(
            title = "Delete borrower?",
            message = "This will delete ${borrower.name} and all payment records linked to this loan. The account balance will be reversed.",
            confirmText = "Delete",
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                if (!deleteInProgress) {
                    deleteInProgress = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.deleteBorrower(borrower)

                    showDeleteConfirm = false
                    onNavigateBack()
                }
            },
        )
    }

    // C12 Stage 3 - Send Reminder picker. Consolidates the previously-separate
    // WhatsApp and SMS list-row icons into a single channel-picker dialog per
    // audit sectionC12 #8. The smart message builder (overdue-aware, includes per-day
    // interest accrual) was lifted from the old LendingCard.
    if (showReminderPicker) {
        val phone = borrower.phone.trim()
        val intlPhone = remember(phone) {
            val p = phone.replace(" ", "").replace("-", "")
            when {
                p.startsWith("+") -> p
                p.startsWith("91") && p.length == 12 -> "+$p"
                p.length == 10 -> "+91$p"
                else -> p
            }
        }
        val today    = remember { java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) }
        val daysOverdue: Long = if (borrower.due.isNotBlank() && borrower.due < today) {
            InterestEngine.daysBetween(borrower.due, today)
        } else 0L
        val daysSince = InterestEngine.daysBetween(borrower.date, today)
        val waMsg = buildString {
            appendLine("Hi ${borrower.name},")
            appendLine()
            if (daysOverdue > 0) {
                appendLine("This is a reminder that your loan repayment is *${app.fynlo.logic.pluralize(daysOverdue, "day")} overdue*.")
                appendLine()
                appendLine("*Loan Summary:*")
                appendLine("* Principal: ${CurrencyFormatter.detail(borrower.amount, currencyCode, locale)}")
                if (borrower.rate > 0) appendLine("* Interest accrued (${borrower.rate}% ${InterestEngine.label(borrower.intType, borrower.compoundFrequency)}): ${CurrencyFormatter.detail(interest, currencyCode, locale)}")
                if (collections.lifetime > 0) {
                    appendLine("* Paid since $periodStart: $currentCollected")
                    appendLine("* Lifetime paid (includes this period): $lifetimeCollected")
                }
                appendLine("* *Total outstanding: ${CurrencyFormatter.detail(totalOutstanding, currencyCode, locale)}*")
                appendLine()
                append("Please arrange payment at your earliest. ")
                if (borrower.rate > 0) {
                    val dailyRate = borrower.amount * borrower.rate / 36500.0
                    append("Interest is adding ~${CurrencyFormatter.detail(dailyRate, currencyCode, locale)}/day.")
                }
            } else {
                val dueInfo = if (borrower.due.isNotBlank()) {
                    val daysLeft = InterestEngine.daysBetween(today, borrower.due)
                    " (due in ${app.fynlo.logic.pluralize(daysLeft, "day")})"
                } else ""
                appendLine("This is a friendly reminder about your outstanding loan$dueInfo.")
                appendLine()
                appendLine("*Loan Summary:*")
                appendLine("* Principal: ${CurrencyFormatter.detail(borrower.amount, currencyCode, locale)}")
                if (borrower.rate > 0) appendLine("* Interest so far ($daysSince days @ ${borrower.rate}%): ${CurrencyFormatter.detail(interest, currencyCode, locale)}")
                if (collections.lifetime > 0) {
                    appendLine("* Paid since $periodStart: $currentCollected")
                    appendLine("* Lifetime paid (includes this period): $lifetimeCollected")
                }
                appendLine("* *Outstanding: ${CurrencyFormatter.detail(totalOutstanding, currencyCode, locale)}*")
                appendLine()
                append("Kindly arrange repayment at your convenience. Thank you!")
            }
            appendLine(); append("- Fynlo Ledger")
        }.trimEnd()
        val smsMsg = buildString {
            if (daysOverdue > 0) append("Hi ${borrower.name}, your loan of ${CurrencyFormatter.detail(borrower.amount, currencyCode, locale)} is $daysOverdue days overdue. ")
            else append("Hi ${borrower.name}, loan reminder: ")
            append("Outstanding: ${CurrencyFormatter.detail(totalOutstanding, currencyCode, locale)}")
            if (borrower.rate > 0) append(" (incl. interest)")
            append(". Please repay soon. -Fynlo Ledger")
        }

        FormDialog(
            title = "Send Reminder",
            subtitle = if (phone.isBlank()) "Add a phone number before sending reminders." else "Send to $phone",
            onDismiss = { showReminderPicker = false },
        ) {
            if (phone.isBlank()) {
                Text(
                    "No phone number on file. Tap Edit to add one before sending reminders.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "WhatsApp uses the full message. SMS is trimmed to the essentials.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showReminderPicker = false }) { Text("Close") }
                if (phone.isNotBlank()) {
                    TextButton(onClick = {
                        context.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_SENDTO,
                                "smsto:$intlPhone".toUri()
                            ).apply { putExtra("sms_body", smsMsg) }
                        )
                        showReminderPicker = false
                    }) {
                        Icon(Icons.Default.Sms, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("SMS")
                    }
                    TextButton(onClick = {
                        val uri = "https://wa.me/$intlPhone?text=${android.net.Uri.encode(waMsg)}".toUri()
                        try {
                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
                        } catch (_: Exception) {
                            context.startActivity(android.content.Intent.createChooser(
                                android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_TEXT, waMsg)
                                }, "Send Reminder"
                            ))
                        }
                        showReminderPicker = false
                    }) {
                        Icon(Icons.Default.Call, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("WhatsApp")
                    }
                }
            }
        }
    }

    // C12 Stage 3 - Mark NPA / Restore confirmation (lifted from LendingScreen).
    if (showDefaultConfirm) {
        val isCurrentlyDefaulted = borrower.status == "Defaulted"
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showDefaultConfirm = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.86f),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
                shadowElevation = 12.dp,
                border = androidx.compose.foundation.BorderStroke(0.8.dp, TemplateBorder),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text(
                        if (isCurrentlyDefaulted) "Restore to Performing?" else "Mark as Defaulted?",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (isCurrentlyDefaulted)
                            "This will mark ${borrower.name} as active again and unfreeze interest accrual from today."
                        else
                            "Interest will be frozen at today's value. ${borrower.name} will be marked NPA.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { showDefaultConfirm = false }) { Text("Cancel") }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = {
                                if (!defaultInProgress) {
                                    defaultInProgress = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (isCurrentlyDefaulted) viewModel.restoreBorrowerToActive(borrower)
                                    else viewModel.markBorrowerDefaulted(borrower)
                                    showDefaultConfirm = false
                                }
                            },
                            enabled = !defaultInProgress,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isCurrentlyDefaulted) Emerald500 else app.fynlo.ui.theme.SemanticAmber
                            )
                        ) { Text(if (isCurrentlyDefaulted) "Restore" else "Mark NPA") }
                    }
                }
            }
        }
    }

    // C12 Stage 3 - Write Off confirmation (lifted from LendingScreen).
    if (showWriteOffConfirm) {
        FynloConfirmDialog(
            title = "Write off bad debt?",
            message = "This creates a Bad Debt expense and removes ${borrower.name} from receivables. Use this only when the amount is no longer recoverable.",
            confirmText = "Write off",
            destructive = true,
            onDismiss = { showWriteOffConfirm = false },
            onConfirm = {
                if (!writeOffInProgress) {
                    writeOffInProgress = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.writeOffBorrower(borrower)
                    showWriteOffConfirm = false
                    onNavigateBack()
                }
            },
        )
    }

    Scaffold(
        topBar = {
            LedgerDetailTopBar(
                title = borrower.name,
                subtitle = "Loan statement · #${borrower.id.takeLast(6)}",
                onNavigateBack = onNavigateBack,
            ) {
                LedgerTopBarActionButton(
                    icon = Icons.Default.Edit,
                    contentDescription = "Edit",
                    onClick = { showEditDialog = true },
                )
                    StatementActions(
                        onDelete = { showDeleteConfirm = true },
                        onReminder = { showReminderPicker = true },
                        onChangeStatus = { showDefaultConfirm = true },
                        defaulted = borrower.status == "Defaulted",
                        onWriteOff = if (totalOutstanding > 0) ({ showWriteOffConfirm = true }) else null,
                        onWaive = if (borrower.rate > 0 && interestOutstanding > 0)
                            ({ showWaiveInterestDialog = true }) else null,
                        onExport = {
                        // C21 Stage 1 - standardized filename + identity row
                        // (project + signed-in email on the PDF cover).
                        val file = app.fynlo.logic.ExportUtility.exportCacheFile(
                            context,
                            app.fynlo.logic.ExportUtility.filename("LoanStatement", borrower.name, "pdf")
                        )
                        file.outputStream().use { os ->
                            app.fynlo.logic.ExportUtility.generateLoanStatementPDF(
                                os, borrower, loanPayments, interest, totalOutstanding,
                                currencyCode = currencyCode,
                                projectName  = currentProject?.name ?: "Personal",
                                userEmail    = app.fynlo.data.AuthManager().userEmail,
                                dateFormat   = dateFormat,
                                collectionStart = collectionStart,
                            )
                        }
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context, "${context.packageName}.provider", file
                        )
                        context.startActivity(android.content.Intent.createChooser(
                            android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "application/pdf"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, "Share Loan Statement"
                        ))
                    },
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
                        payable = false, settled = totalOutstanding <= 0.0,
                    )
                    val hiddenReview by viewModel.isPrivacyMode.collectAsState()
                    if (!hiddenReview) loanPayments.forEach { payment ->
                        val part = app.fynlo.logic.InterestPolicy.paymentInterestAmount(payment)
                        if (app.fynlo.logic.InterestPolicy.isUnclearInterestPayment(payment.interestAllocationType, part) ||
                            app.fynlo.logic.InterestPolicy.isStaleCurrentPeriodInterest(payment.interestAllocationType,
                                part, payment.interestPeriodStartDate, borrower.date)) {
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
                        text = "Collect payment",
                        icon = Icons.Default.Payments,
                        onClick = { showCollectDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        emphasized = true,
                    )
                }
                    if (borrower.interestWaived > 0.0) {
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Interest before reduction: ${CurrencyFormatter.exact(interest, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "Reduced / waived: -${CurrencyFormatter.exact(borrower.interestWaived, currencyCode, locale)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (advanceInterest > 0.01) {
                        Spacer(Modifier.height(10.dp))
                        InterestPaidAheadNotice(
                            title = "Interest paid ahead",
                            body = "Interest due is zero for now because extra interest was already collected. Interest will continue adding from the loan date.",
                            advance = CurrencyFormatter.exact(advanceInterest, currencyCode, locale),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                app.fynlo.ui.theme.LedgerPanel {
                    DetailHeading("Loan details")
                    Spacer(Modifier.height(8.dp))
                    StatementLine("Disbursed from", moneyTrail.disbursedFrom)
                    StatementLine("Recorded lending date", DateUtils.formatToDisplay(borrower.date))
                    StatementLine("Due date", borrower.due.takeIf { it.isNotBlank() }?.let { DateUtils.formatToDisplay(it) } ?: "No due date")
                    if (borrower.interestStopDate.isNotBlank()) {
                        StatementLine("Interest stops on", DateUtils.formatToDisplay(borrower.interestStopDate))
                    }
                    StatementLine("Interest rate", interestRateLabel(borrower.rate))
                    StatementLine("Interest method", interestMethodLabel(borrower.rate, borrower.intType, borrower.compoundFrequency))
                    Spacer(Modifier.height(8.dp))
                    app.fynlo.ui.components.LightDisclosure("Money trail") {
                    MoneyTrailSummaryCard(
                        rows = listOf(
                            "Given" to "${CurrencyFormatter.exact(moneyTrail.principalGiven, currencyCode, locale)} from ${moneyTrail.disbursedFrom}",
                            "Principal applied to loan" to CurrencyFormatter.exact(moneyTrail.principalCollected, currencyCode, locale),
                            "Remaining principal" to CurrencyFormatter.exact(moneyTrail.remainingPrincipal, currencyCode, locale),
                            "Linked records" to "${moneyTrail.linkedTransactionCount} transactions, ${moneyTrail.paymentCount} payments",
                        )
                    )
                    }
                }
            }

            item {
                app.fynlo.ui.components.LightDisclosure("Collections") {
                    StatementLine("Lifetime collections", if (hideCollections) "Hidden" else lifetimeCollected)
                    StatementLine("Collected since $periodStart", if (hideCollections) "Hidden" else currentCollected)
                    if (!hideCollections) {
                        OutlinedButton(onClick = { choosingPeriod = true }) { Text("Change collection period") }
                        if (loanPayments.any { it.date < borrower.date }) {
                            Text("Some payments predate the recorded loan date. They remain in lifetime collections. The original date may need review.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text("Lifetime includes the current period. Receipt dates determine these totals.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            item {
                LoanExpandableSection(
                    title = "Payment History",
                    subtitle = if (loanPayments.isEmpty()) "No payments collected yet"
                               else app.fynlo.logic.pluralize(loanPayments.size, "payment"),
                    expanded = showPaymentHistory,
                    onToggle = { showPaymentHistory = !showPaymentHistory },
                ) {
                    if (loanPayments.isEmpty()) {
                        Text(
                            "No payments collected yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column {
                            loanPayments.forEach { payment ->
                                PaymentItem(payment, currencyCode, locale, when {
                                    payment.date > ledgerDay.toString() -> "Upcoming"
                                    payment.date >= collectionStart -> "This period"
                                    else -> "Earlier"
                                })
                            }
                        }
                    }
                }
            }

            // 3.2.83 - XIRR (effective annualised return) on this loan.
            // Cashflows from lender's perspective:
            //   - principal disbursed on `loanDate` as a NEGATIVE outflow
            //   - each Payment received as a POSITIVE inflow on its date
            //   - imputed current `totalOutstanding` at today's date as a
            //     POSITIVE "if I called the loan now" cashflow, so XIRR
            //     stays meaningful for ongoing loans (not yet fully paid).
            //     Excel / Sheets `XIRR` does the same when modelling
            //     mark-to-market on an open position.
            // Hidden when there are no payments OR the math degenerates
            // (single cashflow, no inflows, etc.). Format renders "-" then.
            if (loanPayments.isNotEmpty()) {
                item {
                    val xirr = remember(loanPayments, borrower, totalOutstanding) {
                        val flows = mutableListOf<app.fynlo.logic.XirrCalculator.Cashflow>()
                        flows += app.fynlo.logic.XirrCalculator.Cashflow(
                            amount = -borrower.amount,
                            date   = borrower.date,
                        )
                        loanPayments.forEach { p ->
                            flows += app.fynlo.logic.XirrCalculator.Cashflow(p.amount, p.date)
                        }
                        if (totalOutstanding > 0.01) {
                            flows += app.fynlo.logic.XirrCalculator.Cashflow(
                                amount = totalOutstanding,
                                date   = java.time.LocalDate.now()
                                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                            )
                        }
                        app.fynlo.logic.XirrCalculator.calc(flows)
                    }
                    if (!xirr.isNaN()) {
                        val xirrColor = if (xirr >= 0) Emerald500 else SemanticRed
                        LoanExpandableSection(
                            title = "Effective return",
                            subtitle = "Annualised return across repayments (XIRR)",
                            expanded = showEffectiveReturn,
                            onToggle = { showEffectiveReturn = !showEffectiveReturn },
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
                }
            }

            item {
                ProofAttachmentSection(
                    title = "Loan proof",
                    attachments = loanProofs,
                    onAddProof = { name, type, uri ->
                        viewModel.addProofAttachment("loan", borrower.id, name, type, uri)
                    },
                    onDeleteProof = viewModel::deleteProofAttachment,
                )
            }

            if (borrower.notes.isNotBlank()) {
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
                        Text(borrower.notes, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun LoanExpandableSection(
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
fun PaymentItem(payment: Payment, currencyCode: String, locale: Locale, period: String) {
    val interest = app.fynlo.logic.InterestPolicy.paymentInterestAmount(payment)
    val title = paymentHistoryTitle(
        principal = payment.principal,
        interest = interest,
        allocationType = payment.interestAllocationType,
        isDebt = false,
    ).ifBlank { payment.type.ifBlank { "Repayment" } }
    val details = paymentHistoryDetails(
        principal = payment.principal,
        interest = interest,
        allocationType = payment.interestAllocationType,
        periodStart = payment.interestPeriodStartDate,
        periodEnd = payment.interestPeriodEndDate,
        notes = payment.notes,
        currencyCode = currencyCode,
        locale = locale,
        isDebt = false,
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).detailTile().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(Emerald500.copy(alpha = 0.09f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Payments,
                contentDescription = null,
                tint = Emerald500,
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
                "${DateUtils.formatToDisplay(payment.date)} · $period",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            details.forEach { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            "+${CurrencyFormatter.exact(payment.amount, currencyCode, locale)}",
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.SemiBold,
                color = Emerald500
            )
        )
    }
}

fun paymentHistoryTitle(
    principal: Double,
    interest: Double,
    allocationType: String,
    isDebt: Boolean,
): String {
    if (principal > 0.01 && interest > 0.01) return "Mixed payment"
    if (principal > 0.01) return if (isDebt) "Principal paid" else "Principal collected"
    if (interest <= 0.01) return ""
    return when (allocationType) {
        app.fynlo.logic.InterestPolicy.OLD_PERIOD_INTEREST -> "Older interest"
        app.fynlo.logic.InterestPolicy.ADVANCE_INTEREST -> "Interest paid ahead"
        app.fynlo.logic.InterestPolicy.EXTRA_INTEREST -> "Extra interest"
        app.fynlo.logic.InterestPolicy.UNKNOWN_REVIEW, "" -> "Interest needs review"
        else -> if (isDebt) "Interest paid" else "Interest collected"
    }
}

fun paymentHistoryDetails(
    principal: Double,
    interest: Double,
    allocationType: String,
    periodStart: String,
    periodEnd: String,
    notes: String,
    currencyCode: String,
    locale: Locale,
    isDebt: Boolean,
): List<String> = buildList {
    val parts = mutableListOf<String>()
    if (principal > 0.01) {
        parts += "${if (isDebt) "Principal paid" else "Principal collected"} ${CurrencyFormatter.exact(principal, currencyCode, locale)}"
    }
    if (interest > 0.01) {
        parts += "${if (isDebt) "Interest paid" else "Interest collected"} ${CurrencyFormatter.exact(interest, currencyCode, locale)}"
    }
    if (parts.isNotEmpty()) add(parts.joinToString(" * "))

    if (interest > 0.01 && periodStart.isNotBlank()) {
        val end = periodEnd.takeIf { it.isNotBlank() } ?: "ongoing"
        add("Interest covers ${DateUtils.formatToDisplay(periodStart)} to ${if (end == "ongoing") end else DateUtils.formatToDisplay(end)}")
    }

    when (allocationType) {
        app.fynlo.logic.InterestPolicy.OLD_PERIOD_INTEREST ->
            add("Saved for an older period. It is not reducing interest due now.")
        app.fynlo.logic.InterestPolicy.EXTRA_INTEREST ->
            add("Saved as extra interest. It is not reducing interest due now.")
        app.fynlo.logic.InterestPolicy.UNKNOWN_REVIEW, "" ->
            if (interest > 0.01) add("Choose where this interest belongs before closing the month.")
    }

    if (notes.isNotBlank()) add(notes)
}

@Composable
fun DetailItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold))
    }
}

@Composable
fun MoneyTrailSummaryCard(
    rows: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
        border = androidx.compose.foundation.BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Money trail",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Hide money trail" else "Show money trail",
                )
            }
            if (expanded) rows.forEach { (label, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        label,
                        modifier = Modifier.weight(0.9f),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        value,
                        modifier = Modifier.weight(1.25f),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

fun interestRateLabel(rate: Double): String {
    if (rate <= 0.0) return "No interest"
    val clean = rate.toBigDecimal().stripTrailingZeros().toPlainString()
    return "$clean% p.a."
}

fun interestMethodLabel(rate: Double, method: String, compoundFrequency: String = InterestEngine.COMPOUND_MONTHLY): String =
    if (rate <= 0.0) "None" else InterestEngine.label(method, compoundFrequency)
@Composable
fun InterestPaidAheadNotice(
    title: String,
    body: String,
    advance: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.36f),
        border = androidx.compose.foundation.BorderStroke(
            0.8.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    advance,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Emerald500,
                )
            }
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CollectionPeriodDialog(
    borrower: Borrower,
    payments: List<Payment>,
    currentStart: String,
    today: java.time.LocalDate,
    currencyCode: String,
    locale: Locale,
    onDismiss: () -> Unit,
    onApply: (String?) -> Unit,
) {
    val display = java.time.format.DateTimeFormatter.ofPattern("dd-MM-uuuu", Locale.ENGLISH)
        .withResolverStyle(java.time.format.ResolverStyle.STRICT)
    var chosen by remember(borrower.id, currentStart) { mutableStateOf(currentStart) }
    val valid = LoanCollections.validStart(chosen, today)
    val preview = LoanCollections.calculate(borrower, payments, today.toString(), chosen)
    val previous = LoanCollections.calculate(borrower, payments, today.toString(), currentStart)
    fun amount(value: Double) = CurrencyFormatter.exact(value, currencyCode, locale)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Collection period") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose the first receipt date to include for this loan. This setting is saved on this device.")
                DatePickerField(
                    value = DateUtils.formatToDisplay(chosen),
                    onValueChange = { chosen = java.time.LocalDate.parse(it, display).toString() },
                    label = "Count receipts from",
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { chosen = today.withDayOfMonth(1).toString() }) { Text("This month") }
                    TextButton(onClick = { chosen = today.toString() }) { Text("Today") }
                }
                if (!valid) {
                    Text("Choose today or an earlier date.", color = MaterialTheme.colorScheme.error)
                } else {
                    StatementLine("Current view", amount(previous.currentPeriod))
                    StatementLine("New view", amount(preview.currentPeriod))
                    StatementLine("Lifetime", amount(preview.lifetime))
                }
                Text("The lending date, principal, interest and payment history stay unchanged.",
                    style = MaterialTheme.typography.bodySmall)
                if (LoanCollections.validStart(borrower.date, today)) {
                    TextButton(onClick = { chosen = borrower.date }) {
                        Text("Reset to recorded date · ${DateUtils.formatToDisplay(borrower.date)}")
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = valid && chosen != currentStart,
                onClick = { onApply(chosen.takeUnless { it == borrower.date }) }) { Text("Apply period") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

package app.fynlo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fynlo.FinanceViewModel
import app.fynlo.data.*
import app.fynlo.data.model.*
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.ui.components.DatePickerField
import app.fynlo.ui.components.FormDialog
import java.time.LocalDate

@Composable
internal fun <T> Pick(label: String, options: List<T>, selected: T?, describe: (T) -> String, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, enabled = options.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(label + " · " + (selected?.let(describe) ?: if (options.isEmpty()) "None available" else "Choose"))
        }
        DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 340.dp)) {
            options.forEach { row ->
                DropdownMenuItem(text = { Text(describe(row)) }, onClick = { open = false; choose(row) })
            }
        }
    }
}

private val inputDate = java.time.format.DateTimeFormatter.ofPattern("dd-MM-uuuu")
    .withResolverStyle(java.time.format.ResolverStyle.STRICT)
internal fun iso(value: String) = runCatching { LocalDate.parse(value, inputDate).toString() }.getOrDefault("")
internal fun todayText() = LocalDate.now().format(inputDate)
internal fun Account.pickerName(options: List<Account>): String {
    val sameName = options.filter { it.name.trim().equals(name.trim(), ignoreCase = true) }
    if (sameName.size < 2) return name
    val sameType = sameName.filter { it.type.equals(type, ignoreCase = true) }
    val description = name + " · " + type.ifBlank { "Account" }
    if (sameType.size < 2) return description
    val index = sameType.sortedWith(compareBy<Account> { it.createdAt }.thenBy { it.id }).indexOfFirst { it.id == id }
    return if (index < 0) description else description + " " + (index + 1)
}

@Composable
internal fun AmountInput(value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text("Amount") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        colors = app.fynlo.ui.components.lightFieldColors(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
}

private data class Draft(
    val date: String = todayText(), val amount: String = "", val loan: Boolean = false,
    val newLoan: Boolean = false, val lender: String = "", val rate: String = "",
    val source: String = "", val remainder: String = "", val direct: Boolean = false,
)

@Composable
internal fun FundingDialog(vm: FinanceViewModel, project: String, accounts: List<Account>, debts: List<Debt>,
    investments: List<Investment>, entries: List<Transaction>, code: String, close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("Business") }
    val drafts = remember { mutableStateListOf(Draft(), Draft(loan = true)) }
    val parts = drafts.map { row ->
        val new = if (!row.newLoan) null else Debt(app.fynlo.logic.Ids.newId(), row.lender.trim(),
            amount = row.amount.toDoubleOrNull() ?: 0.0, rate = row.rate.toDoubleOrNull() ?: -1.0,
            date = iso(row.date), projectId = project, notes = "Direct funding for ${name.trim()}")
        FundingLine(iso(row.date), row.amount.toDoubleOrNull() ?: 0.0,
            accounts.singleOrNull { !row.loan && !row.newLoan && it.id == row.source },
            debts.singleOrNull { row.loan && it.id == row.source }, row.remainder, row.direct, new)
    }
    fun money(n: Double) = CurrencyFormatter.exact(n, code)
    val ready = name.isNotBlank() && parts.all { it.date.isNotBlank() && it.amount.isFinite() &&
        it.amount > 0 && (it.account != null || it.loan != null ||
            (it.newLoan != null && it.direct && it.newLoan.name.isNotBlank() && it.newLoan.rate >= 0)) }
    FormDialog("Split funding", close, "One investment, separate costs and dates", footer = {
        Button(onClick = {
            vm.bookRepairDelegate.preview("Fund ${name.trim()} from ${parts.size} sources") {
                previewGroup(name, type, project, parts)
            }
            close()
        }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text("Preview " + money(parts.sumOf { if (it.amount.isFinite()) it.amount else 0.0 }))
        }
    }) {
        OutlinedTextField(name, { name = it }, label = { Text("Investment name") }, singleLine = true,
            colors = app.fynlo.ui.components.lightFieldColors(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
        Pick("Type", listOf("Business", "Real Estate", "Stocks", "Mutual Funds", "Gold", "Fixed Deposit", "Crypto", "Other"),
            type, { it }) { type = it }
        drafts.forEachIndexed { index, row ->
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            DetailHeading("Funding line ${index + 1}", Modifier.padding(bottom = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!row.loan && !row.newLoan, { drafts[index] = row.copy(loan = false, newLoan = false, source = "", remainder = "", direct = false) }, { Text("Account") })
                FilterChip(row.loan, { drafts[index] = row.copy(loan = true, newLoan = false, source = "", remainder = "", direct = false) }, { Text("Loan") })
                FilterChip(row.newLoan, { drafts[index] = row.copy(loan = false, newLoan = true, source = "", remainder = "", direct = false) }, { Text("New loan") })
            }
            val part = parts[index]
            if (row.newLoan) {
                Text("New direct loan for exactly this amount on the investment date. For a larger loan, record the deposit in Debts first and select Loan.")
                OutlinedTextField(row.lender, { drafts[index] = row.copy(lender = it) }, label = { Text("Lender") },
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                OutlinedTextField(row.rate, { drafts[index] = row.copy(rate = it) }, label = { Text("Annual simple interest % (0 if none)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                FilterChip(row.direct, { drafts[index] = row.copy(direct = !row.direct) },
                    { Text("Lender paid directly · no deposit") })
            } else if (!row.loan) {
                Pick("Source", accounts, part.account, { it.pickerName(accounts) }) { drafts[index] = row.copy(source = it.id) }
            } else {
                Pick("Loan", debts.filterNot { it.id.startsWith("reimburse-external-") }, part.loan,
                    { "${it.name} #${it.id.takeLast(6)} · ${it.date} · ${money(it.amount)}" }) {
                    drafts[index] = row.copy(source = it.id, remainder = "", direct = false)
                }
                part.loan?.let { loan ->
                    val deposit = entries.filter { it.ref == loan.id && it.category.equals("Debt Received", true) }
                    if (deposit.isEmpty()) {
                        Text("No deposit found. Confirm only if the lender paid the investment directly.")
                        FilterChip(row.direct, { drafts[index] = row.copy(direct = !row.direct) },
                            { Text("Direct financing · no cash credit") })
                    } else Text("Debit ${deposit.singleOrNull()?.toAcct ?: "requires deposit review"} once. The loan remains payable.")
                    val left = loan.amount - investments.filter { it.linkedDebtId == loan.id }.sumOf { it.invested } -
                        parts.filter { it.loan?.id == loan.id }.sumOf { it.amount.takeIf(Double::isFinite) ?: 0.0 }
                    if (left > 0.005) OutlinedTextField(row.remainder, { drafts[index] = row.copy(remainder = it) },
                        label = { Text("Where is the unused ${money(left)}?") }, supportingText = { Text("Note only. No extra deposit.") },
                        colors = app.fynlo.ui.components.lightFieldColors(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    if (left < -0.005) Text("Exceeds available principal", color = MaterialTheme.colorScheme.error)
                }
            }
            AmountInput(row.amount) { drafts[index] = row.copy(amount = it) }
            DatePickerField(value = row.date, onValueChange = { drafts[index] = row.copy(date = it) }, label = "Investment date")
            if (drafts.size > 2) TextButton({ drafts.removeAt(index) }) { Text("Remove line") }
        }
        TextButton({ drafts.add(Draft()) }) { Text("Add another source") }
    }
}

@Composable
internal fun ReturnDialog(vm: FinanceViewModel, i: Investment, accounts: List<Account>, entries: List<Transaction>,
    code: String, close: () -> Unit) {
    var link by remember { mutableStateOf(false) }
    var capital by remember { mutableStateOf(false) }
    var reference by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(todayText()) }
    var raw by remember { mutableStateOf("") }
    var receiptId by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf("") }
    fun money(n: Double) = CurrencyFormatter.exact(n, code)
    val candidates = entries.filter { it.availableReceipt(i) }.sortedByDescending { it.date }
    val receipt = candidates.singleOrNull { link && it.id == receiptId }
    val account = accounts.singleOrNull {
        if (!link) it.id == accountId else receipt != null &&
            (if (receipt.toAcctId.isBlank()) it.name == receipt.toAcct else it.id == receipt.toAcctId)
    }
    val amount = if (link) receipt?.amount else raw.toDoubleOrNull()
    val asOf = if (link) receipt?.date.orEmpty() else iso(date)
    val result = runCatching { withdrawalBreakdown(i, amount ?: 0.0, capital) }
    FormDialog("Withdraw", close, i.name, footer = {
        Button(onClick = {
            vm.bookRepairDelegate.preview(if (link) "Link existing receipt · no new cash" else "Withdraw from ${i.name}") {
                previewWithdrawal(i, requireNotNull(amount), requireNotNull(account), asOf, capital, reference, receipt)
            }
            close()
        }, enabled = account != null && result.isSuccess && asOf.isNotBlank() && (!capital || reference.isNotBlank()),
            modifier = Modifier.fillMaxWidth()) { Text("Preview impact") }
    }) {
        Text("Value before withdrawal", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        DetailAmount(money(i.currentVal))
        Spacer(Modifier.height(8.dp))
        FilterChip(link, { link = !link }, { Text("Link existing receipt") })
        if (link) {
            Text("Only unlinked Other Income or Investment Returns. Use this if the holding still shows its pre-withdrawal value. Cash stays unchanged.")
            Pick("Receipt", candidates, receipt, { "${it.date} · ${it.toAcct} · ${money(it.amount)} · ${it.desc} #${it.id.takeLast(6)}" }) {
                receiptId = it.id
            }
            if (receipt != null && account == null) Text("Review the receipt account first.")
        } else {
            app.fynlo.ui.components.LightAmount(raw, code, "Withdrawal amount") { raw = it }
            Pick("Credit to", accounts, account, { it.pickerName(accounts) }) { accountId = it.id }
            DatePickerField(value = date, onValueChange = { date = it }, label = "Withdrawal date")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!capital, { capital = false }, { Text("Proportional") })
            FilterChip(capital, { capital = true }, { Text("Capital only") })
        }
        if (capital) OutlinedTextField(reference, { reference = it }, label = { Text("Document or payment reference") },
            colors = app.fynlo.ui.components.lightFieldColors(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
        result.getOrNull()?.let {
            app.fynlo.ui.components.LightGroup {
                app.fynlo.ui.components.LightPair("Capital returned", money(it.cost))
            app.fynlo.ui.components.LightPair("Gain or loss taken", money(it.gain))
            app.fynlo.ui.components.LightPair("Value left", money(it.left))
            app.fynlo.ui.components.LightPair("Gain or loss still invested", money(it.investedGain))
            }
        } ?: if (amount != null) Text(result.exceptionOrNull()?.message.orEmpty(), color = MaterialTheme.colorScheme.error) else Unit
    }
}

@Composable
internal fun RepaymentRouteDialog(vm: FinanceViewModel, i: Investment, entries: List<Transaction>,
    code: String, close: () -> Unit) {
    var selected by remember { mutableStateOf("") }
    var paid by remember { mutableStateOf("") }
    var bridge by remember(selected, paid) { mutableStateOf("") }
    var other by remember(selected, paid) { mutableStateOf(false) }
    val returns = entries.filter { it.isReturnFor(i) && it.route() == null }
    val payments = entries.filter { it.isRepaymentFor(i.projectId) }.sortedByDescending { it.date }
    val receipt = returns.singleOrNull { it.id == selected }
    val payment = payments.singleOrNull { it.id == paid }
    val transfers = entries.filter { receipt != null && payment != null && it.canBridge(receipt, payment) }
    val transfer = transfers.singleOrNull { it.id == bridge && !other }
    val same = receipt != null && receipt.toAcctId.isNotBlank() && receipt.toAcctId == payment?.fromAcctId
    val earlier = receipt != null && payment != null && payment.date < receipt.date
    fun label(t: Transaction) = "${t.date} · ${t.fromAcct.ifBlank { t.toAcct }} · ${CurrencyFormatter.exact(t.amount, code)} · ${t.desc} #${t.id.takeLast(6)}"
    FormDialog("Link repayment", close, i.name, footer = {
        Button(onClick = {
            vm.bookRepairDelegate.preview("Link repayment · no money moves") {
                previewRoute(i, requireNotNull(receipt), requireNotNull(payment), transfer, other)
            }
            close()
        }, enabled = receipt != null && payment != null && (other || (!earlier && (same || transfer != null))),
            modifier = Modifier.fillMaxWidth()) { Text("Preview link") }
    }) {
        Text("Choose the actual entries. A link records their relationship and never creates a transfer.")
        Pick("Withdrawal", returns, receipt, ::label) { selected = it.id }
        Pick("Repayment", payments, payment, ::label) { paid = it.id }
        if (receipt != null && payment != null) {
            if (earlier) Text("Repayment predates this withdrawal. It needed another source.", color = MaterialTheme.colorScheme.error)
            if (transfer != null && transfer.amount != payment.amount)
                Text("Transfer amount differs from repayment. Check any partial funding before linking.")
            if (receipt.amount != payment.amount) Text("Amounts differ. Linking does not settle any difference.")
            if (!same && !earlier && !other) {
                Text("Different accounts. Confirm the actual recorded transfer independently.")
                Pick("Transfer", transfers, transfer, { label(it) + " → " + it.toAcct }) { bridge = it.id }
            }
            FilterChip(other, { other = !other }, { Text("Paid from another source") })
        }
    }
}

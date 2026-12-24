package app.fynlo.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.FinanceViewModel
import app.fynlo.data.*
import app.fynlo.data.model.*
import app.fynlo.logic.*
import java.time.LocalDate
import java.time.YearMonth

import app.fynlo.ui.components.FormDialog

@Composable internal fun PlainEntry(vm: FinanceViewModel, accounts: List<Account>, currency: String,
    back: () -> Unit, close: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val today = LocalDate.now()
    val draft = remember(text,today) { PlainMoney.draft(text,today) }
    FormDialog("Type an entry", back, "Income or spending · తెలుగు / English", saving = saving) {
        Text("Use one amount, for today or yesterday. For loans, transfers or investments, go back and choose the matching action.")
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("What happened?") },
            placeholder = { Text("Spent 500 on food  /  భోజనానికి ౫౦౦ ఖర్చు") })
        if (draft == null) {
            if (text.isNotBlank()) Text("Use spent, received, ఖర్చు or వచ్చింది with one amount.")
        } else key(text) {
            val income = draft.income
            val type = if (income) "Income" else "Expense"
            val choices = (if (income) Categories.INCOME else Categories.EXPENSE).filterNot(::needsDedicatedForm)
            var category by remember { mutableStateOf(draft.category?.takeIf { it in choices }) }
            var id by remember { mutableStateOf("") }
            val eligible = accounts.filterNot { it.type == BUSINESS_PROFIT }
            val account = eligible.singleOrNull { it.id == id }
            Figure(type + " · " + draft.date, CurrencyFormatter.exact(draft.amount,currency))
            Pick("Category",choices,category,{ it }) { category = it }
            Pick(if (income) "Received in" else "Paid from",eligible,account,{ it.pickerName(eligible) }) { id = it.id }
            val cat = category
            Text("Check the date, amount and account before continuing. The sentence will be the description.")
            if (account != null && cat != null) key(account,cat) {
                var review by remember { mutableStateOf(false) }
                val entries by vm.transactions.collectAsState()
                val row = remember {
                    Transaction(Ids.newId(),draft.date,type,draft.amount,
                        fromAcct = if (income) "" else account.name, fromAcctId = if (income) "" else account.id,
                        toAcct = if (income) account.name else "", toAcctId = if (income) account.id else "",
                        category = cat, desc = text.trim(), projectId = account.projectId)
                }
                val duplicate = remember(entries,row) { DuplicateReview(entries).matches(row).isNotEmpty() }
                if (duplicate) {
                    Text("Similar entry found. Use the regular entry form to compare it before saving.")
                } else if (!review) {
                    Button({ review = true }) { Text("Preview impact") }
                } else {
                    val delta = if (income) draft.amount else -draft.amount
                    Figure("Before · " + account.pickerName(eligible),CurrencyFormatter.exact(account.balance,currency))
                    Figure("After",CurrencyFormatter.exact(account.balance + delta,currency))
                    Figure("Change in net worth",CurrencyFormatter.exact(delta,currency))
                    saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    app.fynlo.ui.components.FormPrimaryButton(
                        text = if (saving) "Saving…" else "Save " + type.lowercase(), saving = saving, onClick = {
                        if (saving) return@FormPrimaryButton
                        saveError = null
                        saving = true
                        vm.addReviewedTransaction(row, emptySet(), false) { error ->
                            if (error == null) close() else {
                                saving = false
                                saveError = error
                            }
                        }
                    })
                }
            }
        }
        TextButton(back, enabled = !saving) { Text("Back to actions") }
    }
}

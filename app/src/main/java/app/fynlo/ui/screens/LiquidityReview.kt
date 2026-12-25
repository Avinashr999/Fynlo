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

// Liquidity is a user assessment, never inferred from a business name or maturity date.
@Composable internal fun LiquidityReview(vm: FinanceViewModel, money: (Double) -> String) {
    val accounts by vm.accounts.collectAsState()
    val holdings by vm.investments.collectAsState()
    val prefs = LocalContext.current.getSharedPreferences("liquidity_review",0)
    data class Item(val label: String, val amount: Double, val key: String, val profit: Boolean)
    val items = accounts.filter { it.type == BUSINESS_PROFIT && it.balance > 0 }.map {
        Item(it.name,it.balance,app.fynlo.data.remote.digest("account|" + it.projectId + "|" + it.id),true)
    } + holdings.filter { it.currentVal > 0 }.map {
        Item(it.name + " · " + it.date,it.currentVal,app.fynlo.data.remote.digest("lot|" + it.projectId + "|" + it.id),false)
    }
    if (items.isEmpty()) return
    var status by remember { mutableStateOf(prefs.all.toMap()) }
    fun subtotal(test: (Item) -> Boolean) = money(items.filter(test).map { it.amount }.moneySum())
    Column(Modifier.fillMaxWidth().detailTile().padding(16.dp)) {
        ReviewTitle("Withdrawal availability")
        Figure("Available business profit",subtotal { it.profit && status[it.key] == "Available" })
        Figure("Available investments",subtotal { !it.profit && status[it.key] == "Available" })
        Figure("Locked",subtotal { status[it.key] == "Locked" })
        Figure("Unconfirmed",subtotal { status[it.key] !in listOf("Available","Locked") })
    }
    Text("These are portions of existing balances and investments. Labels stay on this device and do not affect net worth.",style=MaterialTheme.typography.bodySmall)
    var selected by remember { mutableStateOf("") }
    val row = items.find { it.key == selected }
    Pick("Set availability",items,row,{ it.label + " · " + money(it.amount) }) { selected = it.key }
    if (row != null) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Available","Locked","Unconfirmed").forEach { value ->
                FilterChip((status[row.key] ?: "Unconfirmed") == value, {
                    vm.setAvailability(row.key,value) { error ->
                        if (error == null) status = prefs.all.toMap() else vm.showFeedback(error)
                    }
                },{ Text(value) })
            }
        }
    }
}

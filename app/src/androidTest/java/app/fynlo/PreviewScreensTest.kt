package app.fynlo

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.fynlo.ui.screens.*
import app.fynlo.ui.theme.FynloTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class PreviewScreensTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @Test fun details() {
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[FinanceViewModel::class.java] }
        ui.waitUntil(30000) { ui.onAllNodesWithText("Demo Cash").fetchSemanticsNodes().isNotEmpty() }
        val frames = linkedMapOf<String, @Composable () -> Unit>(
            "customer" to { CustomerDetailScreen("demo-loan",vm) {} },
            "debt" to { DebtDetailScreen("demo-debt",vm) {} },
            "statement" to { AccountStatementScreen("Demo Bank",vm) {} },
            "history" to { TransactionHistoryScreen(vm) },
            "calculator" to { LoanCalculatorScreen(vm) },
            "money-flow" to { MoneyFlowScreen(vm) },
            "net-worth" to { NetWorthHistoryScreen(vm) {} },
            "profit" to { ProfitLossScreen(vm) },
            "monthly" to { MonthlySummaryScreen(vm) },
            "interest" to { InterestIncomeScreen(vm) },
            "payoff" to { DebtPayoffScreen(vm) },
            "portfolio" to { InvestmentScreen(vm) {} },
            "wizard" to { SmartFlowWizardScreen(vm) {} },
            "settings" to { SettingsScreen(vm,{}) },
            "profile" to { ProfileScreen({},viewModel=vm) },
            "about" to { AboutScreen() },
            "accounts" to { HomeScreenModern(vm,{},accountsOnly=true) },
            "loans" to { LoansHubScreen(vm) },
            "debts" to { LoansHubScreen(vm, initialTab=1) },
            "people" to { PeopleScreen(vm) },
            "projects" to { ProjectsScreen(vm) },
            "goals" to { GoalScreen(vm) },
            "budget" to { BudgetScreen(vm) },
            "recurring" to { RecurringScreen(vm) },
            "expenses" to { SpendScreen(vm) {} },
            "calendar" to { CollectionCalendarScreen(vm) },
            "reports" to { ReportsHubScreen(vm) },
        )
        var index by mutableIntStateOf(0)
        ui.runOnUiThread {
            ui.activity.setContent {
                FynloTheme {
                    Surface(Modifier.fillMaxSize().safeDrawingPadding(),color=MaterialTheme.colorScheme.background) {
                        key(index) { frames.values.elementAt(index).invoke() }
                    }
                }
            }
        }
        for ((position,label) in frames.keys.withIndex()) {
            ui.runOnUiThread { index=position }
            ui.waitForIdle()
            SystemClock.sleep(450)
            ui.onRoot().assertIsDisplayed()
            val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            File(ui.activity.getExternalFilesDir(null),"screen-"+label+".png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
            }
            bitmap.recycle()
            Log.i("FynloScreen", "DRAWN " + label)
        }
    }
}

package app.fynlo.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.data.model.FinancialSummary
import app.fynlo.logic.LedgerAccountabilityReport

internal enum class ReviewPage(val title: String, val icon: ImageVector, val hint: String) {
    Home("Financial review", Icons.Default.Home, ""),
    Worth("Net worth breakdown", Icons.Default.AccountBalanceWallet, ""),
    Checks("Book checks", Icons.Default.FactCheck, "Review alerts and verified waivers"),
    Trace("Trace money", Icons.Default.Search, "Find a payment and follow its path"),
    Loans("Loans and debts", Icons.Default.Handshake, "Check due dates and interest payments"),
    Business("Businesses", Icons.Default.BusinessCenter, "Review funding, returns and costs"),
    Health("Financial health", Icons.Default.PieChart, "Check debt coverage and available funds"),
    Changes("Net worth changes", Icons.Default.Timeline, "Compare two dates"),
    Month("Month close", Icons.Default.CalendarMonth, "Reconcile statements and close a month"),
    Recovery("Recovery", Icons.Default.Restore, "Review changes and restore entries"),
}

@Composable internal fun ReviewHome(
    summary: FinancialSummary, report: LedgerAccountabilityReport, money: (Double) -> String,
    navigate: (ReviewPage) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Net worth", style = type.titleSmall)
            Text(money(summary.netWorth), style = type.headlineSmall, fontWeight = FontWeight.Bold,
                color = colors.primary)
            HorizontalDivider(Modifier.padding(vertical = 5.dp))
            Figure("Total assets", money(summary.totalAssets))
            Figure("Less debts", money(summary.totalDebtPrincipal + summary.totalDebtInterest))
            TextButton({ navigate(ReviewPage.Worth) }, contentPadding = PaddingValues(0.dp)) {
                Text("See how this is calculated")
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
            }
        }
    }
    val count = report.issueCount
    Surface({ navigate(ReviewPage.Checks) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        val issues = report.issues.groupingBy { it.title }.eachCount()
        ReviewLink(ReviewPage.Checks, when (count) {
            0 -> "Book checks"
            1 -> "1 item to review"
            else -> "$count items to review"
        }, if (count == 0) "No current alerts" else issues.entries.take(2).joinToString(" · ") {
            if (it.value == 1) it.key else it.key + " (" + it.value + ")"
        })
    }
    ReviewTitle("Explore your finances")
    ReviewLinks(listOf(ReviewPage.Trace,ReviewPage.Loans,ReviewPage.Business,ReviewPage.Health,ReviewPage.Changes),navigate)
    ReviewTitle("Manage your records")
    ReviewLinks(listOf(ReviewPage.Month,ReviewPage.Recovery),navigate)
}

@Composable private fun ReviewLinks(pages: List<ReviewPage>, navigate: (ReviewPage) -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
        Column {
            pages.forEachIndexed { index, page ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 50.dp))
                Box(Modifier.fillMaxWidth().clickable { navigate(page) }) {
                    ReviewLink(page,page.title,page.hint)
                }
            }
        }
    }
}

@Composable private fun ReviewLink(page: ReviewPage, title: String, hint: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp,vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(page.icon,null,tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (page == ReviewPage.Checks) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

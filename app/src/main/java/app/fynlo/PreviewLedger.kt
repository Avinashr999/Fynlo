package app.fynlo

import androidx.room.withTransaction
import app.fynlo.data.UserPreferences
import app.fynlo.data.model.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only for the isolated offline testing package. Never import or restore an existing book. */
internal suspend fun FynloApplication.preparePreview() = withContext(Dispatchers.IO) {
    check(packageName == "app.fynlo.preview.light3")
    val prefs = getSharedPreferences("preview", 0)
    if (prefs.getBoolean("initialized", false)) return@withContext
    val today = LocalDate.now()
    val day = today.toString()
    val prior = today.minusDays(2).toString()
    val now = System.currentTimeMillis()
    database.withTransaction {
        if (dao.getAllAccountsList().isEmpty()) {
            if (dao.getProjectById("personal") == null) {
                repository.insertProject(Project("personal", "Demo", icon = "person", createdAt = prior, updatedAt = now))
            }
            repository.upsertAccount(Account("demo-cash", "Demo Cash", "Cash", 0.0, updatedAt = now, createdAt = now))
            repository.upsertAccount(Account("demo-bank", "Demo Bank", "Bank", 0.0, updatedAt = now, createdAt = now))
            repository.insertTransaction(Transaction("demo-salary", prior, "Income", 75000.0,
                toAcct = "Demo Bank", toAcctId = "demo-bank", category = "Salary", desc = "Sample salary"))
            repository.insertTransaction(Transaction("demo-atm", prior, "Transfer", 5000.0,
                fromAcct = "Demo Bank", fromAcctId = "demo-bank", toAcct = "Demo Cash", toAcctId = "demo-cash",
                category = "ATM withdrawal", desc = "Sample withdrawal"))
            repository.insertBorrowerWithSource(Borrower("demo-loan", "Sample borrower", amount = 8500.0,
                rate = 0.0, date = prior, due = day), "Demo Bank")
            repository.insertDebtWithDestination(Debt("demo-debt", "Sample lender", amount = 12000.0,
                rate = 0.0, date = prior, due = today.plusDays(3).toString()), "Demo Bank")
            repository.insertInvestmentFundedByAccount(Investment("demo-fund", "Sample index fund", "Mutual Funds",
                invested = 15000.0, currentVal = 15000.0, date = prior), "Demo Bank", accountId = "demo-bank")
            repository.insertTransaction(Transaction("demo-food", day, "Expense", 240.0, fromAcct = "Demo Cash",
                fromAcctId = "demo-cash", category = "Food", desc = "Sample lunch"))
        }
    }
    UserPreferences.setDefaultCurrency(this@preparePreview, "INR")
    UserPreferences.setDarkMode(this@preparePreview, "light")
    UserPreferences.setSetupDone(this@preparePreview, true)
    UserPreferences.setOnboardingDone(this@preparePreview, true)
    UserPreferences.setNotificationsEnabled(this@preparePreview, false)
    UserPreferences.setLocalGuest(this@preparePreview, true)
    prefs.edit().putBoolean("initialized", true).commit()
    Unit
}

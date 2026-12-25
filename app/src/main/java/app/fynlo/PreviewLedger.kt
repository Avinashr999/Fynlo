package app.fynlo

import androidx.room.withTransaction
import app.fynlo.data.UserPreferences
import app.fynlo.data.model.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only for the isolated offline testing package. Never import or restore an existing book. */
internal suspend fun FynloApplication.preparePreview() = withContext(Dispatchers.IO) {
    check(packageName == "app.fynlo.preview.light6round")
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

            // Isolated examples of older receipts with no period metadata. The normal Demo
            // project and all its balances remain independent of these transactions.
            val lab = "period-samples"
            val bank = "Sample bank"
            val start = today.minusDays(14).toString()
            val paid = today.minusDays(3).toString()
            repository.insertProject(Project(lab, "Interest review", createdAt = day, updatedAt = now,
                description = "Sample payments for Book Check"))
            repository.upsertAccount(Account("sample-account", bank, "Bank", 0.0, projectId = lab, updatedAt = now, createdAt = now))
            repository.insertTransaction(Transaction("sample-funds", start, "Income", 30000.0, toAcct = bank,
                toAcctId = "sample-account", category = "Salary", desc = "Sample income", projectId = lab))
            repository.insertBorrowerWithSource(Borrower("sample-receivable", "Mira", amount = 20000.0, rate = 12.0,
                date = start, projectId = lab), bank)
            repository.insertDebtWithDestination(Debt("sample-payable", "Ravi", amount = 12000.0, rate = 12.0,
                date = start, projectId = lab), bank)
            repository.insertPaymentWithDest(Payment("old-collection", "sample-receivable", "Mira", paid,
                "Interest Only", 50.0, interest = 50.0, projectId = lab), bank)
            repository.insertDebtPaymentWithSource(DebtPayment("old-repayment", "sample-payable", "Ravi", paid,
                "Interest Only", 240.0, interest = 240.0, projectId = lab), bank)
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

package app.fynlo.data

import app.fynlo.data.local.FynloDao
import app.fynlo.data.model.*
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.Ids
import java.time.LocalDate

internal suspend fun FynloDao.requireAccount(name: String, project: String, id: String = ""): Account {
    val account = if (id.isNotBlank()) getAccountById(id) else getAllAccountsList().singleOrNull {
        it.name == name && ProjectScope.belongsToSelectedProject(it.projectId, project)
    }
    require(account != null && account.id.isNotBlank() && ProjectScope.belongsToSelectedProject(account.projectId, project)) {
        "Choose an existing account in this ledger."
    }
    return account
}

internal data class Withdrawal(val holding: Investment, val receipt: Transaction, val account: Account, val gain: Double)

// Caller holds the Room transaction for the entire posting and undo record.
internal suspend fun FynloDao.postWithdrawal(
    original: Investment, amount: Double, destination: String, accountId: String, date: String
): Withdrawal {
    require(getInvestmentById(original.id) == original) { "This investment changed. Reopen it before withdrawing." }
    require(amount.isFinite() && amount > 0 && amount <= original.currentVal) {
        "Enter an amount up to the current investment value."
    }
    val account = requireAccount(destination, original.projectId, accountId)
    val remainingCost = original.invested - original.withdrawn + original.realized
    require(remainingCost >= -0.005 && remainingCost.isFinite()) { "Review prior withdrawals before continuing." }
    val gain = amount - remainingCost.coerceAtLeast(0.0) * (amount / original.currentVal)
    val now = System.currentTimeMillis()
    val holding = original.copy(
        currentVal = original.currentVal - amount,
        withdrawn = original.withdrawn + amount,
        realized = original.realized + gain,
        updatedAt = now,
    )
    val credited = account.copy(balance = account.balance + amount, updatedAt = now)
    val currency = getProjectById(original.projectId)?.currency ?: "INR"
    val receipt = Transaction(
        id = Ids.newId(), date = date, type = "Income", amount = amount,
        toAcct = account.name, toAcctId = account.id, category = "Investment Returns",
        desc = "Withdrawal from ${original.name}", ref = original.id,
        notes = if (gain >= 0) "Gain: ${CurrencyFormatter.exact(gain, currency)}"
                else "Loss: ${CurrencyFormatter.exact(-gain, currency)}",
        projectId = original.projectId, updatedAt = now, createdAt = now,
    )
    insertInvestment(holding)
    insertAccount(credited)
    insertTransaction(receipt)
    return Withdrawal(holding, receipt, credited, gain)
}

internal suspend fun FynloDao.postValuation(v: InvestmentValuation): Pair<InvestmentValuation, Investment?> {
    val holding = requireNotNull(getInvestmentById(v.investmentId)) { "This investment no longer exists." }
    require(v.value.isFinite() && v.value >= 0) { "Enter a valid investment value." }
    require(runCatching { LocalDate.parse(v.date) }.isSuccess && v.date >= holding.date && v.date <= LocalDate.now().toString()) {
        "Choose a date between the investment date and today."
    }
    val now = System.currentTimeMillis()
    val row = v.copy(projectId = holding.projectId, updatedAt = now, createdAt = v.createdAt.takeIf { it > 0 } ?: now)
    val latest = getAllValuationsOnce().filter { it.investmentId == holding.id }.maxOfOrNull { it.date }
    val lastWithdrawal = getTransactionsByRef(holding.id).filter { it.category == "Investment Returns" }.maxOfOrNull { it.date }
    insertValuation(row)
    if (v.date < maxOf(latest.orEmpty(), lastWithdrawal.orEmpty())) return row to null
    val updated = holding.copy(currentVal = v.value, updatedAt = now)
    insertInvestment(updated)
    return row to updated
}

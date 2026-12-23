package app.fynlo.logic

import app.fynlo.data.ProjectScope
import app.fynlo.data.model.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

internal fun needsDedicatedForm(category: String) = category.trim().lowercase() in setOf(
    "loan repayment", "loan recovery", "debt repayment", "debt received", "investment returns",
    "investment", "lending", "transfer", "account transfer", "balance correction"
)

internal fun Transaction.isCashMovementFor(account: Account): Boolean {
    if (isGeneratedJournalEntry() || !ProjectScope.belongsToSelectedProject(projectId, account.projectId)) return false
    fun matches(id: String, name: String) = if (id.isBlank()) name.isNotBlank() && name == account.name else id == account.id
    val outflow = matches(fromAcctId, fromAcct)
    val inflow = matches(toAcctId, toAcct)
    return when (type.lowercase()) {
        "income" -> inflow
        "expense" -> outflow
        "transfer" -> inflow != outflow
        else -> false
    }
}

@Serializable
internal data class StatementCheck(val date: String, val actual: Double, val source: String, val matched: Set<String> = emptySet(),
    val resolution: String = "") {
    fun replaces(other: StatementCheck) = date != other.date || actual != other.actual || source != other.source
}

internal fun Transaction.checkKey() = listOf(id, date, type, amount, fromAcctId, toAcctId, fromAcct, toAcct, updatedAt)
    .joinToString("|")

internal data class Comparison(val book: Double, val difference: Double, val unmatched: List<Transaction>)

internal fun compareStatement(account: Account, rows: List<Transaction>, check: StatementCheck): Comparison {
    require(check.actual.isFinite() && LocalDate.parse(check.date).toString() == check.date)
    val cash = rows.filter { it.isCashMovementFor(account) }
    val book = cash.filter { it.date > check.date }.fold(account.balance.toBigDecimal()) { balance, row ->
        val credit = row.toAcctId == account.id || (row.toAcctId.isBlank() && row.toAcct == account.name)
        if (credit) balance - row.amount.toBigDecimal() else balance + row.amount.toBigDecimal()
    }.toDouble()
    val unmatched = cash.filter { it.date <= check.date && it.checkKey() !in check.matched }
    return Comparison(book, (check.actual.toBigDecimal() - book.toBigDecimal()).toDouble(), unmatched)
}

internal data class WorthChange(
    val net: Double, val assetChange: Double, val liabilityChange: Double,
    val earned: Double, val spent: Double, val corrections: Double, val movements: List<Transaction>,
)

internal fun changeSince(previous: NetWorthSnapshot, current: FinancialSummary, entries: List<Transaction>): WorthChange {
    val cash = entries.filter { it.date > previous.date && it.date <= LocalDate.now().toString() &&
        !it.isGeneratedJournalEntry() && it.type.lowercase() in setOf("income", "expense", "transfer") &&
        ProjectScope.belongsToSelectedProject(it.projectId, previous.projectId) }
    val operating = cash.filter { it.isOperatingCashEntry() }
    val corrections = cash.filter { it.category.equals("Balance Correction", true) }
    return WorthChange(current.netWorth - previous.netWorth, current.totalAssets - previous.totalAssets,
        current.totalDebtPrincipal + current.totalDebtInterest - previous.totalLiabilities,
        operating.filter { it.type.equals("Income", true) }.sumOf { it.amount },
        operating.filter { it.type.equals("Expense", true) }.sumOf { it.amount },
        corrections.sumOf { if (it.type.equals("Expense", true)) -it.amount else it.amount }, cash)
}

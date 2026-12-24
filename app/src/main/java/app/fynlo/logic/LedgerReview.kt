package app.fynlo.logic

import app.fynlo.data.*
import app.fynlo.data.model.*
import java.math.RoundingMode
import java.time.YearMonth

internal fun Iterable<Double>.moneySum() = sumOf { it.toBigDecimal() }.setScale(2, RoundingMode.HALF_UP).toDouble()

internal fun Transaction.touches(account: Account) = projectId == account.projectId &&
    ((if (fromAcctId.isBlank()) fromAcct == account.name else fromAcctId == account.id) ||
        (if (toAcctId.isBlank()) toAcct == account.name else toAcctId == account.id))

// Matching dates, names or amounts are never proof that two transfers belong together.
internal fun Transaction.connections(rows: List<Transaction>): List<Pair<String, Transaction>> {
    val link = route().orEmpty()
    return rows.filter { it.id != id && it.projectId == projectId }.mapNotNull { other ->
        val reverse = other.route().orEmpty()
        val label = when {
            link.getOrNull(1) == other.id || reverse.getOrNull(1) == id -> "Linked transfer"
            link.firstOrNull() == other.id -> if (link.last() == "other") "Repayment from another source" else "Linked repayment"
            reverse.firstOrNull() == id -> if (reverse.last() == "other") "Separate receipt" else "Linked withdrawal"
            ref.isNotBlank() && ref == other.ref -> "Same reference"
            else -> return@mapNotNull null
        }
        label to other
    }.sortedBy { it.second.date }
}

internal fun Transaction.unidentified() = ref.isBlank() && type.equals("Income", true) &&
    (category.trim().lowercase() in setOf("", "other", "other income", "unidentified", "uncategorized") ||
        (person.isBlank() && desc.isBlank())) && !isGeneratedJournalEntry()

internal data class BusinessTotals(
    val invested: Double, val recovered: Double, val realized: Double, val moved: Double,
    val current: Double, val gain: Double, val paidInterest: Double, val expenses: Double,
    val sharedFunding: Boolean, val missingFunding: Boolean,
) {
    val net get() = listOf(gain, -paidInterest, -expenses).moneySum()
}

internal fun businessTotals(lots: List<Investment>, debts: List<Debt>, payments: List<DebtPayment>,
    rows: List<Transaction>, today: String): BusinessTotals {
    val ledger = lots.map { it.projectId.ifBlank { "personal" } }.distinct().single()
    val ids = lots.map { it.id }.toSet()
    require(ids.size == lots.size)
    var shared = false
    var missing = false
    if (lots.any { it.sourceType in setOf("existing_debt","new_loan") && it.linkedDebtId.isBlank() }) missing = true
    val interest = lots.filter { it.linkedDebtId.isNotBlank() }.groupBy { it.linkedDebtId }.map { (id, parts) ->
        val loan = debts.singleOrNull { it.id == id && ProjectScope.belongsToSelectedProject(it.projectId, ledger) }
        val funded = parts.map { it.invested }.moneySum()
        if (loan == null || loan.amount <= 0 || funded > loan.amount + .005 || funded < 0) {
            missing = true
            0.0
        } else {
            if (funded < loan.amount - .005) shared = true
            val paid = payments.filter { ProjectScope.belongsToSelectedProject(it.projectId, ledger) && it.debtId == id && it.date <= today }
                .map(InterestPolicy::debtPaymentInterestAmount).moneySum()
            paid * (funded / loan.amount).coerceIn(0.0, 1.0)
        }
    }.moneySum()
    val expenses = rows.filter { ProjectScope.belongsToSelectedProject(it.projectId, ledger) && it.ref in ids && it.date <= today &&
        it.isSpendingExpense() && !it.isGeneratedJournalEntry() && !it.category.equals("Interest Expense",true) }
        .map { it.amount }.moneySum()
    fun total(value: (Investment) -> Double) = lots.map(value).moneySum()
    return BusinessTotals(total { it.invested }, total { it.withdrawn - it.realized },
        total { it.realized }, total { it.profitMoved }, total { it.currentVal },
        total { it.totalGain }, interest, expenses, shared, missing)
}

internal data class MonthEffect(val month: String, val old: String, val proposed: String)
internal fun CorrectionPlan.monthEffects(project: String): List<MonthEffect> {
    val months = changes(before.transactions, after.transactions) { it.id }
        .flatMap { listOfNotNull(it.old, it.new) }.filter { it.projectId == project }
        .map { it.date.take(7) }.distinct().sorted()
    return months.map { month ->
        fun summary(data: BackupData) = data.transactions.filter {
            it.projectId == project && it.date.take(7) == month
        }.periodSummary()
        MonthEffect(month, summary(before), summary(after))
    }
}

internal fun paymentWarning(amount: Double, due: Double, principal: Double, principalDue: Double,
    interest: Double, interestDue: Double): String? = when {
    listOf(amount, principal, interest).any { !it.isFinite() || it < 0 } -> "Enter a valid positive amount."
    principal > principalDue + .005 -> "Principal exceeds the remaining balance."
    amount > due + .005 -> "Payment exceeds the total due. Check any advance or rounding."
    interest > interestDue + .005 -> "Interest exceeds current dues. Check the selected period."
    else -> null
}

internal fun interestMonths(start: String, through: String): List<String> {
    val first = runCatching { YearMonth.parse(start.take(7)) }.getOrNull() ?: return emptyList()
    val last = YearMonth.parse(through.take(7))
    return generateSequence(last) { it.minusMonths(1) }.takeWhile { it >= first }.take(120).map { it.toString() }.toList()
}

internal fun Transaction.restorable() = ref.isBlank() && !isLinkedFunding() && !isGeneratedJournalEntry() &&
    (type.equals("Transfer", true) || !needsDedicatedForm(category)) &&
    route() == null && type.lowercase() in setOf("income","expense","transfer") &&
    amount.isFinite() && amount > 0 && category.lowercase() !in setOf("loan repayment","debt repayment",
        "interest expense","debt received","investment","loan given","investment withdrawal")

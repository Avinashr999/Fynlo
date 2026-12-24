package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.Ids
import app.fynlo.logic.isGeneratedJournalEntry
import java.time.LocalDate
import kotlin.math.abs

// Subtypes travel with the holding through Room, JSON backup and Firestore.
// Preserve the previous subtype on archive. Never infer groups from similar names.
private const val GROUP = "fynlo:group:"
private const val CLOSED = "fynlo:archived:"
internal val Investment.archived get() = subtype.startsWith(CLOSED) && currentVal == 0.0
internal val Investment.groupId get() = (if (profitMoved > 0)
    subtype.removePrefix(Investment.PROFIT_ARCHIVE).substringAfter(':').substringAfter(':')
    else subtype.removePrefix(CLOSED)).takeIf { it.startsWith(GROUP) } ?: id
internal val Investment.canArchive get() = !archived && currentVal == 0.0 && withdrawn > 0 &&
    abs(invested - withdrawn + realized) < 0.005

internal data class FundingLine(
    val date: String, val amount: Double, val account: Account? = null, val loan: Debt? = null,
    val remainder: String = "", val direct: Boolean = false, val newLoan: Debt? = null,
)

internal suspend fun FinanceRepository.previewGroup(
    name: String, type: String, project: String, lines: List<FundingLine>,
) {
    require(name.isNotBlank() && type.isNotBlank() && lines.size >= 2)
    val group = GROUP + Ids.newId()
    val prior = dao.getSnapshotInvestments()
    val loans = lines.filter { it.loan != null }.groupBy { it.loan!!.id }
    for ((id, parts) in loans) {
        val loan = requireNotNull(dao.getDebtById(id))
        require(parts.all { it.loan == loan && it.date >= loan.date } && loan.projectId == project &&
            !id.startsWith("reimburse-external-")) { "Check the loan, ledger and funding date." }
        val left = loan.amount - prior.filter { it.linkedDebtId == id }.sumOf { it.invested } - parts.sumOf { it.amount }
        require(left >= -0.005) { "Funding exceeds unallocated borrowing." }
        require(left < 0.005 || parts.all { it.remainder.isNotBlank() }) { "Describe where the unused borrowing went." }
        val receipts = dao.getTransactionsByRef(id).filter { it.category.equals("Debt Received", true) }
        require(parts.all { it.direct == receipts.isEmpty() } && receipts.all { r -> parts.all { it.date >= r.date } }) {
            "Confirm direct financing or check the original deposit date."
        }
    }
    for (part in lines) {
        requireOpenPreview(part.date, project)
        require(part.amount.validMoney() && listOfNotNull(part.account, part.loan, part.newLoan).size == 1) {
            "Choose exactly one source per line and enter amounts to two decimal places."
        }
        val lot = Investment(Ids.newId(), name.trim(), type.trim(), subtype = group, invested = part.amount,
            currentVal = part.amount, date = part.date, projectId = project,
            notes = part.remainder.trim().takeIf { it.isNotEmpty() && part.loan != null }?.let { "Unused borrowing: $it" }.orEmpty())
        if (part.newLoan != null) {
            val new = part.newLoan
            require(new.id.isNotBlank() && dao.getDebtById(new.id) == null && new.name.isNotBlank() &&
                new.projectId == project && new.amount == part.amount && new.date == part.date &&
                new.rate.isFinite() && new.rate >= 0 && part.direct) { "Review the direct loan details." }
            insertInvestmentFundedByNewLoan(lot, new)
        } else if (part.loan != null) {
            insertInvestmentFundedByExistingDebt(lot, part.loan)
        } else {
            val source = requireNotNull(part.account)
            val current = dao.requireAccount(source.name, project, source.id)
            require(source.id.isNotBlank() && current.name == source.name) { "Account changed. Choose it again." }
            insertInvestmentFundedByAccount(lot, current.name, project, current.id)
        }
    }
}

private fun Double.validMoney() = isFinite() && this > 0 && toBigDecimal().stripTrailingZeros().scale() <= 2

internal data class WithdrawalBreakdown(val cost: Double, val gain: Double, val left: Double, val investedGain: Double)

internal fun withdrawalBreakdown(i: Investment, amount: Double, capitalOnly: Boolean): WithdrawalBreakdown {
    require(amount.validMoney() && amount <= i.currentVal && i.currentVal.isFinite()) { "Check the amount and current value." }
    val cost = i.invested - i.withdrawn + i.realized
    require(cost.isFinite() && cost >= -0.005) { "Review the previous withdrawals." }
    require(!capitalOnly || (amount <= cost + 0.000001 && (amount < i.currentVal || abs(cost - amount) < 0.005))) {
        "Capital exceeds remaining cost or leaves a loss. Review the valuation or choose proportional."
    }
    val returned = if (capitalOnly) amount else cost.coerceAtLeast(0.0) * (amount / i.currentVal)
    val left = (i.currentVal.toBigDecimal() - amount.toBigDecimal()).toDouble()
    return WithdrawalBreakdown(returned, amount - returned, left, left - (cost - returned))
}

internal fun Transaction.availableReceipt(i: Investment) = projectId == i.projectId && ref.isBlank() &&
    type.equals("Income", true) && category in setOf("Other Income", "Investment Returns") &&
    !isGeneratedJournalEntry() && date >= i.date && date <= LocalDate.now().toString() &&
    amount.validMoney() && amount <= i.currentVal && (toAcct.isNotBlank() || toAcctId.isNotBlank())

internal suspend fun FinanceRepository.previewWithdrawal(
    i: Investment, amount: Double, account: Account, date: String, capitalOnly: Boolean,
    evidence: String, existing: Transaction?,
) {
    requireOpenPreview(date, i.projectId)
    require(account.id.isNotBlank() && account.projectId == i.projectId)
    val later = dao.getTransactionsByRef(i.id).any { it.category == "Investment Returns" && it.date > date } ||
        dao.getAllValuationsOnce().any { it.investmentId == i.id && it.date > date }
    require(!later) { "A later valuation or withdrawal exists. Review the earlier holding value first." }
    dao.postWithdrawal(i, amount, account.name, account.id, date, capitalOnly, evidence, existing)
}

internal suspend fun FinanceRepository.previewArchive(i: Investment) {
    requireOpenPreview(LocalDate.now().toString(), i.projectId)
    require(i.canArchive && dao.getInvestmentById(i.id) == i) { "Only fully withdrawn holdings can close." }
    val receipts = dao.getTransactionsByRef(i.id).filter { it.isReturnFor(i) }
    require(abs(receipts.sumOf { it.amount } - i.withdrawn) < 0.005) { "Reconcile return receipts before closing." }
    dao.insertInvestment(i.copy(subtype = CLOSED + i.subtype))
}

internal fun Transaction.isReturnFor(i: Investment) = ref == i.id && projectId == i.projectId &&
    category == "Investment Returns" && type.equals("Income", true) && !isGeneratedJournalEntry()

internal fun Transaction.isRepaymentFor(project: String) = projectId == project && ref.isNotBlank() &&
    category == "Debt Repayment" && type.equals("Expense", true) && !isGeneratedJournalEntry()

internal fun Transaction.canBridge(receipt: Transaction, repayment: Transaction) =
    projectId == receipt.projectId && type.equals("Transfer", true) && !isGeneratedJournalEntry() &&
        fromAcctId.isNotBlank() && toAcctId.isNotBlank() && fromAcctId != toAcctId &&
        fromAcctId == receipt.toAcctId && toAcctId == repayment.fromAcctId &&
        date >= receipt.date && date <= repayment.date && amount > 0

private const val ROUTE = "fynlo-route:"
internal fun Transaction.route() = tags.split(",").firstOrNull { it.startsWith(ROUTE) }
    ?.removePrefix(ROUTE)?.split("|")

internal suspend fun FinanceRepository.previewRoute(
    i: Investment, receipt: Transaction, repayment: Transaction, transfer: Transaction?, otherSource: Boolean,
) {
    requireOpenPreview(receipt.date, i.projectId)
    require(dao.getInvestmentById(i.id) == i && receipt.isReturnFor(i) && receipt.route() == null &&
        repayment.isRepaymentFor(i.projectId) && dao.getDebtById(repayment.ref)?.projectId == i.projectId &&
        listOfNotNull(receipt, repayment, transfer).all { dao.getTransactionById(it.id) == it &&
            it.id.none { char -> char == ',' || char == '|' } }) { "Check the original entries and existing links." }
    require(dao.getAllTransactionsList().none { it.route()?.firstOrNull() == repayment.id }) { "Repayment already linked." }
    if (otherSource) require(transfer == null) else {
        require(repayment.date >= receipt.date) { "An earlier payment needs another source." }
        if (transfer != null) require(transfer.canBridge(receipt, repayment))
        else require(receipt.toAcctId.isNotBlank() && receipt.toAcctId == repayment.fromAcctId) {
            "Confirm a recorded transfer or choose another source."
        }
    }
    val tag = ROUTE + repayment.id + "|" + transfer?.id.orEmpty() + "|" + if (otherSource) "other" else "linked"
    dao.insertTransaction(receipt.copy(tags = listOf(receipt.tags, tag).filter { it.isNotBlank() }.joinToString(",")))
}

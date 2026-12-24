package app.fynlo.data

import app.fynlo.data.model.Account
import app.fynlo.data.model.Investment
import app.fynlo.logic.Ids
import java.time.LocalDate
import kotlin.math.abs

internal const val BUSINESS_PROFIT = "Business Profit"
internal val Investment.onlyProfitLeft get() = !archived && currentVal.isFinite() && currentVal > 0 &&
    currentVal.toBigDecimal().stripTrailingZeros().scale() <= 2 && invested > 0 && withdrawn >= invested &&
    abs(invested - withdrawn + realized) < 0.005

internal fun Investment.moveProfit(accountId: String): Investment {
    require(onlyProfitLeft && accountId.isNotBlank() && ':' !in accountId)
    return copy(currentVal = 0.0, subtype = Investment.PROFIT_ARCHIVE +
        "${currentVal.toBigDecimal().toPlainString()}:$accountId:$subtype")
}

// CorrectionEngine previews this as one atomic change and retains the source records.
internal suspend fun FinanceRepository.previewBusinessProfit(lines: List<Investment>, name: String) {
    val first = lines.first()
    val project = first.projectId
    val today = LocalDate.now().toString()
    requireOpenPreview(today, project)
    val current = dao.getSnapshotInvestments().filter {
        it.projectId == project && it.groupId == first.groupId && !it.archived
    }
    require(lines.size == current.size && lines.toSet() == current.toSet() &&
        lines.all { it.onlyProfitLeft && it.date <= today }) {
        "Review this holding. All funding lines must have their full capital returned."
    }
    val label = name.trim()
    require(label.isNotEmpty() && label.length <= 100 && dao.getAllAccountsList().none {
        it.projectId == project && it.name.trim().equals(label, true)
    }) { "Choose a new account name." }
    val id = Ids.newId()
    val balance = lines.sumOf { it.currentVal.toBigDecimal() }.toDouble()
    require(balance.isFinite())
    for (line in lines) {
        val receipts = dao.getTransactionsByRef(line.id).filter { it.isReturnFor(line) }
        require(receipts.none { it.date > today } &&
            abs(receipts.sumOf { it.amount } - line.withdrawn) < 0.005) {
            "Reconcile the previous withdrawals first."
        }
        dao.insertInvestment(line.moveProfit(id))
    }
    insertAccount(Account(id, label, BUSINESS_PROFIT, balance, projectId = project,
        notes = "Held with ${first.name}. Opening profit moved from Investments on $today."))
}

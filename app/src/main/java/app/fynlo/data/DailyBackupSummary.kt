package app.fynlo.data

import app.fynlo.data.local.FynloDao
import app.fynlo.logic.NetWorthTotals

/** Read in one Room transaction. The cloud summary covers the whole owner's ledger. */
internal suspend fun FynloDao.dailyBackupSummary(date: String): Map<String, Any>? {
    val cash = getAllAccountsList()
    val loans = getSnapshotBorrowers()
    val debts = getSnapshotDebts()
    val holdings = getSnapshotInvestments()
    if (cash.isEmpty() && loans.isEmpty() && debts.isEmpty() && holdings.isEmpty()) return null
    val totals = NetWorthTotals.calculate(
        cash, holdings, loans, debts, getSnapshotPayments(), getSnapshotDebtPayments(), date
    )
    require(totals.netWorth.isFinite())
    return mapOf(
        "date" to date, "netWorth" to totals.netWorth,
        "accountCount" to cash.size, "txnCount" to getAllTransactionsList().size,
        "borrowerCount" to loans.size, "debtCount" to debts.size, "investCount" to holdings.size,
        "accountNames" to cash.map { it.name }, "accountBals" to cash.map { it.balance },
        "createdAt" to System.currentTimeMillis()
    )
}

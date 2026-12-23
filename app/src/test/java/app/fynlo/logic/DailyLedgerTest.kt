package app.fynlo.logic

import app.fynlo.data.model.*
import org.junit.Assert.*
import org.junit.Test

class DailyLedgerTest {
    private val account = Account("a", "Cash", "Cash", 455000.0)
    private val debit = Transaction("paid", "2025-01-15", "Expense", 545000.0, fromAcctId = account.id,
        category = "Debt Repayment")
    private val memo = debit.copy(id = "interest", amount = 45000.0, tags = "journal_only", category = "Interest Expense")

    @Test fun paiseAndDatedTransfersSurviveStatementChecks() {
        val check = StatementCheck("2025-01-01", 99.99, "Cash count")
        val transfer = debit.copy(type = "Transfer", amount = 0.01, toAcctId = "other")
        val result = compareStatement(account.copy(balance = 99.98), listOf(transfer), check)
        assertEquals(99.99, result.book, 0.0)
        assertEquals(0.0, result.difference, 0.0)
        assertTrue(check.copy(actual = 99.98).replaces(check))
        assertFalse(check.copy(matched = setOf("row")).replaces(check))
    }

    @Test fun memoNeverDebitsCashTwice() {
        val rows = listOf(debit, memo)
        val trail = MoneyTrail.account(account, rows)
        assertEquals(545000.0, trail.moneyOut, 0.001)
        assertEquals(1000000.0, trail.openingBalance, 0.001)
        assertEquals(1, trail.transactionCount)
        val count = StatementCheck(debit.date, 450000.0, "Cash count")
        val result = compareStatement(account, rows, count)
        assertEquals(listOf(debit), result.unmatched)
        val checked = compareStatement(account, rows, count.copy(matched = setOf(debit.checkKey())))
        assertTrue(checked.unmatched.isEmpty())
        assertEquals(-5000.0, checked.difference, 0.001)
        assertEquals(1000000.0, compareStatement(account, rows, count.copy(date = "2025-01-14")).book, 0.001)
    }

    @Test fun changedRowsReopenAndOtherLedgersAreExcluded() {
        val check = StatementCheck(debit.date, account.balance, "Bank statement", setOf(debit.checkKey()))
        val updated = debit.copy(amount = 500000.0)
        val result = compareStatement(account, listOf(updated, debit.copy(projectId = "family")), check)
        assertEquals(listOf(updated), result.unmatched)
    }

    @Test fun duplicatedCashCorrectionIsNotABusinessLoss() {
        val old = NetWorthSnapshot("2025-01-01", 5000000.0, 7700000.0, 2700000.0)
        val current = NetWorthTotals.calculate(listOf(account.copy(balance = 0.0)),
            listOf(Investment("i", "Business", "Business", invested = 5000000.0, currentVal = 5000000.0, date = old.date)),
            emptyList(), listOf(Debt("d", "Loan", amount = 2700000.0, rate = 0.0, date = old.date)),
            emptyList(), emptyList(), debit.date)
        val changes = changeSince(old, current, listOf(debit.copy(category = "Balance Correction", amount = 2700000.0), memo))
        assertEquals(-2700000.0, changes.net, 0.001)
        assertEquals(changes.net, changes.corrections, 0.001)
        assertEquals(changes.net, changes.assetChange, 0.001)
        assertEquals(0.0, changes.liabilityChange, 0.001)
        assertEquals(0.0, changes.spent, 0.001)
        assertEquals(5000000.0, current.totalInvestments, 0.001)
    }
}

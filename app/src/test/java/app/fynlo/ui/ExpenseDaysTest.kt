package app.fynlo.ui

import app.fynlo.data.model.Transaction
import app.fynlo.ui.screens.expenseDays
import org.junit.Assert.assertEquals
import org.junit.Test

class ExpenseDaysTest {
    @Test fun completeDaysIncludeEveryExpenseInLedgerOrder() {
        val expenses = (1..22).map {
            Transaction(id = "expense-$it", date = "2026-12-10", type = "Expense",
                amount = 10.25, category = "Food", createdAt = it.toLong())
        }
        val next = expenses.first().copy(id = "next", date = "2026-12-11")
        val days = expenseDays(expenses + next)
        assertEquals(listOf(next.date, expenses.first().date), days.keys.toList())
        val fullDay = days.getValue("2026-12-10")
        assertEquals(expenses.reversed(), fullDay)
        assertEquals(225.50, fullDay.sumOf { it.amount }, 0.0)
    }
}

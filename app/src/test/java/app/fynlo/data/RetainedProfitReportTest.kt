package app.fynlo.data

import app.fynlo.data.model.Investment
import app.fynlo.logic.ProfitTotals
import org.junit.Assert.assertEquals
import org.junit.Test

class RetainedProfitReportTest {
    private val lot = Investment("one", "Studio", "Business", invested = 1000.0,
        withdrawn = 1020.0, realized = 20.0, currentVal = 145.31, date = "2025-02-01")
    private fun report(vararg rows: Investment) =
        ProfitTotals.calculate(emptyList(), rows.toList(), emptyList(), emptyList())

    @Test fun multipleLinesMoveOnceWithoutChangingRevenueOrNetProfit() {
        val second = lot.copy(id = "two", currentVal = 303.77)
        val old = report(lot, second)
        val moved = report(lot.moveProfit("p"), second.moveProfit("p"))
        assertEquals(0.0, old.retainedBusinessProfit, 0.0)
        assertEquals(449.08, moved.retainedBusinessProfit, 0.0001)
        assertEquals(0.0, moved.unrealized, 0.0)
        assertEquals(40.0, moved.revenue, 0.0)
        assertEquals(old.revenue, moved.revenue, 0.0)
        assertEquals(old.netProfit, moved.netProfit, 0.0)
        assertEquals(old.investmentGain, moved.investmentGain, 0.0001)
    }

    @Test fun preserveActiveLossAndOrdinaryArchive() {
        val loss = lot.copy(id = "loss", currentVal = 800.0, withdrawn = 0.0, realized = 0.0)
        val closed = lot.copy(id = "old", currentVal = 0.0, subtype = "fynlo:archived:")
        val result = report(lot.moveProfit("p"), loss, closed)
        assertEquals(-200.0, result.unrealized, 0.0)
        assertEquals(145.31, result.retainedBusinessProfit, 0.0)
        assertEquals(40.0, result.realized, 0.0)
        assertEquals(-14.69, result.investmentGain, 0.0001)
    }
}

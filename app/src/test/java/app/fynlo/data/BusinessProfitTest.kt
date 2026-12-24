package app.fynlo.data

import app.fynlo.data.model.Investment
import app.fynlo.data.model.Account
import app.fynlo.logic.NetWorthTotals
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BusinessProfitTest {
    private val lot = Investment("a", "Studio", "Business", subtype = "fynlo:group:abc",
        invested = 10000.0, withdrawn = 10250.0, realized = 250.0, currentVal = 8750.45, date = "2025-01-01")

    @Test fun moveOncePreservingHistory() {
        val closed = lot.moveProfit("p")
        assertTrue(closed.archived)
        assertFalse(closed.onlyProfitLeft)
        assertEquals(lot.groupId, closed.groupId)
        assertEquals(lot.totalGain, closed.totalGain, 0.001)
        assertEquals(lot.withdrawn, closed.withdrawn, 0.0)
        assertEquals(lot.realized, closed.realized, 0.0)
        assertEquals(lot.currentVal, closed.profitMoved, 0.0)
        val restored = Json.decodeFromString<Investment>(Json.encodeToString(closed))
        assertEquals(closed, restored)
        assertTrue(runCatching { restored.moveProfit("again") }.isFailure)
    }

    @Test fun rejectUnreturnedPrincipalAndInvalidValues() {
        for (i in listOf(lot.copy(withdrawn=10249.99), lot.copy(currentVal=0.0),
            lot.copy(currentVal=Double.NaN), lot.copy(currentVal=0.001))) {
            assertTrue(runCatching { i.moveProfit("p") }.isFailure)
        }
    }

    @Test fun replacementDoesNotAddWealth() {
        fun totals(a: List<Account>, i: Investment) = NetWorthTotals.calculate(
            a, listOf(i), emptyList(), emptyList(), emptyList(), emptyList(), "2026-01-01")
        val before = totals(emptyList(), lot)
        val after = totals(listOf(Account("p","Studio Profit",BUSINESS_PROFIT,lot.currentVal)), lot.moveProfit("p"))
        assertEquals(before.netWorth, after.netWorth, 0.001)
        assertEquals(0.0, after.totalInvestments, 0.0)
        assertEquals(lot.currentVal, after.totalCash, 0.0)
    }
}

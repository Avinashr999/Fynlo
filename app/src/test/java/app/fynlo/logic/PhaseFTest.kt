package app.fynlo.logic

import app.fynlo.data.SyncStatus
import app.fynlo.data.moveProfit
import app.fynlo.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PhaseFTest {
    private val today = LocalDate.of(2026, 12, 24)
    private val entry = Transaction("t",today.toString(),"Expense",500000.0,fromAcct="HDFC",category="Bills")

    @Test fun searchUsesDirectionAndExactAmounts() {
        val q = PlainMoney.query("Where did my ₹5 lakh go?")!!
        assertTrue(q.matches(entry))
        assertFalse(q.matches(entry.copy(type="Income",fromAcct="",toAcct="HDFC")))
        assertFalse(q.matches(entry.copy(tags="journal_only")))
        assertFalse(q.matches(entry.copy(amount=500000.01)))
        assertTrue(PlainMoney.query("HDFC 5,00,000")!!.matches(entry))
        assertFalse(PlainMoney.query("ICICI 500k")!!.matches(entry))
    }

    @Test fun draftsUseLocalDatesAndDigits() {
        assertEquals(EntryDraft(false,500.0,"2026-12-24","Food"),PlainMoney.draft("భోజనానికి ౫౦౦ ఖర్చు",today))
        assertEquals(EntryDraft(true,25000.0,"2026-12-23","Salary"),PlainMoney.draft("Received 25,000 salary yesterday",today))
        assertEquals(EntryDraft(false,500.0,"2026-12-24","Food"),PlainMoney.draft("Spent ₹500 on food from HDFC",today))
        assertEquals(300000.0,PlainMoney.query("౩ లక్షలు")!!.amount,0.0)
    }

    @Test fun refusesAmbiguousOrLinkedAmounts() {
        listOf("spent 1,23","spent -20","spent 500 and 20","received 500 loan","received 500 paid",
            "spent 1.234","spent 0","spent 200 tomorrow","received investment returns 300").forEach {
            assertNull(it,PlainMoney.draft(it,today))
        }
    }

    @Test fun healthDenominatorMustExist() {
        assertEquals("Unavailable",shareLabel(100.0,0.0))
        assertEquals("12.5%",shareLabel(1.0,8.0))
    }

    @Test fun zeroValueWarningRequiresVerifiedArchiveToDismiss() {
        val account = Account("a","CLX Profit","Business Profit",200.0)
        val archived = Investment("i","CLX","Business",invested=500.0,currentVal=200.0,date=today.toString(),withdrawn=500.0).moveProfit("a")
        fun flagged(i: Investment,a: Account) = LedgerAccountability.inspect(listOf(a),emptyList(),emptyList(),emptyList(),
            listOf(i),emptyList(),emptyList(),SyncStatus.Synced,today).issues.any { it.title == "Investment value looks missing" }
        assertFalse(flagged(archived,account))
        assertTrue(flagged(archived.copy(subtype=""),account))
        assertTrue(flagged(archived.copy(withdrawn=0.0),account))
        assertTrue(flagged(archived,account.copy(projectId="other")))
        assertTrue(flagged(archived,account.copy(type="Cash")))
    }
}

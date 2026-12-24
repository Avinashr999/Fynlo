package app.fynlo.logic

import app.fynlo.data.SyncStatus
import app.fynlo.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class WaiverReviewTest {
    private val loan = Borrower("a","Sample",amount=10000.0,rate=12.0,date="2026-01-01",interestWaived=500.0)
    private val debt = Debt("a","Sample",amount=10000.0,rate=12.0,date="2026-01-01",interestWaived=500.0)
    private val event = WaiverReview.of(loan).confirmation()
    private fun report(row: Borrower, events: List<AuditEvent>) =
        LedgerAccountability.inspect(emptyList(), emptyList(), listOf(row), listOf(debt), emptyList(),
            emptyList(), emptyList(), SyncStatus.Synced, LocalDate.parse("2026-01-02"), auditEvents=events)

    @Test fun onlyExactRecordClearsAndNoMoneyMoves() {
        val before = report(loan,emptyList())
        val after = report(loan,listOf(event,event))
        assertEquals(2,before.issues.count { it.waiver != null })
        assertEquals(1,after.verifiedWaivers.size)
        assertEquals("debt",after.issues.single { it.waiver != null }.recordType)
        assertEquals(before.issueCount-1,after.issueCount)
        assertEquals(before.trails,after.trails)
        assertEquals(0.0,event.amountDelta,0.0)
        val both = report(loan,listOf(event,WaiverReview.of(debt).confirmation()))
        assertEquals(2,both.verifiedWaivers.size)
        assertFalse(both.issues.any { it.waiver != null })
    }
    @Test fun scopeAndChangedTermsAreRechecked() {
        listOf(loan.copy(id="b"),loan.copy(projectId="other"),loan.copy(interestWaived=501.0),
            loan.copy(date="2025-12-31"),loan.copy(rate=8.0)).forEach {
            assertTrue(report(it,listOf(event)).verifiedWaivers.isEmpty())
            assertEquals(2,report(it,listOf(event)).issues.count { issue -> issue.waiver != null })
        }
        assertTrue(report(loan.copy(interestWaived=-500.0),listOf(event)).issues.any { it.title == "Negative interest waiver" })
    }
}

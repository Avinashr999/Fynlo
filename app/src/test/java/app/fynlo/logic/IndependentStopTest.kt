package app.fynlo.logic

import app.fynlo.data.SyncStatus
import app.fynlo.data.model.Borrower
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class IndependentStopTest {
    private val loan = Borrower("demo","Test loan",amount=100000.0,rate=36.0,date="2024-01-01",
        due="2024-01-02",stopInterestAfterDue=true,interestWaived=90000.0)
    private val moved = loan.withoutDeadline()

    @Test fun beforeAndAfterHaveSameInterestAndPrincipal() {
        for (date in listOf("2024-01-01","2024-01-02","2026-12-24","2035-01-01")) {
            val snapshot = InterestPolicy.borrowerSnapshot(loan,emptyList(),date)
            assertEquals(snapshot, InterestPolicy.borrowerSnapshot(moved,emptyList(),date))
            assertEquals(0.0,snapshot.interestDue,0.0)
            assertEquals(loan.amount,snapshot.principalOutstanding,0.0)
        }
        assertEquals("",moved.due)
        assertEquals(loan.due,moved.interestStopDate)
        assertEquals(WaiverReview.of(loan),WaiverReview.of(moved))
    }

    @Test fun onlyReminderChanges() {
        fun report(row: Borrower) = LedgerAccountability.inspect(emptyList(),emptyList(),listOf(row),
            emptyList(),emptyList(),emptyList(),emptyList(),SyncStatus.Synced,LocalDate.parse("2026-12-24"),
            auditEvents=listOf(WaiverReview.of(loan).confirmation()))
        val old = report(loan).reminders.single()
        val new = report(moved).reminders.single()
        assertTrue(old.overdue)
        assertTrue(new.noDate)
        assertFalse(new.needsAttention)
        assertEquals(old.key,new.key)
        assertEquals(1,report(moved).verifiedWaivers.size)
    }

    @Test fun preservesLegacyEncodingAndRoundTripsCutoff() {
        val json = Json { encodeDefaults = true }
        assertFalse(json.encodeToString(loan).contains("interestStopDate"))
        for (row in listOf(loan,moved)) assertEquals(row,json.decodeFromString<Borrower>(json.encodeToString(row)))
    }
}

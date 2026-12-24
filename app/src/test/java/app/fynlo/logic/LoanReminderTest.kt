package app.fynlo.logic

import app.fynlo.data.SyncStatus
import app.fynlo.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class LoanReminderTest {
    private val day = LocalDate.parse("2026-12-24")
    private val loan = Borrower("a","Sample",amount=1000.0,rate=0.0,date="2025-01-01",due="2026-12-23")
    private fun report(b: Borrower, choices: Map<String,String> = emptyMap(), today: LocalDate = day) =
        LedgerAccountability.inspect(emptyList(),emptyList(),listOf(b),emptyList(),emptyList(),emptyList(),
            emptyList(),SyncStatus.Synced,today,reminderChoices=choices)

    @Test fun ageAloneDoesNotTriggerReminders() {
        for (due in listOf("","2026-12-24","2027-01-12")) {
            val result = report(loan.copy(due=due))
            assertFalse(result.reminders.single().needsAttention)
            assertFalse(result.issues.any { it.title.contains("Older open") })
        }
        assertTrue(report(loan.copy(due="invalid")).reminders.single().invalidDate)
        assertTrue(report(loan).issues.any { it.title == "Loan overdue" })
    }

    @Test fun closedOrZeroBalanceExcluded() {
        for (status in listOf("Settled","WrittenOff","Cleared")) {
            assertTrue(report(loan.copy(status=status)).reminders.isEmpty())
        }
        assertNull(row(principal=0.0))
        assertTrue(row(principal=0.0,interest=0.01)!!.needsAttention)
    }

    private fun row(principal: Double=1.0, interest: Double=0.0, dates: List<String> = emptyList()) =
        LoanReminder.create("personal","loan","a","Sample","2025-01-01","2026-12-01","Active",
            1000.0,10.0,principal,interest,dates,day,emptyMap())

    @Test fun snoozeExpiresExactlyAndChangesReopen() {
        val key = report(loan).reminders.single().key
        for (days in listOf(30L,60L,90L)) {
            val choices = mapOf(key to (LoanReminder.LONG_TERM + "|" + day.plusDays(days)))
            val item = report(loan,choices).reminders.single()
            assertTrue(item.overdue)
            assertEquals(LoanReminder.LONG_TERM,item.verified)
            assertFalse(item.needsAttention)
            assertTrue(report(loan,choices,day.plusDays(days)).reminders.single().needsAttention)
            assertTrue(report(loan.copy(due="2026-12-22"),choices).reminders.single().needsAttention)
            assertTrue(report(loan.copy(projectId="other"),choices).reminders.single().needsAttention)
        }
        assertTrue(report(loan,mapOf(key to LoanReminder.LONG_TERM)).reminders.single().needsAttention)
    }

    @Test fun optionalReviewCanBeScheduledOrVerified() {
        val open = loan.copy(due="")
        val key = report(open).reminders.single().key
        assertEquals(LoanReminder.OPEN_ENDED, report(open,mapOf(key to LoanReminder.OPEN_ENDED)).reminders.single().verified)
        assertTrue(report(open,mapOf(key to day.toString())).issues.any { it.title=="Scheduled review" })
    }

    @Test fun countsDistinctRecentInterestMonthsOnly() {
        assertTrue(row(dates=listOf("2026-10-01","2026-11-30","2026-12-01"))!!.monthly)
        assertFalse(row(dates=listOf("2026-10-01","2026-10-02","2026-12-01","2027-01-01"))!!.monthly)
    }

    @Test fun debtRemindersAreSeparateAndRespectInterestOnlyPayments() {
        val d = Debt("a","Sample",amount=1000.0,rate=12.0,date=loan.date,due=loan.due,paid=1100.0,paidInterest=1100.0)
        val payment = DebtPayment("p","a","Sample","2026-12-01","Interest Only",1100.0,interest=1100.0)
        val r = LedgerAccountability.inspect(emptyList(),emptyList(),listOf(loan),listOf(d),emptyList(),
            emptyList(),listOf(payment),SyncStatus.Synced,day)
        assertTrue(r.issues.any { it.title=="Debt overdue" })
        assertEquals(1000.0,r.reminders.single { it.kind=="debt" }.principal,0.0)
        assertEquals(2,r.reminders.map { it.key }.distinct().size)
    }
}

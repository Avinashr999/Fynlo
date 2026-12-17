package app.fynlo.logic

import app.fynlo.data.model.RecurringTransaction
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecurringScheduleTest {
    private val item = RecurringTransaction(amount=10.0, dayOfMonth=31)
    private val today = LocalDate.parse("2026-02-28")
    @Test fun lastDayIsClampedAndRestored() {
        assertTrue(RecurringSchedule.due(item,today))
        assertFalse(RecurringSchedule.due(item,today.minusDays(1)))
        assertEquals(LocalDate.parse("2026-03-31"),RecurringSchedule.next(item.copy(lastRun=today.toString()),today))
        assertTrue(RecurringSchedule.due(item,LocalDate.parse("2028-02-29")))
    }
    @Test fun isoAndLegacyDatesCannotDoublePost() {
        for (date in listOf("28-02-2026","2026-02-28","2026-03-01","bad date")) {
            assertFalse(RecurringSchedule.due(item.copy(lastRun=date),today))
        }
        assertTrue(RecurringSchedule.due(item.copy(lastRun="31-01-2026"),today))
    }
    @Test fun weeklyAndAnnualSchedulesMatchWorker() {
        val monday = LocalDate.parse("2026-03-02")
        assertTrue(RecurringSchedule.due(item.copy(frequency="Weekly"),monday))
        assertFalse(RecurringSchedule.due(item.copy(frequency="Weekly"),today))
        assertTrue(RecurringSchedule.due(item.copy(frequency="Yearly"),LocalDate.parse("2026-01-31")))
        assertFalse(RecurringSchedule.due(item.copy(frequency="Yearly"),today))
    }
    @Test fun neverPostInactiveOrInvalidEntries() {
        assertFalse(RecurringSchedule.due(item.copy(isActive=false),today))
        for (amount in listOf(0.0,-1.0,Double.NaN,Double.POSITIVE_INFINITY)) {
            assertFalse(RecurringSchedule.due(item.copy(amount=amount),today))
        }
    }
}

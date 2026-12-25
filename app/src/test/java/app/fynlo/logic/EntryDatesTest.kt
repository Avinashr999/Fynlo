package app.fynlo.logic

import org.junit.Assert.*
import org.junit.Test

class EntryDatesTest {
    @Test fun datePreferenceDoesNotChangeLedgerDay() {
        for (value in listOf("2026-05-04", "04-05-2026")) {
            assertEquals("04-05-2026", DateUtils.entryLabel(value,"dd-MM-yyyy"))
            assertEquals("05-04-2026", DateUtils.entryLabel(value,"MM-dd-yyyy"))
            assertEquals("2026-05-04", DateUtils.entryLabel(value,"yyyy-MM-dd"))
            assertEquals("2026-05-04", DateUtils.entryDay(value).toString())
        }
    }
    @Test fun emptyAndUnknownDatesNeverBecomeToday() {
        assertNull(DateUtils.entryDay("29-02-2025"))
        assertEquals("2024-02-29", DateUtils.entryDay("29-02-2024").toString())
        assertEquals("",DateUtils.entryLabel("","yyyy-MM-dd"))
        assertEquals("uncertain",DateUtils.entryLabel("uncertain","dd-MM-yyyy"))
    }
}

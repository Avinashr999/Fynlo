package app.fynlo.data.remote

import app.fynlo.logic.LoanReminder
import org.junit.Assert.*
import org.junit.Test

class ReminderSyncTest {
    private val a = digest("loan")
    private val b = digest("debt")
    private val date = "2027-02-22"
    private val label = LoanReminder.LONG_TERM
    private val both = mapOf(a to label,b to date)

    @Test fun onlyValidPreferenceFields() {
        assertEquals(both,ReminderFields.read(both + mapOf("name" to label, digest("bad") to "2027-02-30")))
        assertTrue(ReminderFields.valid(a,LoanReminder.OPEN_ENDED + "|" + date))
        assertFalse(ReminderFields.valid(a,label + "|bad"))
        assertFalse(ReminderFields.valid("loan",label))
        assertTrue(ReminderFields.read(mapOf(a to 950.0)).isEmpty())
    }

    @Test fun firstImportNeverReplacesServerDecisions() {
        assertEquals(both,ReminderFields.missing(both,emptyMap<String,String>()))
        assertEquals(mapOf(b to date),ReminderFields.missing(both,mapOf(a to date)))
        assertTrue(ReminderFields.missing(both,both).isEmpty())
    }

    @Test fun clearDoesNotResurrectLegacyChoice() {
        val cleared = mapOf(a to "", b to date)
        assertTrue(ReminderFields.missing(both,cleared).isEmpty())
        assertEquals(mapOf(b to date), ReminderFields.visible(cleared))
        assertEquals(mapOf(a to ""),ReminderFields.changes(cleared,both))
        assertTrue(ReminderFields.changes(cleared,cleared).isEmpty())
    }

    @Test fun mergeOnlyChangedKeys() {
        val pending = mapOf(a to date)
        assertEquals(pending,ReminderFields.changes(pending,both))
        assertEquals(mapOf(a to date,b to date),both + ReminderFields.changes(pending,both))
        assertTrue(ReminderFields.changes(both,both).isEmpty())
    }
}

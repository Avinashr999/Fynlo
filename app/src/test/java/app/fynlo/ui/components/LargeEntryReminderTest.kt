package app.fynlo.ui.components

import org.junit.Assert.*
import org.junit.Test

class LargeEntryReminderTest {
    @Test fun usesInclusiveThresholdForBothEntryTypes() {
        for (value in listOf(0.0, -1.0, 49999.99, Double.NaN, Double.POSITIVE_INFINITY))
            assertFalse(needsProofReminder(value, false))
        for (value in listOf(50000.0, 50000.01, 90000.0))
            assertTrue(needsProofReminder(value, false))
    }

    @Test fun selectingProofHidesTheReminderAndRemovingItRestoresIt() {
        assertFalse(needsProofReminder(50000.0, true))
        assertTrue(needsProofReminder(50000.0, false))
    }
}

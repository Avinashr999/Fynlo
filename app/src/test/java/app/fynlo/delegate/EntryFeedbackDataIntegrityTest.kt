package app.fynlo.delegate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EntryFeedbackDataIntegrityTest {
    @Test fun confirmedOnlyAfterBothSidesOfTransfer() = runBlocking {
        val log = mutableListOf<String>()
        val event = EntrySaved("Transfer recorded", 850.0, "personal")
        afterEntryWrite(event, {
            assertSame(event, it)
            log += "receipt"
        }) {
            log += "debit"
            kotlinx.coroutines.yield()
            log += "credit"
        }
        assertEquals(listOf("debit", "credit", "receipt"), log)
    }

    @Test fun failedOrCancelledWritesNeverShowSuccess() = runBlocking {
        val receipts = mutableListOf<EntrySaved>()
        for (failure in listOf(IllegalStateException("closed month"), CancellationException("cancelled"))) {
            val result = runCatching {
                afterEntryWrite(EntrySaved("Expense saved"), { receipts += it }) { throw failure }
            }
            assertSame(failure, result.exceptionOrNull())
        }
        assertTrue(receipts.isEmpty())
    }

    @Test fun directAndGuidedEntryUseTheSameLabels() {
        assertEquals("Expense saved", entryLabel("Expense"))
        assertEquals(entryLabel("Expense"), entryLabel("Spent"))
        assertEquals(entryLabel("Income"), entryLabel("Received"))
        assertEquals(entryLabel("Transfer"), entryLabel("Moved"))
        assertEquals("Entry saved", entryLabel(""))
    }
}

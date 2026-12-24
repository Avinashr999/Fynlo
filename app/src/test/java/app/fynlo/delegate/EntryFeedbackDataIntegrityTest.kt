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

    @Test fun closeTheFormBeforeShowingTheReceipt() = runBlocking {
        val log = mutableListOf<String>()
        afterEntryWrite(EntrySaved("Payment recorded"), { log.add(it.label) }, { error ->
            assertNull(error)
            log.add("dismiss")
        }) { log.add("committed") }
        assertEquals(listOf("committed", "dismiss", "Payment recorded"), log)
    }

    @Test fun rejectedDraftGetsOneErrorAndNoSuccess() = runBlocking {
        val results = mutableListOf<String?>()
        afterEntryWrite(EntrySaved("Loan updated"), { fail("False receipt") }, { results.add(it) }) {
            throw IllegalStateException("Month closed")
        }
        assertEquals(listOf("Month closed"), results)
    }

    @Test fun receiptNeverCrossesLedgersOrPrivacyMode() {
        val entry = EntrySaved("Expense saved", 850.0, "personal")
        assertTrue(entry.visibleIn("", false))
        assertFalse(entry.visibleIn("personal", true))
        assertFalse(entry.visibleIn("business", false))
        assertFalse(EntrySaved("Project saved").visibleIn("personal", true))
    }

    @Test fun repeatedTapStartsOneWriteAndFailurePermitsRetry() {
        val form = app.fynlo.ui.components.EntrySubmission()
        var saved = false
        var writes = 0
        lateinit var finish: EntryResult
        fun tap() = form.submit({ saved = true }) { done ->
            writes++
            finish = done
        }
        tap()
        tap()
        assertEquals(1, writes)
        assertTrue(form.saving)
        finish("Closed period")
        assertFalse(form.saving)
        assertFalse(saved)
        assertEquals("Closed period", form.error)
        tap()
        assertEquals(2, writes)
        finish(null)
        assertTrue(saved)
    }
}

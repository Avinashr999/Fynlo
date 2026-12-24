package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.*
import org.junit.Test
import org.junit.Assert.*

class LedgerReviewTest {
    private val date = "2025-12-01"
    private val cash = Transaction("a",date,"Income",100.0,category = "Other Income")
    private val lot = Investment("x","Business","Business",invested=100.0,currentVal=150.0,date=date)
    @Test fun routesNeedEvidenceAndSameProject() {
        val identical = cash.copy(id = "b")
        val receipt = cash.copy(tags = "fynlo-route:b|c|linked")
        assertTrue(cash.connections(listOf(identical)).isEmpty())
        assertTrue(receipt.connections(listOf(identical.copy(projectId="family"))).isEmpty())
        assertEquals(2,receipt.connections(listOf(identical, cash.copy(id="c"))).size)
        assertEquals("Linked withdrawal",identical.connections(listOf(receipt)).single().first)
        assertFalse(receipt.restorable())
        assertFalse(cash.copy(ref="loan").restorable())
        assertTrue(cash.unidentified())
        assertFalse(cash.copy(ref="loan").unidentified())
    }

    @Test fun transferredProfitIsReportedOnlyOnce() {
        val archived = lot.copy(withdrawn=120.0,realized=20.0,currentVal=80.0).moveProfit("profit")
        val result = businessTotals(listOf(archived),emptyList(),emptyList(),emptyList(),date)
        assertEquals(100.0,result.recovered,0.0)
        assertEquals(80.0,result.moved,0.0)
        assertEquals(100.0,result.gain,0.0)
        assertEquals(0.0,result.current,0.0)
        assertEquals(result.gain,result.net,0.0)
    }

    @Test fun sharedDebtAndCostBoundaries() {
        val debt = Debt("d","Example",amount=400.0,rate=1.0,date=date)
        val p = DebtPayment("p","d","Example",date,"Interest Only",40.0,interest=40.0)
        val expense = cash.copy(ref="x",type="Expense",category="Materials",amount=5.0)
        val a = lot.copy(linkedDebtId="d")
        val result = businessTotals(listOf(a,a.copy(id="y")),listOf(debt),
            listOf(p,p.copy(date="2026-01-01"),p.copy(projectId="family")),
            listOf(expense,expense.copy(projectId="family"),expense.copy(tags="journal_only")),date)
        assertEquals(20.0,result.paidInterest,0.0)
        assertTrue(result.sharedFunding)
        assertEquals(75.0,result.net,0.0)
        assertTrue(businessTotals(listOf(a),emptyList(),listOf(p),emptyList(),date).missingFunding)
    }

    @Test fun overpaymentAndDateBoundaries() {
        assertNull(paymentWarning(110.0,110.0,100.0,100.0,10.0,10.0))
        assertNotNull(paymentWarning(110.01,110.0,100.0,100.0,10.01,10.0))
        assertNotNull(paymentWarning(105.0,110.0,105.0,100.0,0.0,10.0))
        assertNotNull(paymentWarning(Double.NaN,110.0,0.0,100.0,0.0,10.0))
        assertEquals(listOf("2026-01","2025-12"),interestMonths(date,"2026-01-01"))
        assertTrue(interestMonths(date,"2025-11-30").isEmpty())
    }

    @Test fun crossMonthPreviewExplainsBothMonths() {
        val data=BackupData(transactions=listOf(cash))
        val plan=CorrectionPlan("e","Review",date,data,data.copy(transactions=listOf(cash.copy(date="2026-01-01"))))
        val changes=plan.monthEffects("personal")
        assertEquals(listOf("2025-12","2026-01"),changes.map { it.month })
        assertTrue(changes.all { it.old != it.proposed })
        assertTrue(plan.monthEffects("parents").isEmpty())
    }

    @Test fun encryptedCorrectionRoundTripAndLegacyCompatibility() {
        val folder = kotlin.io.path.createTempDirectory().toFile()
        val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val codec = ProtectedPlan { key }
        val store = CorrectionStore(folder,codec)
        val data = BackupData(transactions=listOf(cash))
        val plan = CorrectionPlan("safe","Confidential receipt",date,data,data.copy(transactions=emptyList()))
        store.save(plan)
        assertEquals(plan,store.load(plan.id))
        val file = folder.resolve("safe.fynlo")
        assertFalse(file.readBytes().decodeToString().contains(plan.title))
        file.copyTo(folder.resolve("wrong.fynlo"))
        assertTrue(runCatching { store.load("wrong") }.isFailure)
        file.appendBytes(byteArrayOf(1))
        assertTrue(runCatching { store.load(plan.id) }.isFailure)
        val legacy = plan.copy(id="legacy")
        CorrectionStore(folder).save(legacy)
        assertEquals(legacy,store.load("legacy"))
    }

    @Test fun protectionFailurePreventsCommit() {
        val folder = kotlin.io.path.createTempDirectory().toFile()
        val unavailable = object : CorrectionCipher {
            override fun seal(id: String, bytes: ByteArray): ByteArray = error("Key unavailable")
            override fun open(id: String, bytes: ByteArray): ByteArray = error("Key unavailable")
        }
        val data = BackupData(transactions=listOf(cash))
        val plan = CorrectionPlan("s","Review",date,data,data.copy(transactions=emptyList()))
        var committed = false
        assertTrue(runCatching { kotlinx.coroutines.runBlocking {
            approveCorrection(plan,data,date,CorrectionStore(folder,unavailable)) { committed=true }
        } }.isFailure)
        assertFalse(committed)
        assertTrue(folder.listFiles()!!.isEmpty())
    }
}

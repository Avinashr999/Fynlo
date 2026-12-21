package app.fynlo

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import app.fynlo.data.model.Account
import app.fynlo.data.model.Transaction
import app.fynlo.logic.ExportUtility
import app.fynlo.logic.MoneyFlowReport
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MoneyFlowPdfTest {
    @Test fun exportCanBeOpenedByAndroid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val receipt = Transaction("receipt", "2026-09-03", "Income", 30378.0,
            toAcct = "Business", category = "Loan Repayment", ref = "legacy")
        val transfer = Transaction("transfer", receipt.date, "Transfer", receipt.amount,
            fromAcct = "Business", toAcct = "HDFC", category = "Account Transfer")
        val accounts = listOf(Account("a", "Business", "Cash", 0.0), Account("b", "HDFC", "Bank", 30378.0))
        val report = MoneyFlowReport.build(listOf(receipt, transfer), accounts)
        val file = File.createTempFile("flow-", ".pdf", context.cacheDir)
        try {
            file.outputStream().use { ExportUtility.generateMoneyFlowPDF(it, report) }
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertTrue(renderer.pageCount > 0)
                renderer.openPage(0).use { assertTrue(it.width > 0 && it.height > 0) }
            }
        } finally {
            file.delete()
        }
    }
}

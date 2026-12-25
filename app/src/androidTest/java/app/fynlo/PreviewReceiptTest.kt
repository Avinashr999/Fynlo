package app.fynlo

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.fynlo.data.model.*
import app.fynlo.data.*
import app.fynlo.delegate.CorrectionState
import app.fynlo.logic.BankStatementImport
import app.fynlo.logic.LedgerIssue
import app.fynlo.logic.LedgerIssueSeverity
import app.fynlo.logic.WaiverReview
import app.fynlo.logic.StatementCheck
import app.fynlo.ui.CheckLabel
import app.fynlo.ui.CheckProgress
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

/** Only run on an empty offline emulator. No fake success events are injected. */
class PreviewReceiptTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var vm: FinanceViewModel
    private lateinit var app: FynloApplication
    private val dao get() = app.dao
    private val day = LocalDate.now().toString()
    private val prior = LocalDate.now().minusMonths(3).toString()
    private val cash = "Demo Cash"
    private val bank = "Demo Bank"
    private val failures = mutableListOf<String>()
    private var passed = 0
    @Volatile private var error: String? = null
    private val done: (String?) -> Unit = { error = it }
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val rows get() = ui.onAllNodes(SemanticsMatcher.keyIsDefined(CheckLabel), useUnmergedTree = true)
    private fun <T> db(call: suspend () -> T) = runBlocking { call() }
    private fun tick(ms: Long) {
        ui.mainClock.advanceTimeBy(ms)
        ui.waitForIdle()
    }
    private fun waitFor(label: String, ready: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 6500
        while (!ready()) {
            check(error == null) { error.orEmpty() }
            check(SystemClock.elapsedRealtime() < until) { "Timed out " + label }
            tick(32)
            SystemClock.sleep(12)
        }
    }
    private fun screenshot(name: String) {
        val bmp = runner.uiAutomation.takeScreenshot() ?: return
        File(app.getExternalFilesDir(null),name+".png").outputStream().use {
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        bmp.recycle()
    }
    private fun verify(id: String, label: String, write: () -> Unit, persisted: suspend () -> Boolean) {
        error = null
        try {
            check(rows.fetchSemanticsNodes().isEmpty()) { "Previous receipt still visible" }
            write()
            waitFor(id) { rows.fetchSemanticsNodes().isNotEmpty() }
            fun progress(): Float {
                val node = rows.fetchSemanticsNodes().single()
                check(node.config[CheckLabel] == label) { "Expected $label, saw " + node.config[CheckLabel] }
                return node.config[CheckProgress]
            }
            val start = progress()
            tick(144)
            val middle = progress()
            tick(352)
            val end = progress()
            check(start < middle && middle < 1f && end == 1f) { "Check frames $start $middle $end" }
            rows[0].assertIsDisplayed()
            ui.onAllNodesWithText(label, substring = true, useUnmergedTree = true).onFirst().assertIsDisplayed()
            check(db(persisted)) { "Missing saved change" }
            if (id in setOf("income","transfer","collect-interest","debt-principal","asset","correct","reminder","goal","proof","csv")) screenshot(id)
            Log.i("FynloCheck","PASS | $id | $label | $start,$middle,$end")
            passed++
        } catch (e: Throwable) {
            failures += id
            Log.e("FynloCheck","FAIL | $id | " + e.toString().take(340), e)
            if (failures.size <= 4) screenshot("fail-"+id)
        } finally {
            ui.runOnUiThread { vm.bookRepairDelegate.dismiss() }
            tick(3000)
            if (rows.fetchSemanticsNodes().isNotEmpty()) {
                SystemClock.sleep(2520)
                tick(1000)
            }
        }
        check(failures.size < 8) { "Repeated test failures $failures" }
    }
    private fun correction(id: String, write: () -> Unit, persisted: suspend () -> Boolean) {
        verify(id,"Changes saved and checked", {
            write()
            val repair = vm.bookRepairDelegate
            waitFor("review") { repair.correction.value is CorrectionState.Review || repair.correction.value is CorrectionState.Message }
            val current = repair.correction.value
            check(current is CorrectionState.Review) { current.toString() }
            check(rows.fetchSemanticsNodes().isEmpty())
            repair.approve(current)
        },persisted)
    }
    @Test fun everyReceipt() {
        ui.waitUntil(30000) { ui.onAllNodesWithText(cash).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle {
            app = ui.activity.application as FynloApplication
            check(app.packageName == "app.fynlo.preview.light6paisa")
            vm = ViewModelProvider(ui.activity)[FinanceViewModel::class.java]
        }
        ui.mainClock.autoAdvance = false
        tick(700)
        val income = Transaction("qa-in",day,"Income",1140.0,toAcct=bank,toAcctId="demo-bank",category="Salary",desc="Test salary")
        val expense = Transaction("qa-out",day,"Expense",345.0,fromAcct=cash,fromAcctId="demo-cash",category="Fuel",desc="Test fuel")
        verify("income","Income recorded",{ vm.addReviewedTransaction(income,emptySet(),false,done) }) { dao.getTransactionById(income.id)?.amount == 1140.0 }
        verify("expense","Expense saved",{ vm.addReviewedTransaction(expense,emptySet(),false,done) }) { dao.getTransactionById(expense.id)?.amount == 345.0 }
        val source = db { dao.getAccountById("demo-bank")!! }
        val target = db { dao.getAccountById("demo-cash")!! }
        verify("transfer","Transfer recorded",{ vm.transferBetweenAccounts(source,target,90.0,done) }) {
            dao.getAccountById(source.id)?.balance == source.balance - 90 && dao.getAccountById(target.id)?.balance == target.balance + 90
        }
        val csv = listOf(income.copy(id="csv-1",amount=1468.0,desc="Test imported income"),expense.copy(id="csv-2",amount=932.0,desc="Test imported fuel"))
        verify("csv","2 imported",{ db { vm.importReviewed(csv.map { BankStatementImport.RowResult.Ok(it) }) } }) {
            csv.all { dao.getTransactionById(it.id)?.amount == it.amount }
        }
        verify("delete-many","Entries deleted",{ vm.deleteTransactions(db { csv.map { dao.getTransactionById(it.id)!! } }) }) { csv.none { dao.getTransactionById(it.id)!=null } }
        val saved = db { dao.getTransactionById(expense.id)!! }
        correction("correct",{ vm.editTransaction(saved,saved.copy(amount=350.0)) }) { dao.getTransactionById(saved.id)?.amount == 350.0 }
        verify("delete","Entry deleted",{ vm.deleteTransaction(db { dao.getTransactionById(saved.id)!! }) }) { dao.getTransactionById(saved.id) == null }
        correction("restore-single",{ vm.bookRepairDelegate.preview("Restore entry") { previewSingleRestore(saved) } }) {
            dao.getTransactionById(saved.id)?.amount==saved.amount
        }
        val reconcile=db { dao.getAccountById("demo-cash")!! }
        val checkRow=StatementCheck(day,reconcile.balance,"Cash count")
        verify("statement-check","Statement check saved",{ vm.reconcile(reconcile,checkRow,done) }) {
            UserPreferences.statementCheck(app,reconcile).first()==checkRow
        }
        val label="demo-liquidity"
        verify("availability","Availability saved",{ vm.setAvailability(label,"Locked",done) }) {
            app.getSharedPreferences("liquidity_review",0).getString(label,null)=="Locked"
        }
        verify("source-review","Source checked",{ vm.checkSource("sample-in",true,done) }) {
            app.getSharedPreferences("receipt_review",0).getBoolean("sample-in",false)
        }
        verify("source-reopen","Returned to review",{ vm.checkSource("sample-in",false,done) }) {
            !app.getSharedPreferences("receipt_review",0).contains("sample-in")
        }
        val cashRow=db { dao.getAccountById("demo-cash")!! }
        correction("adjust-balance",{ vm.quickEditBalance(cashRow.name,cashRow.balance+12,cashRow.balance,cashRow.id) }) {
            dao.getAccountById(cashRow.id)?.balance==cashRow.balance+12
        }
        val account = Account("qa-acc","Test account","Bank",0.0)
        verify("account","Account added",{ vm.saveAccountFromDialog(null,account) }) { dao.getAccountById(account.id)!=null }
        val old = db { dao.getAccountById(account.id)!! }
        val updated = old.copy(notes="Edited")
        verify("account-edit","Account updated",{ vm.saveAccountFromDialog(old,updated) }) { dao.getAccountById(account.id)?.notes == "Edited" }
        verify("account-close","Account closed",{ vm.saveAndCloseAccountFromDialog(updated,updated) }) { dao.getAccountById(account.id)?.notes?.contains("closed-account")==true }
        verify("account-delete","Account deleted",{ vm.deleteUnusedAccount(updated) }) { dao.getAccountById(account.id)==null }
        verify("project","Project saved",{ vm.createProject(Project("qa-demo","Extra ledger")) }) { dao.getProjectById("qa-demo")!=null }
        verify("project-delete","Project deleted",{ vm.deleteProject(db { dao.getProjectById("qa-demo")!! }) }) { dao.getProjectById("qa-demo")==null }
        lending()
        assets()
        planning()
        guided()
        ui.mainClock.autoAdvance = true
        Log.i("FynloCheck","Completed $passed cases, failures $failures")
        check(failures.isEmpty()) { failures.toString() }
    }

    private fun lending() {
        val loan = Borrower("qa-loan","Demo customer",amount=6200.0,rate=2.0,date=prior,due=day)
        val debt = Debt("qa-debt","Demo lender",amount=8400.0,rate=2.0,date=prior,due=day)
        fun borrower() = db { dao.getBorrowerById(loan.id)!! }
        fun payable() = db { dao.getDebtById(debt.id)!! }
        verify("lend","Loan added",{ vm.addBorrowerWithSource(loan,bank,done) }) { dao.getBorrowerById(loan.id)?.amount==6200.0 }
        verify("borrow","Debt added",{ vm.addDebtWithDestination(debt,bank,done) }) { dao.getDebtById(debt.id)?.amount==8400.0 }
        verify("loan-edit","Loan updated",{ vm.updateBorrowerWithSource(borrower().copy(notes="Updated"),bank,done) }) { dao.getBorrowerById(loan.id)?.notes=="Updated" }
        verify("debt-edit","Debt updated",{ vm.updateDebtWithDestination(payable().copy(notes="Edited"),bank,done) }) { dao.getDebtById(debt.id)?.notes=="Edited" }
        verify("loan-waiver","Interest waived",{ vm.waiveBorrowerInterest(borrower(),1.0,"Sample waiver") }) { dao.getBorrowerById(loan.id)!!.interestWaived>0 }
        verify("debt-waiver","Interest waived",{ vm.waiveDebtInterest(payable(),1.0,"Sample waiver") }) { dao.getDebtById(debt.id)!!.interestWaived>0 }
        verify("waiver-check","Waiver verified. Balances unchanged.",{ vm.verifyWaiver(WaiverReview.of(borrower())!!) }) { dao.getAllAuditEventsOnce().any { it.action==WaiverReview.ACTION } }
        val agreement=borrower()
        correction("renewal",{ vm.bookRepairDelegate.preview("Record renewal") {
            previewLoanReview(agreement,day,null,"Sample renewal")
        } }) { dao.getAllAuditEventsOnce().any { it.entityId==agreement.id && it.action=="RENEWAL" } }
        val parts = listOf("interest" to (0.0 to 2.0),"principal" to (100.0 to 0.0),"both" to (50.0 to 2.0))
        for ((part,pair) in parts) {
            val (p,i) = pair
            val type = if (p==0.0) "Interest Only" else if (i==0.0) "Principal Only" else "Both"
            val receipt = Payment("paid-"+part,loan.id,loan.name,day,type,p+i,principal=p,interest=i)
            val repay = DebtPayment("repaid-"+part,debt.id,debt.name,day,type,p+i,principal=p,interest=i)
            verify("collect-"+part,"Payment recorded",{ vm.collectLoanPayment(receipt,bank,done) }) { dao.getPaymentById(receipt.id)?.amount==p+i }
            verify("debt-"+part,"Repayment recorded",{ vm.payDebt(repay,bank,done) }) { dao.getDebtPaymentById(repay.id)?.amount==p+i }
        }
        verify("period","Collection period saved",{ vm.setCollectionStart(borrower(),day) }) { vm.collectionStarts.value.isNotEmpty() || db { UserPreferences.collectionStarts(app).first().isNotEmpty() } }
        val report = vm.ledgerAccountabilityReport
        val reminder = db { kotlinx.coroutines.withTimeoutOrNull(5000) { report.first { it.reminders.isNotEmpty() }.reminders.first() } }
        if (reminder!=null) {
            val next = LocalDate.now().plusDays(7)
            verify("reminder","Reminder saved",{ vm.setReminder(reminder,next.toString()) }) {
                kotlinx.coroutines.withTimeoutOrNull(2500) { report.first { r -> r.reminders.any { it.key==reminder.key && it.snoozedUntil==next } } } != null
            }
            val changed = report.value.reminders.firstOrNull { it.key==reminder.key }
            if (changed!=null) verify("reminder-clear","Reminder cleared",{ vm.setReminder(changed,null) }) {
                kotlinx.coroutines.withTimeoutOrNull(2500) { report.first { r -> r.reminders.any { it.key==changed.key && it.snoozedUntil==null } } } != null
            }
        } else failures.add("missing reminder")
        val one=Payment("qa-one",loan.id,loan.name,day,"Principal Only",10.0,principal=10.0)
        val two=Payment("qa-two","demo-loan","Sample borrower",day,"Principal Only",20.0,principal=20.0)
        correction("split-receipt",{ vm.bookRepairDelegate.preview("Split payment") {
            previewSplitReceipt(one,two,bank,30.0)
        } }) { dao.getPaymentById(one.id)?.amount==10.0 && dao.getPaymentById(two.id)?.amount==20.0 }
        for (mode in SettlementMode.values()) {
            val original=payable()
            correction("settle-"+mode.name,{ vm.bookRepairDelegate.preview(mode.label) {
                previewSettlement(original,mode,1.0,day,"Demo payer",mode==SettlementMode.WAIVER,mode==SettlementMode.OTHER_LEDGER)
            } }) { dao.getDebtById(original.id)!!.notes.contains(mode.label) }
        }
        verify("default","Loan status updated",{ vm.markBorrowerDefaulted(borrower()) }) { dao.getBorrowerById(loan.id)!!.status=="Defaulted" }
        verify("restore","Loan restored",{ vm.restoreBorrowerToActive(borrower()) }) { dao.getBorrowerById(loan.id)!!.status!="Defaulted" }
        verify("writeoff","Loan written off",{ vm.writeOffBorrower(borrower()) }) { dao.getBorrowerById(loan.id)!!.status.contains("Written",true) }
        verify("loan-delete","Loan deleted",{ vm.deleteBorrower(borrower()) }) { dao.getBorrowerById(loan.id)==null }
        verify("debt-delete","Debt deleted",{ vm.deleteDebt(payable()) }) { dao.getDebtById(debt.id)==null }
    }

    private fun assets() {
        val lot = Investment("qa-lot","Sample gold","Gold",invested=1000.0,currentVal=1000.0,date=prior)
        fun current(id: String=lot.id) = db { dao.getInvestmentById(id)!! }
        verify("asset","Investment added",{ vm.addInvestmentFundedByAccount(lot,bank,"demo-bank",done) }) { dao.getInvestmentById(lot.id)?.invested==1000.0 }
        verify("asset-edit","Investment updated",{ vm.updateInvestmentFundedByAccount(current().copy(notes="Updated"),bank,"demo-bank",done) }) { dao.getInvestmentById(lot.id)?.notes=="Updated" }
        verify("value","Valuation saved",{ vm.updateInvestmentValue(current(),1070.0) }) { dao.getInvestmentById(lot.id)?.currentVal==1070.0 }
        val v=InvestmentValuation("qa-val",lot.id,day,1080.0)
        verify("valuation","Valuation saved",{ vm.addValuation(v,done) }) { dao.getAllValuationsOnce().any { it.value==1080.0 && it.investmentId==lot.id } }
        verify("withdraw","Withdrawal recorded",{ vm.withdrawFromInvestment(current(),80.0,cash,"demo-cash") }) { dao.getInvestmentById(lot.id)!!.withdrawn>=80.0 }
        val account = db { dao.getAccountById("demo-bank")!! }
        val hand = db { dao.getAccountById("demo-cash")!! }
        correction("funding-split",{ vm.bookRepairDelegate.preview("Multiple sources") {
            previewGroup("Two sources","Gold","personal",listOf(FundingLine(day,100.0,account),FundingLine(day,200.0,hand)))
        } }) { dao.getAllInvestments().first().count { it.name=="Two sources" }==2 }
        val routeDebt = db { dao.getDebtById("demo-debt")!! }
        val loanPayment = DebtPayment("route-pay",routeDebt.id,routeDebt.name,day,"Principal Only",80.0,principal=80.0)
        verify("repayment-to-link","Repayment recorded",{ vm.payDebt(loanPayment,cash,done) }) { dao.getDebtPaymentById(loanPayment.id)!=null }
        val routeLot=current()
        val routeEntries=db { dao.getAllTransactionsList() }
        correction("link-repayment",{ vm.bookRepairDelegate.preview("Link repayment") {
            previewRoute(routeLot,routeEntries.first { it.isReturnFor(routeLot) },
                routeEntries.first { it.ref==routeDebt.id && it.isRepaymentFor("personal") },null,false)
        } }) { dao.getAllTransactionsList().any { it.route()!=null } }
        val linked=Transaction("qa-link",day,"Income",25.0,toAcct=bank,toAcctId="demo-bank",category="Other Income",desc="Test return")
        verify("link-income","Income recorded",{ vm.addTransaction(linked) }) { dao.getTransactionById(linked.id)!=null }
        val linkReceipt=db { dao.getTransactionById(linked.id)!! }
        val linkBefore=current()
        val beforeBalance=db { dao.getAccountById("demo-bank")!! }
        correction("link-return",{ vm.bookRepairDelegate.preview("Link return") {
            previewWithdrawal(linkBefore,linked.amount,beforeBalance,day,false,"",linkReceipt)
        } }) { dao.getTransactionById(linked.id)?.ref==lot.id && dao.getAccountById(beforeBalance.id)?.balance==beforeBalance.balance }
        val active=current()
        correction("withdraw-all",{ vm.bookRepairDelegate.preview("Withdraw") {
            previewWithdrawal(active,active.currentVal,account,day,false,"",null)
        } }) { dao.getInvestmentById(active.id)?.currentVal==0.0 }
        val empty = current()
        correction("archive",{ vm.bookRepairDelegate.preview("Close holding") {
            previewArchive(empty)
        } }) { dao.getInvestmentById(empty.id)?.archived==true }
        val business=lot.copy(id="qa-business",type="Business",name="Test business",currentVal=1200.0,date=day)
        verify("business-capital","Investment added",{ vm.addInvestmentFundedByAccount(business,bank,account.id,done) }) {
            dao.getInvestmentById(business.id)!=null
        }
        val businessBefore=current(business.id)
        correction("capital-return",{ vm.bookRepairDelegate.preview("Capital only") {
            previewWithdrawal(businessBefore,1000.0,account,day,true,"Test proof",null)
        } }) { dao.getInvestmentById(business.id)?.withdrawn==1000.0 }
        val remainder=current(business.id)
        correction("business-profit",{ vm.bookRepairDelegate.preview("Move profit") {
            previewBusinessProfit(listOf(remainder),"Demo business earnings")
        } }) { dao.getAllAccountsList().any { it.name=="Demo business earnings" && it.balance==200.0 } }
        val small=lot.copy(id="qa-small",name="Small fund",date=day)
        verify("asset-source","Investment added",{ vm.addInvestmentWithSource(small,bank,done) }) { dao.getInvestmentById(small.id)!=null }
        verify("asset-reverse","Investment removed",{ vm.deleteInvestmentAndReverseAccount(current(small.id)) }) { dao.getInvestmentById(small.id)==null }
        val financed=lot.copy(id="qa-fin",name="Financed",date=day)
        val loan=Debt("qa-bank","Test bank",amount=1000.0,rate=0.0,date=day)
        verify("asset-new-loan","Investment added",{ vm.addInvestmentFundedByNewLoan(financed,loan,done) }) { dao.getInvestmentById(financed.id)!=null && dao.getDebtById(loan.id)!=null }
        verify("asset-loan-delete","Investment and linked loan deleted",{ vm.deleteInvestmentAndLinkedLoan(current(financed.id)) }) { dao.getInvestmentById(financed.id)==null && dao.getDebtById(loan.id)==null }
        val existing=lot.copy(id="qa-funded",name="Funded",date=day)
        val debt=db { dao.getDebtById("demo-debt")!! }
        verify("asset-existing-debt","Investment added",{ vm.addInvestmentFundedByExistingDebt(existing,debt,done) }) { dao.getInvestmentById(existing.id)?.linkedDebtId==debt.id }
        verify("funding-edit","Investment updated",{ vm.updateInvestmentFundedByExistingDebt(current(existing.id).copy(notes="Revised"),debt,done) }) { dao.getInvestmentById(existing.id)?.notes=="Revised" }
        val settled=lot.copy(id="qa-paid",name="Existing asset",date=day)
        verify("asset-linked","Investment added",{ vm.executeLinkedInvestment(settled,"Already Settled","") }) { dao.getInvestmentById(settled.id)!=null }
        verify("asset-delete","Investment deleted",{ vm.deleteInvestment(current(settled.id)) }) { dao.getInvestmentById(settled.id)==null }
    }

    private fun planning() {
        val person = Person("qa-person","Sample contact")
        verify("person","Contact saved",{ vm.addPerson(person,done) }) { dao.getAllPeople().first().any { it.id==person.id } }
        verify("person-edit","Contact updated",{ vm.updatePerson(person.copy(notes="Test"),done) }) { dao.getAllPeople().first().any { it.id==person.id && it.notes=="Test" } }
        verify("person-delete","Contact deleted",{ vm.deletePerson(person) }) { dao.getAllPeople().first().none { it.id==person.id } }
        val budget=Budget("Food",1600.0)
        verify("budget","Budget saved",{ vm.addBudget(budget,done) }) { dao.getAllBudgets().first().any { it.limitAmount==1600.0 } }
        verify("budget-edit","Budget saved",{ vm.addBudget(budget.copy(limitAmount=1800.0),done) }) { dao.getAllBudgets().first().any { it.limitAmount==1800.0 } }
        verify("budget-delete","Budget deleted",{ vm.deleteBudget(budget) }) { dao.getAllBudgets().first().none { it.category=="Food" } }
        val goal=Goal("qa-goal","Test trip",12000.0)
        verify("goal","Goal saved",{ vm.addGoal(goal,done) }) { dao.getAllGoals().first().any { it.id==goal.id } }
        verify("goal-edit","Goal saved",{ vm.addGoal(goal.copy(savedAmount=50.0),done) }) { dao.getAllGoals().first().any { it.id==goal.id && it.savedAmount==50.0 } }
        verify("goal-delete","Goal deleted",{ vm.deleteGoal(goal) }) { dao.getAllGoals().first().none { it.id==goal.id } }
        val recurring=RecurringTransaction(name="Sample subscription",amount=51.0,category="Bills",fromAcct=cash,fromAcctId="demo-cash",frequency="Daily")
        verify("recurring","Recurring entry saved",{ vm.addRecurringTransaction(recurring,done) }) { dao.getAllRecurringTransactionsOnce().any { it.id==recurring.id } }
        verify("recurring-edit","Recurring entry saved",{ vm.addRecurringTransaction(recurring.copy(amount=52.0),done) }) { dao.getAllRecurringTransactionsOnce().any { it.amount==52.0 } }
        verify("recurring-post","1 recurring entry posted",{ vm.triggerDueRecurring() }) { dao.getAllTransactionsList().any { it.amount==52.0 } }
        verify("recurring-delete","Recurring entry deleted",{ vm.deleteRecurringTransaction(recurring) }) { dao.getAllRecurringTransactionsOnce().none { it.id==recurring.id } }
        val sample = File(app.cacheDir,"sample.txt").apply { writeText("Sample proof") }
        verify("proof","Proof attached",{ vm.addProofAttachment("transaction","qa-in","sample.txt","text/plain",sample.toURI().toString()) }) { dao.getAllProofAttachments().first().any { it.ownerId=="qa-in" } }
        val proof=db { dao.getAllProofAttachments().first().first { it.ownerId=="qa-in" } }
        verify("proof-delete","Proof removed",{ vm.deleteProofAttachment(proof.id) }) { dao.getAllProofAttachments().first().none { it.id==proof.id } }
        val conflict=SyncConflict("qa-conflict","accounts","demo-bank","Sample change","{}","{}")
        db { dao.insertSyncConflict(conflict) }
        verify("conflict-review","Conflict marked as reviewed",{ vm.resolveSyncConflict(conflict.id,"Reviewed") }) {
            dao.getSyncConflictById(conflict.id)?.resolution=="Reviewed"
        }
        verify("duplicate-decision","Both entries kept",{ vm.keepBothPurchases("qa-pair") }) { "qa-pair" in vm.separatePurchases.value }
        val key="qa-review"
        val issue=LedgerIssue(LedgerIssueSeverity.INFO,"Sample item","Test review")
        verify("book-review","Review saved",{ vm.bookRepairDelegate.reviewIssue("personal",issue,key,"Confirmed","Demo check") }) {
            dao.getAllAuditEventsOnce().any { it.entityId == key }
        }
        val month = YearMonth.now().minusMonths(5).toString()
        verify("month-close","Month closed",{ vm.closeMonth(month,"Test") }) { dao.getClosedMonth("personal",month)!=null }
        verify("month-reopen","Month reopened",{ vm.reopenMonth(month,"Test") }) { dao.getClosedMonth("personal",month)==null }
    }

    private fun guided() {
        val flows = mapOf("Received" to "Income recorded","Spent" to "Expense saved","Moved" to "Transfer recorded","Lent" to "Loan added","Borrowed" to "Debt added")
        for ((kind,label) in flows) {
            val name="Guide "+kind
            val flow=FlowResult(kind,183.0,name,cash,bank,if(kind=="Received") "Salary" else "Food",day,name)
            verify("guided-"+kind,label,{ vm.executeFlow(flow) }) {
                when(kind) {
                    "Lent" -> dao.getAllBorrowers().first().any { it.name==name }
                    "Borrowed" -> dao.getAllDebts().first().any { it.name==name }
                    else -> dao.getAllTransactionsList().any { it.desc==name }
                }
            }
        }
        val owner = db { dao.getProjectById("personal")!! }
        val outside = Borrower("outside","Demo external",amount=51.0,rate=0.0,date=day)
        correction("outside-loan",{ vm.bookRepairDelegate.preview("Outside loan") {
            previewOutsideLoan(owner,outside)
        } }) { dao.getBorrowerById(outside.id)?.amount==51.0 }
        for (owned in listOf(false,true)) {
            val original=db { dao.getAccountById("demo-cash")!! }
            correction(if (owned) "own-funds" else "handover",{ vm.bookRepairDelegate.preview("Record handover") {
                previewHandover(original,day,5.0,"Sample funds",owned)
            } }) { dao.getAccountById(original.id)?.balance==original.balance+(if (owned) 5.0 else -5.0) }
        }
        val simpleLoan=Borrower("settle-loan","Sample payoff",amount=125.0,rate=0.0,date=day)
        verify("loan-for-settlement","Loan added",{ vm.addBorrowerWithSource(simpleLoan,cash,done) }) { dao.getBorrowerById(simpleLoan.id)!=null }
        val payment=Payment("qa-settle",simpleLoan.id,simpleLoan.name,day,"Full Settlement",125.0,principal=125.0)
        verify("collect-settlement","Payment recorded",{ vm.collectLoanPayment(payment,cash,done) }) { dao.getBorrowerById(simpleLoan.id)?.paidPrincipal==125.0 }
        val simpleDebt=Debt("settle-debt","Sample lender payoff",amount=93.0,rate=0.0,date=day)
        verify("debt-for-settlement","Debt added",{ vm.addDebtWithDestination(simpleDebt,cash,done) }) { dao.getDebtById(simpleDebt.id)!=null }
        val repayment=DebtPayment("qa-repay",simpleDebt.id,simpleDebt.name,day,"Full Settlement",93.0,principal=93.0)
        verify("debt-settlement","Repayment recorded",{ vm.payDebt(repayment,cash,done) }) { dao.getDebtById(simpleDebt.id)?.paidPrincipal==93.0 }
        val temp=Transaction("qa-undo",day,"Income",71.0,toAcct=bank,toAcctId="demo-bank",category="Salary",desc="Undo example")
        verify("direct","Income recorded",{ vm.addTransaction(temp) }) { dao.getTransactionById(temp.id)!=null }
        verify("undo","Last action undone",{ vm.undoLastMoneyAction() }) { dao.getTransactionById(temp.id)==null }
    }
}

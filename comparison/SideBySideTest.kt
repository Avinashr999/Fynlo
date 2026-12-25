package app.fynlo.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.*
import app.fynlo.data.model.Transaction
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import app.fynlo.logic.*
import app.fynlo.logic.InterestPolicy as P
import com.google.firebase.FirebaseApp
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Run the exact same cases against each pinned checkout. Only the quick amount call
// is resolved from that checkout's payment screen. No network identity or user data.
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=android.app.Application::class)
class SideBySideTest {
    private val file = File(requireNotNull(System.getenv("COMPARISON_OUT")))
    private fun put(group:String, scenario:String, metric:String, value:Any, unit:String="INR") {
        file.appendText(listOf(group,scenario,metric,unit,value).joinToString("\t")+"\n")
    }
    private val day = "2026-12-25"
    private val start = "2026-12-11"
    private val paid = "2026-12-22"
    private val b = Borrower("loan","Mira",amount=20000.0, rate=12.0,date=start)
    private val d = Debt("debt","Ravi",amount=12000.0, rate=12.0,date=start)
    private fun receipt(x:Double,code:String, date:String=paid) =
        Payment("r","loan","Mira",date,"Interest Only",x,interest=x,
            interestAllocationType=code,interestPeriodStartDate=if(code==P.OLD_PERIOD_INTEREST)"2026-11-01" else start,
            interestPeriodEndDate=if(code==P.OLD_PERIOD_INTEREST)"2026-11-30" else "")
    private fun repayment(x:Double,code:String, date:String=paid) =
        DebtPayment("p","debt","Ravi",date,"Interest Only",x,interest=x,
            interestAllocationType=code,interestPeriodStartDate=if(code==P.OLD_PERIOD_INTEREST)"2026-11-01" else start,
            interestPeriodEndDate=if(code==P.OLD_PERIOD_INTEREST)"2026-11-30" else "")
    private fun quick(x:Double): Double = CurrencyFormatter.AMOUNT_CALL(x).toDouble()
    private fun calculations() {
        val methods=listOf("Simple Interest","Reducing Balance","Compound Interest")
        for(method in methods) {
            val loan=b.copy(intType=method,date="2025-12-26")
            val debt=d.copy(intType=method,date="2025-12-26")
            val x=P.borrowerSnapshot(loan,emptyList(),day)
            val y=P.debtSnapshot(debt,emptyList(),day)
            put("Annual interest",method,"Loan interest",x.interestDue)
            put("Annual interest",method,"Debt interest",y.interestDue)
            val part=Payment("part","loan","Mira","2026-06-25","Principal Only",5000.0,principal=5000.0)
            val reduced=P.borrowerSnapshot(loan,listOf(part),day)
            put("Annual interest",method,"After 5,000 principal",reduced.interestDue)
            put("Annual interest",method,"Principal left",reduced.principalOutstanding)
        }
        for(freq in listOf("Quarterly","Yearly")){
            val loan=b.copy(date="2025-12-26",intType="Compound Interest",compoundFrequency=freq)
            put("Annual interest",freq,"Compound interest",P.borrowerSnapshot(loan,emptyList(),day).interestDue)
        }
        for((label,loan) in listOf("Interest-free" to b.copy(rate=0.0), "Waive 20" to b.copy(interestWaived=20.0),
             "Due 20 Dec, continue" to b.copy(due="2026-12-20"), "Due 20 Dec, stop" to b.copy(due="2026-12-20",stopInterestAfterDue=true),
             "Start corrected to 15 Dec" to b.copy(date="2026-12-15"),"One day" to b.copy(date=day))) {
            put("Dates and waivers",label,"Interest due",P.borrowerSnapshot(loan,emptyList(),day).interestDue)
        }
        val codes=listOf("Earlier" to P.OLD_PERIOD_INTEREST,"Current" to P.CURRENT_PERIOD_INTEREST,
            "Advance" to P.ADVANCE_INTEREST,"Extra" to P.EXTRA_INTEREST, "Unassigned" to P.UNKNOWN_REVIEW)
        for((label,code) in codes) {
            val loan=P.borrowerSnapshot(b,listOf(receipt(50.0,code)),day)
            val debt=P.debtSnapshot(d,listOf(repayment(240.0,code)),day)
            for((side,interest) in listOf("Loan" to loan.interestBreakdown,"Debt" to debt.interestBreakdown)){
                put("$side classification",label,"Interest due",interest.due)
                put("$side classification",label,"Advance credit",interest.paidAhead)
                put("$side classification",label,"Earlier interest",interest.oldPeriodInterest)
                put("$side classification",label,"Extra interest",interest.extraInterest)
                put("$side classification",label,"Unassigned",interest.unclearInterest)
            }
            put("Loan classification",label,"Total receivable",loan.totalReceivable)
            put("Debt classification",label,"Total payable",debt.totalPayable)
        }
        val parts=listOf(receipt(50.0,P.CURRENT_PERIOD_INTEREST),receipt(30.0,P.CURRENT_PERIOD_INTEREST,day).copy(id="r2"),
            receipt(81.0,P.OLD_PERIOD_INTEREST).copy(id="r3"),receipt(4.0,P.EXTRA_INTEREST).copy(id="r4"))
        put("Collections","Two partial receipts","Due",P.borrowerSnapshot(b,parts,day).interestDue)
        val collected=LoanCollections.calculate(b,parts,day,day)
        put("Collections","Two partial receipts","Lifetime",collected.lifetime)
        put("Collections","Two partial receipts","Today",collected.currentPeriod)
        put("Collections","240 advance","Next day credit",P.debtSnapshot(d,listOf(repayment(240.0,P.ADVANCE_INTEREST)),"2026-12-26").interestBreakdown.paidAhead)
        for((who,base) in listOf("Loan" to P.borrowerSnapshot(b,emptyList(),day).interestDue,"Debt" to P.debtSnapshot(d,emptyList(),day).interestDue)){
            val q=quick(base)
            put("Quick amounts",who,"Exact due",base)
            put("Quick amounts",who,"Interest suggested",q)
            put("Quick amounts",who,"Full amount suggested",quick((if(who=="Loan")20000 else 12000)+base))
            val applied=if(who=="Loan")P.borrowerSnapshot(b,listOf(receipt(q,P.CURRENT_PERIOD_INTEREST,day)),day).interestBreakdown
                else P.debtSnapshot(d,listOf(repayment(q,P.CURRENT_PERIOD_INTEREST,day)),day).interestBreakdown
            put("Quick amounts",who,"If accepted, due",applied.due)
            put("Quick amounts",who,"If accepted, credit",applied.paidAhead)
        }
        for(x in listOf(0.0,0.01,0.02,1.0)) {
            val tag="Amount "+x
            put("Small payments",tag,"Flag for review",P.isUnclearInterestPayment(P.UNKNOWN_REVIEW,x),"text")
            put("Small payments",tag,"Loan due",P.borrowerSnapshot(b,listOf(receipt(x,P.CURRENT_PERIOD_INTEREST,day)),day).interestDue)
            put("Small payments",tag,"Debt due",P.debtSnapshot(d,listOf(repayment(x,P.CURRENT_PERIOD_INTEREST,day)),day).interestDue)
            if(x>0) {
                val old=receipt(x,P.OLD_PERIOD_INTEREST).copy(interestPeriodStartDate=start,interestPeriodEndDate=paid)
                val oldDebt=repayment(x,P.OLD_PERIOD_INTEREST).copy(interestPeriodStartDate=start,interestPeriodEndDate=paid)
                put("Settled through 22 Dec",tag,"Loan due",P.borrowerSnapshot(b,listOf(old),day).interestDue)
                put("Settled through 22 Dec",tag,"Debt due",P.debtSnapshot(d,listOf(oldDebt),day).interestDue)
            }
        }
        for(value in listOf(50000L,2009800L,2009863L,2010200L)){
            val a=P.previewBorrowerPaymentPaise(b,value,day,emptyList())
            val label="Pay "+(value/100.0)
            put("Automatic split",label,"Principal",a.towardPrincipal/100.0)
            put("Automatic split",label,"Interest",a.towardInterest/100.0)
            put("Automatic split",label,"Rounding",a.roundingPaise/100.0)
            put("Automatic split",label,"Penalty",a.penaltyPaise/100.0)
            put("Automatic split",label,"Closed",a.closesLoan,"text")
        }
    }
    private fun additional() {
        for (actualSpent in listOf(7999.0,8000.0,10001.0)) {
            val daysPassed=25
            val daysRemaining=6
            val budget=Budget("Food",10000.0,alertThresholdPct=80)
            // BUDGET_VALUES
            val label="Spent "+actualSpent.toInt()
            put("Budget",label,"Progress",pct,"pct")
            put("Budget",label,"Remaining",remaining)
            put("Budget",label,"Limit warning",isNearLimit,"text")
            put("Budget",label,"Exceeded",isExceeded,"text")
            put("Budget",label,"Daily budget",dailyBudget)
            put("Budget",label,"Daily spend",dailySpent)
            put("Budget",label,"Month projection",projectedEnd)
        }
        for (saved in listOf(0.0,6250.0,10000.0,10500.0)) {
            val goal=Goal("one","Holiday",10000.0,saved)
            // GOAL_VALUES
            val label="Saved "+saved.toInt()
            put("Goals",label,"Progress",pct,"pct")
            put("Goals",label,"Complete",isComplete,"text")
        }
        val lot=Investment("one","Sample","Business",invested=10000.0,currentVal=13000.0,date=start,linkedDebtId="debt",sourceType="existing_debt")
        val cost=Transaction("test",paid,"Expense",200.0,fromAcct="Cash",category="Fuel",ref="one")
        val business=businessTotals(listOf(lot),listOf(d),listOf(repayment(240.0,P.ADVANCE_INTEREST)),listOf(cost),day)
        put("Business","Debt funding","Gross gain",business.gain)
        put("Business","Debt funding","Interest allocated",business.paidInterest)
        put("Business","Debt funding","Costs",business.expenses)
        put("Business","Debt funding","Net gain",business.net)
        for (end in listOf("2026-11-30","2026-12-15","2026-12-22")){
            val old=receipt(0.01,P.OLD_PERIOD_INTEREST).copy(interestPeriodEndDate=end)
            val re=repayment(0.01,P.OLD_PERIOD_INTEREST).copy(interestPeriodEndDate=end)
            put("One-paise cutoff",end,"Loan start",P.borrowerCurrentInterestStartDate(b,listOf(old)),"text")
            put("One-paise cutoff",end,"Debt start",P.debtCurrentInterestStartDate(d,listOf(re)),"text")
            put("One-paise cutoff",end,"Loan due",P.borrowerSnapshot(b,listOf(old),day).interestDue)
            put("One-paise cutoff",end,"Debt due",P.debtSnapshot(d,listOf(re),day).interestDue)
        }
        for (p in listOf(50000L,1205900L,1205917L,1206200L)){
            val a=P.previewDebtPaymentPaise(d,p,day,emptyList())
            val label="Pay "+(p/100.0)
            put("Debt split",label,"Principal",a.towardPrincipal/100.0)
            put("Debt split",label,"Interest",a.towardInterest/100.0)
            put("Debt split",label,"Rounding",a.roundingPaise/100.0)
            put("Debt split",label,"Penalty",a.penaltyPaise/100.0)
            put("Debt split",label,"Closed",a.closesLoan,"text")
        }
        for (freq in listOf("Daily","Weekly","Monthly","Yearly")){
            val r=RecurringTransaction(id="active",frequency=freq,dayOfMonth=25,lastRun="2026-11-25",amount=150.0)
            put("Recurring 150",freq,"Due",RecurringSchedule.due(r,LocalDate.parse(day)),"text")
        }
    }
    private fun tools(){
        for(emi in listOf(29999.0,30000.0,39999.0,40000.0,54999.0,55000.0,70000.0)){
            val a=EmiAffordability.assess(emi,100000.0)
            val label="EMI "+emi.toInt()
            put("Risk",label,"Burden",a.burdenPct,"pct")
            put("Risk",label,"Verdict",a.label,"text")
        }
        put("Risk","No income","Verdict",EmiAffordability.assess(5000.0,0.0).verdict.name,"text")
        for(term in listOf(12,60,180)){
            val label="$term months"
            val a=EmiPrepaymentSimulator.baseline(500000.0,10.0,term)
            put("EMI",label,"Monthly payment",a.first)
            put("EMI",label,"Total interest",a.second)
            val v=EmiPrepaymentSimulator.simulate(500000.0,10.0,term,EmiPrepaymentSimulator.Mode.MonthlyExtra(2000.0))
            put("EMI",label,"Interest saved",v.interestSaved)
            put("EMI",label,"Months saved",v.monthsSaved,"count")
        }
        for(strategy in DebtPayoffPlanner.Strategy.values()){
            val r=DebtPayoffPlanner.plan(listOf(DebtPayoffPlanner.DebtInput("1","First",30000.0,9.0),
                DebtPayoffPlanner.DebtInput("2","Second",65000.0,18.0)),5000.0,strategy)
            put("Payoff",strategy.name,"Months",r.totalMonths,"count")
            put("Payoff",strategy.name,"Interest paid",r.totalInterestPaid)
        }
        put("Returns","10,000 to 12,000","CAGR",CagrCalculator.calc(10000.0,12000.0,"2025-12-25",LocalDate.parse(day))*100,"pct")
        put("Returns","10,000 to 12,000","XIRR",XirrCalculator.calc(listOf(XirrCalculator.Cashflow(-10000.0,"2025-12-25"),XirrCalculator.Cashflow(12000.0,day)))*100,"pct")
        for (freq in listOf("Daily","Weekly","Monthly","Yearly")){
            val r=RecurringTransaction(id="r",frequency=freq,dayOfMonth=25,lastRun="2026-11-25")
            put("Schedules",freq,"Next date",RecurringSchedule.next(r,LocalDate.parse(day)),"text")
            put("Schedules",freq,"Due",RecurringSchedule.due(r,LocalDate.parse(day)),"text")
        }
        val columns=BankStatementImport.ColumnMap(0,1,2,3)
        val data=listOf(listOf("2026-12-22","Taxi","-85.25","Transport"),listOf("2026-12-23","Pay","1700","Salary"),listOf("bad","Bad row","50","Other"))
        val imported=BankStatementImport.mapRows(data,columns,"Bank",hasHeader=false)
        val rows=imported.filterIsInstance<BankStatementImport.RowResult.Ok>().map{it.transaction}
        put("CSV","Three rows","Accepted",rows.size,"count")
        put("CSV","Three rows","Skipped",imported.size-rows.size,"count")
        put("CSV","Three rows","Income",rows.filter{it.type.equals("income",true)}.sumOf{it.amount})
        put("CSV","Three rows","Expense",rows.filter{it.type.equals("expense",true)}.sumOf{it.amount})
        put("CSV","Same file again","Duplicates",BankStatementImport.mapRows(data,columns,"Bank",existingTransactions=rows,hasHeader=false)
            .filterIsInstance<BankStatementImport.RowResult.Ok>().count{it.isDuplicate},"count")
    }
    private suspend fun ledger(repo:FinanceRepository){
        val dao=repo.dao
        dao.insertAccount(Account("cash","Cash","Cash",0.0))
        dao.insertAccount(Account("bank","Bank","Bank",0.0))
        suspend fun state(title:String,detail:Boolean=false) {
            val a=dao.getAllAccountsList()
            val v=dao.getSnapshotInvestments()
            val loans=dao.getSnapshotBorrowers()
            val debts=dao.getSnapshotDebts()
            val tx=dao.getAllTransactionsList()
            val p=dao.getSnapshotPayments()
            val q=dao.getSnapshotDebtPayments()
            val n=NetWorthTotals.calculate(a,v,loans,debts,p,q,day)
            val profit=ProfitTotals.calculate(tx,v,p,q)
            val flow=MoneyFlowReport.build(tx,a,loans,debts,p,q)
            for(x in a)put("Running ledger",title,x.name,x.balance)
            put("Running ledger",title,"Net worth",n.netWorth)
            put("Running ledger",title,"Profit",profit.netProfit)
            put("Running ledger",title,"Net cash flow",flow.net)
            if(detail){
                put("Balance sheet",title,"Cash and bank",n.totalCash)
                put("Balance sheet",title,"Investments",n.totalInvestments)
                put("Balance sheet",title,"Receivables",n.totalReceivables)
                put("Balance sheet",title,"Assets",n.totalAssets)
                put("Balance sheet",title,"Debt principal",n.totalDebtPrincipal)
                put("Balance sheet",title,"Debt interest",n.totalDebtInterest)
                put("Income and costs",title,"Operating income",profit.otherIncome)
                put("Income and costs",title,"Expenses",profit.expenses)
                put("Income and costs",title,"Interest income",profit.interestIncome)
                put("Income and costs",title,"Interest expense",profit.interestExpense)
                put("Income and costs",title,"Investment gain",profit.investmentGain)
                put("Income and costs",title,"Cash in",flow.totalIn)
                put("Income and costs",title,"Cash out",flow.totalOut)
                put("Income and costs",title,"Unlinked flows",flow.unlinked.size,"count")
            }
        }
        repo.insertTransaction(Transaction("inc",start,"Income",150000.0,toAcct="Bank",toAcctId="bank",category="Salary"))
        state("Income 150,000")
        repo.insertTransaction(Transaction("move",start,"Transfer",25000.0,fromAcct="Bank",fromAcctId="bank",toAcct="Cash",toAcctId="cash",category="Account Transfer"))
        state("Transfer 25,000",true)
        val spend=Transaction("expense",start,"Expense",1250.75,fromAcct="Cash",fromAcctId="cash",category="Food")
        repo.insertTransaction(spend)
        state("Spend 1,250.75")
        val original=dao.getTransactionById("expense")!!
        repo.editTransaction(original,original.copy(amount=1100.25))
        state("Edit to 1,100.25")
        repo.deleteTransaction(dao.getTransactionById("expense")!!)
        state("Delete expense")
        repo.insertTransaction(spend.copy(id="expense2",amount=1100.25))
        state("Spend 1,100.25")
        repo.insertBorrowerWithSource(b,"Bank")
        state("Lend 20,000")
        repo.insertDebtWithDestination(d,"Bank")
        state("Borrow 12,000")
        repo.insertPaymentWithDest(receipt(50.0,P.CURRENT_PERIOD_INTEREST),"Cash")
        state("Collect 50")
        repo.insertDebtPaymentWithSource(repayment(240.0,P.ADVANCE_INTEREST),"Bank")
        state("Repay 240",true)
        val holding=Investment("fund","Index","Mutual Funds",invested=10000.0,currentVal=10000.0,date=paid)
        repo.insertInvestmentFundedByAccount(holding,"Bank",accountId="bank")
        state("Invest 10,000")
        repo.updateInvestmentValue(dao.getInvestmentById("fund")!!,12000.0)
        state("Value at 12,000")
        repo.withdrawFromInvestment(dao.getInvestmentById("fund")!!,600.0,"Bank","bank")
        state("Withdraw 600",true)
        val cash=dao.getAccountById("cash")!!
        val cmp=compareStatement(cash,dao.getAllTransactionsList(),StatementCheck(day,24000.0,"Manual"))
        put("Reconciliation","Cash count 24,000","Book balance",cmp.book)
        put("Reconciliation","Cash count 24,000","Difference",cmp.difference)
        val snap=repo.captureNetWorthSnapshot("personal",day)
        put("History","Personal","Net worth",snap.netWorth)
        dao.insertAccount(Account("two","Second","Cash",5000.0,projectId="example"))
        val second=runCatching{repo.captureNetWorthSnapshot("example",day)}
        if(second.isFailure)check(second.exceptionOrNull()!!.message.orEmpty().contains("another ledger"))
        put("History","Second ledger","Same date saved",second.isSuccess,"text")
        put("History","Both ledgers","Snapshots",dao.getAllNetWorthSnapshotsList().size,"count")
    }
    @Test fun compareIdenticalData() {
        file.writeText("area\tcase\tmetric\tunit\tvalue\n")
        calculations()
        tools()
        additional()
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        runCatching { FirebaseApp.getInstance() }.getOrElse { FirebaseApp.initializeApp(ctx) }
        val db=Room.inMemoryDatabaseBuilder(ctx,FynloDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo=FinanceRepository(db.dao(),db,FirestoreRepository(""),SyncManager("",db.dao()))
            runBlocking { ledger(repo) }
        } finally { db.close() }
    }
}

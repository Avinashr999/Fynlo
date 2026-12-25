package app.fynlo.qa

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fynlo.FynloApplication
import app.fynlo.data.UserPreferences
import app.fynlo.data.model.*
import app.fynlo.data.model.Transaction
import app.fynlo.logic.InterestPolicy
import com.google.firebase.FirebaseApp
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

// Injected into the test APK only on the throwaway, network-blocked upgrade emulator.
@RunWith(AndroidJUnit4::class)
class InstallUpgradeTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FynloApplication
    private val sql get() = app.database.openHelper.writableDatabase
    private val dao get() = app.dao
    private val proof get() = File(app.filesDir, "fixture-proof.txt")
    private val baseline get() = File(app.filesDir, "baseline-rows.txt")
    private val amount = "Upgrade fixture • ₹50,000.20"
    private fun note(s:String) { Log.i("FynloUpgradeQA", s) }
    private fun guard(schema:Int) {
        check(Build.HARDWARE in listOf("ranchu","goldfish"))
        check(app.packageName=="app.fynlo")
        check((app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork==null)
        check(app.authManager.userId.isEmpty())
        check(FirebaseApp.getInstance().options.projectId=="com-example-cashmemo-37d57")
        check(sql.version==schema)
        check(sql.query("PRAGMA integrity_check").use { it.moveToFirst() && it.getString(0)=="ok" })
        check(sql.query("PRAGMA foreign_key_check").use { !it.moveToFirst() })
        note("Schema $schema, Firebase project verified, no network, no sign-in, SQLite integrity OK")
    }

    @Test fun seed() = runBlocking {
        guard(34)
        check(!baseline.exists() && dao.getAllTransactionsList().isEmpty() && dao.getAllAccountsList().isEmpty())
        UserPreferences.setDefaultCurrency(app,"INR")
        UserPreferences.setLocalGuest(app,true)
        UserPreferences.setDarkMode(app,"light")
        UserPreferences.setSetupDone(app,true)
        UserPreferences.setOnboardingDone(app,true)
        UserPreferences.setNotificationsEnabled(app,false)
        val d = LocalDate.now()
        val day=d.minusDays(1).toString()
        val start=d.minusDays(15).toString()
        val now=System.currentTimeMillis()
        val repo=app.repository
        repo.insertProject(Project("personal","Personal",icon="person",createdAt=start,updatedAt=now))
        repo.insertProject(Project("work","Business",createdAt=start,updatedAt=now))
        repo.upsertAccount(Account("cash","Cash","Cash",0.0,createdAt=now,updatedAt=now))
        repo.upsertAccount(Account("bank","Bank","Bank",0.0,createdAt=now,updatedAt=now))
        repo.upsertAccount(Account("office","Office","Cash",0.0,projectId="work",createdAt=now,updatedAt=now))
        repo.insertTransaction(Transaction("salary",start,"Income",150000.75,toAcct="Bank",toAcctId="bank",category="Salary",desc="Salary"))
        repo.insertTransaction(Transaction("transfer",start,"Transfer",60000.0,fromAcct="Bank",fromAcctId="bank",toAcct="Cash",toAcctId="cash",category="Transfer",desc="Transfer"))
        repo.insertTransaction(Transaction("bill",day,"Expense",50000.20,fromAcct="Cash",fromAcctId="cash",category="Food",desc="Invoice"))
        repo.insertTransaction(Transaction("work-start",start,"Income",10001.10,toAcct="Office",toAcctId="office",category="Other Income",projectId="work"))
        repo.insertBorrowerWithSource(Borrower("loan","Loan fixture",amount=20000.0,rate=12.0,date=start),"Bank")
        repo.insertDebtWithDestination(Debt("debt","Debt fixture",amount=12000.0,rate=12.0,date=start),"Bank")
        repo.insertPaymentWithDest(Payment("receive","loan","Loan fixture",day,"Interest Only",50.0,interest=50.0,
            interestPeriodStartDate=start,interestPeriodEndDate=day,interestAllocationType=InterestPolicy.CURRENT_PERIOD_INTEREST),"Bank")
        repo.insertDebtPaymentWithSource(DebtPayment("pay","debt","Debt fixture",day,"Interest Only",59.0,interest=59.0,
            interestPeriodStartDate=start,interestPeriodEndDate=day,interestAllocationType=InterestPolicy.CURRENT_PERIOD_INTEREST),"Bank")
        repo.insertInvestmentFundedByAccount(Investment("asset","Index fixture","Mutual Funds",invested=10000.0,currentVal=10000.0,date=start),"Bank",accountId="bank")
        dao.insertValuation(InvestmentValuation("val","asset",day,10000.0))
        dao.insertPerson(Person("friend","Test person"))
        dao.insertBudget(Budget("Food",61000.00))
        dao.insertGoal(Goal("goal","Test goal",20000.0,90.50))
        dao.insertRecurringTransaction(RecurringTransaction("rent","Test rent",amount=200.0,isActive=false))
        sql.execSQL("INSERT INTO flow_templates(id,name,eventType,category,fromAccount,toAccount,projectId,updatedAt,createdAt) VALUES('t','Test flow','Spent','Food','Cash','','personal',1,1)")
        dao.insertMonthlyClose(MonthlyClose("month",month="2024-01"))
        dao.insertDeletedRemoteDoc(DeletedRemoteDoc("transactions","deleted-item"))
        dao.insertAuditEvent(AuditEvent("audit",action="Add",entityType="expense",entityId="bill",title="Fixture audit"))
        dao.insertUndoAction(UndoAction("undo","Add","expense","bill","Test action",expiresAt=now+86400000L))
        dao.insertSyncConflict(SyncConflict("conflict","accounts","bank","Test","{}","{}",resolution="Resolved"))
        proof.writeText(amount)
        dao.insertProofAttachment(ProofAttachment("evidence","transaction","bill",proof.name,"text/plain",proof.toURI().toString()))
        dao.insertNetWorthSnapshot(NetWorthSnapshot("2024-06-11",1700.25,1800.25,100.0,"personal",1L,"RECOVERED","local-fixture","{}"))
        dao.insertNetWorthSnapshot(NetWorthSnapshot("2024-06-12",400.0,500.0,100.0,"work",2L))
        note("Fixture seeded through original app. Counts and amounts checked before and after update.")
    }

    private fun records():List<String> {
        val rows=mutableListOf<String>()
        val tables=mutableListOf<String>()
        sql.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name <> 'android_metadata' ORDER BY name").use {
            while (it.moveToNext()) tables.add(it.getString(0))
        }
        check(tables.size>=21)
        for (table in tables) {
            require(table.matches(Regex("[a-zA-Z0-9_]+")))
            sql.query("SELECT * FROM `$table`").use { c ->
                val names=c.columnNames.sorted()
                check(c.count>0) { "Unseeded table $table" }
                note("TABLE $table count="+c.count)
                while (c.moveToNext()) {
                    val row=names.joinToString("|") { name ->
                        val i=c.getColumnIndexOrThrow(name)
                        val v=when(c.getType(i)){
                            0 -> "null"
                            1 -> c.getLong(i).toString()
                            2 -> c.getDouble(i).toBits().toString()
                            3 -> c.getString(i)
                            else -> android.util.Base64.encodeToString(c.getBlob(i),2)
                        }
                        "$name:"+c.getType(i)+":"+android.util.Base64.encodeToString(v.toByteArray(),2)
                    }
                    rows.add(table+"|"+row)
                }
            }
        }
        note("Inventoried "+tables.size+" tables and "+rows.size+" rows")
        return rows.sorted()
    }

    private fun checkFiles() {
        check(proof.readText()==amount)
        check(UserPreferences.getLocalGuestSync(app) && UserPreferences.getOnboardingDoneSync(app) &&
              UserPreferences.getSetupDoneSync(app) && UserPreferences.getDarkModeSync(app)=="light")
        note("Attachment bytes, guest profile, setup, onboarding, theme preserved")
    }

    @Test fun captureOriginal() {
        guard(34)
        checkFiles()
        check(!baseline.exists())
        baseline.writeText(records().joinToString("\n"))
    }

    @Test fun compareAfterInstall() = runBlocking {
        guard(35)
        checkFiles()
        val expected=baseline.readLines()
        val actual=records()
        check(expected==actual) {
            "Changed tables: "+((expected-actual.toSet())+(actual-expected.toSet())).map { it.substringBefore('|') }.distinct()
        }
        note("Every field matches in all "+expected.size+" records before any new write")
        val old=dao.getAllNetWorthSnapshotsList().single { it.date=="2024-06-11" }
        dao.insertNetWorthSnapshot(NetWorthSnapshot(old.date,2200.0,2200.0,0.0,"work",3L))
        val two=dao.getAllNetWorthSnapshotsList().filter { it.date==old.date }
        check(old in two && two.size==2 && two.any{it.projectId=="work" && it.netWorth==2200.0})
        note("Second ledger saved for same day without overwriting first")
    }

    @Test fun verifyRestart() = runBlocking {
        guard(35)
        checkFiles()
        val expected=baseline.readLines()
        val current=records()
        val missing=expected-current.toSet()
        check(missing.isEmpty()) { "Records changed on restart: "+missing.map { it.substringBefore('|') }.distinct() }
        check(dao.getAllNetWorthSnapshotsList().count { it.date=="2024-06-11" }==2)
        note("Restart retained all original rows and the two independent same-day snapshots")
    }
}

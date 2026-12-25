package app.fynlo.qa

import android.content.Context
import app.fynlo.logic.EncryptedBackup
import app.fynlo.data.BackupRestorePreviewer
import app.fynlo.data.FinanceRepository
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlin.math.roundToLong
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
        check(FirebaseApp.getInstance().options.applicationId=="1:1016532477819:android:cf5158f47e54b208a43fde")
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

    private fun records(db:SupportSQLiteDatabase = sql, backup:Boolean=false):List<String> {
        val rows=mutableListOf<String>()
        val tables=mutableListOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name <> 'android_metadata' ORDER BY name").use {
            while (it.moveToNext()) tables.add(it.getString(0))
        }
        check(tables.size>=21)
        for (table in tables) {
            require(table.matches(Regex("[a-zA-Z0-9_]+")))
            db.query("SELECT * FROM `$table`").use { c ->
                val names=c.columnNames.sorted()
                check(backup || c.count>0) { "Unseeded table $table" }
                if (!backup) note("TABLE $table count="+c.count)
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
        if (!backup) note("Inventoried "+tables.size+" tables and "+rows.size+" rows")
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
        runBlocking { archive("original") }
        note("Original encrypted JSON exported on build 279")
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
    private val updated get() = File(app.filesDir, "on-287.txt")
    private val latest get() = File(app.filesDir, "on-288.txt")
    private val addedProof get() = File(app.filesDir, "proof-on-287.bin")
    private val proofBytes get() = ByteArray(513) { ((it * 37 + 5) % 256).toByte() }
    private val pass = "Synthetic-emulator-fixture-only"
    private fun code(expected:Int) {
        @Suppress("DEPRECATION")
        check(app.packageManager.getPackageInfo("app.fynlo",0).versionCode == expected)
    }
    private suspend fun archive(label:String) {
        val json = app.repository.getAllDataAsJson()
        check(BackupRestorePreviewer.preview(json).totalItems > 0)
        val bytes = EncryptedBackup.encrypt(json,pass)
        check(EncryptedBackup.isEncrypted(bytes))
        check(EncryptedBackup.decrypt(bytes,pass) == json)
        File(app.filesDir,"$label.fynloenc").writeBytes(bytes)
    }
    private fun compare(expected:List<String>, actual:List<String>, stage:String) {
        val changed = ((expected-actual.toSet())+(actual-expected.toSet())).map { it.substringBefore('|') }.distinct()
        check(expected == actual) { "$stage unexpected change in $changed" }
        note("MATCH $stage across 21 tables, all fields of ${actual.size} rows identical")
    }
    private suspend fun balance(id:String):Long = (requireNotNull(dao.getAccountById(id)).balance*100).roundToLong()
    private suspend fun amounts(stage:String, bank:Long, cash:Long, office:Long) {
        val got = listOf(balance("bank"),balance("cash"),balance("office"))
        note("BALANCES $stage in paise bank=${got[0]} cash=${got[1]} office=${got[2]}")
        check(got == listOf(bank,cash,office)) { "Unexpected balances $got" }
    }
    private suspend fun checkNew(extra:Boolean=false) {
        checkFiles()
        check(addedProof.readBytes().contentEquals(proofBytes))
        check(dao.getTransactionById("bill")?.notes == "Verified in build 287")
        check(dao.getTransactionById("new-pay")?.amount == 4321.09)
        check(dao.getAllTransactionsList().count{it.id=="new-pay"} == 1)
        check(dao.getTransactionById("new-food")?.amount == 234.56)
        check(dao.getTransactionById("new-move")?.amount == 250.25)
        check(dao.getTransactionById("new-office")?.projectId == "work")
        check(dao.getTransactionById("new-office")?.amount == 321.10)
        check(dao.getPaymentById("new-receipt")?.amount==0.01)
        check(dao.getDebtPaymentById("new-repayment")?.amount==300.0)
        check(dao.getTransactionById("temp") == null)
        val pair=dao.getAllNetWorthSnapshotsList().filter { it.date=="2024-06-11" }
        check(pair.size==2 && pair.any{it.projectId=="personal" && it.netWorth==1700.25}
            && pair.any{it.projectId=="work" && it.netWorth==2200.0})
        check((dao.getTransactionById("after-recovery")!=null)==extra)
        note("Verified old edit, income retry, edited expense, transfer, business expense, receipt, debt payment, deletion, proof files and independent ledgers")
    }

    @Test fun addAfterUpgrade() = runBlocking {
        guard(35)
        code(287)
        amounts("original",7199175,999980,1000110)
        val d=LocalDate.now().toString()
        val repo=app.repository
        val old=requireNotNull(dao.getTransactionById("bill"))
        repo.editTransaction(old,old.copy(notes="Verified in build 287"))
        val pay=Transaction("new-pay",d,"Income",4321.09,toAcct="Bank",toAcctId="bank",category="Salary",desc="December pay")
        repo.insertTransaction(pay)
        repo.insertTransaction(pay)
        val snack=Transaction("new-food",d,"Expense",123.45,fromAcct="Cash",fromAcctId="cash",category="Food",desc="Lunch")
        repo.insertTransaction(snack)
        val saved=requireNotNull(dao.getTransactionById(snack.id))
        repo.editTransaction(saved,saved.copy(amount=234.56))
        val total=balance("bank")+balance("cash")
        repo.insertTransaction(Transaction("new-move",d,"Transfer",250.25,fromAcct="Bank",fromAcctId="bank",toAcct="Cash",toAcctId="cash",category="Transfer",desc="ATM withdrawal"))
        check(total==balance("cash")+balance("bank"))
        repo.insertTransaction(Transaction("new-office",d,"Expense",321.10,fromAcct="Office",fromAcctId="office",category="Office",desc="Printing",projectId="work"))
        repo.insertTransaction(snack.copy(id="temp",desc="Cancelled",amount=17.71))
        repo.deleteTransaction(requireNotNull(dao.getTransactionById("temp")))
        repo.insertPaymentWithDest(Payment("new-receipt","loan","Loan fixture",d,"Interest Only",0.01,interest=0.01,
            interestPeriodStartDate=LocalDate.now().minusDays(15).toString(),interestPeriodEndDate=d,
            interestAllocationType=InterestPolicy.CURRENT_PERIOD_INTEREST),"Bank")
        repo.insertDebtPaymentWithSource(DebtPayment("new-repayment","debt","Debt fixture",d,"Principal Only",300.0,principal=300.0),"Bank")
        addedProof.writeBytes(proofBytes)
        dao.insertProofAttachment(ProofAttachment("evidence2","transaction","new-food",addedProof.name,"application/octet-stream",addedProof.toURI().toString()))
        repo.captureNetWorthSnapshot("work",d)
        repo.captureNetWorthSnapshot("personal",d)
        checkNew()
        amounts("updated",7576260,1001549,968000)
        updated.writeText(records().joinToString("\n"))
        archive("updated")
        note("Build 287 edits and additions committed through app repository and proof DAO")
    }

    @Test fun beforeRecovery() = runBlocking {
        guard(35)
        code(287)
        checkNew()
        compare(updated.readLines(),records(),"287 restart")
    }
    @Test fun verifyRecovery() = runBlocking {
        guard(35)
        code(288)
        checkNew()
        amounts("recovered",7576260,1001549,968000)
        compare(updated.readLines(),records(),"288 in place")
    }
    @Test fun writeAfterRecovery() = runBlocking {
        guard(35)
        code(288)
        compare(updated.readLines(),records(),"288 after Home")
        val day=LocalDate.now().toString()
        app.repository.insertTransaction(Transaction("after-recovery",day,"Expense",15.25,fromAcct="Cash",fromAcctId="cash",category="Food",desc="Tea"))
        app.repository.captureNetWorthSnapshot("personal",day)
        checkNew(true)
        amounts("continued",7576260,1000024,968000)
        latest.writeText(records().joinToString("\n"))
        note("New expense posted in restored interface build")
    }
    @Test fun verifyContinued() = runBlocking {
        guard(35)
        code(288)
        compare(latest.readLines(),records(),"288 restart after new expense")
        checkNew(true)
        amounts("restart",7576260,1000024,968000)
    }

    @Test fun independentRestores() = runBlocking {
        guard(35)
        code(288)
        val omitted=setOf("deleted_remote_docs","flow_templates","sync_conflicts","undo_actions")
        for ((label,file) in listOf("original" to baseline, "updated" to updated)) {
            val expected=file.readLines().filter{ it.substringBefore('|') !in omitted }
            val enc=File(app.filesDir,"$label.fynloenc").readBytes()
            val raw=EncryptedBackup.decrypt(enc,pass)
            val preview=BackupRestorePreviewer.preview(raw)
            check(preview.totalItems==expected.size)
            val isolated=Room.inMemoryDatabaseBuilder(app,FynloDatabase::class.java).build()
            try {
                val copy=isolated.dao()
                val restore=FinanceRepository(copy,isolated,FirestoreRepository(""),SyncManager("",copy))
                check(copy.getAllTransactionsList().isEmpty())
                restore.restoreDataFromJson(raw)
                val actual=records(isolated.openHelper.writableDatabase,true)
                val missing=expected-actual.toSet()
                val extra=actual-expected.toSet()
                check(missing.isEmpty()) { "Missing $label rows in "+missing.map{it.substringBefore('|')}.distinct() }
                check(extra.size==1 && extra.single().startsWith("audit_events|")) { "Unexpected restored rows "+extra.map{it.substringBefore('|')} }
                note("RESTORED $label backup in separate empty DB: all ${expected.size} exported rows across 17 tables + one restore audit")
            } finally { isolated.close() }
        }
        compare(latest.readLines(),records(),"288 untouched after both backup drills")
    }
}

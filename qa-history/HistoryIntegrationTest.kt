package app.fynlo.qa

import android.os.Build
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fynlo.FynloApplication
import app.fynlo.data.SyncStatus
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.NetWorthSnapshot
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import app.fynlo.logic.NetWorthHistoryPolicy
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

// Only compiled into the instrumentation companion. No credentials or production test records.
@RunWith(AndroidJUnit4::class)
class HistoryIntegrationTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FynloApplication
    private fun note(s:String) = Log.i("FynloLedgerQA",s)
    private fun values(row:NetWorthSnapshot):Map<String,Any> = mapOf(
        "projectId" to row.projectId,"date" to row.date,"netWorth" to row.netWorth,
        "totalAssets" to row.totalAssets,"totalLiabilities" to row.totalLiabilities,
        "createdAt" to row.createdAt,"captureSource" to row.captureSource,
        "sourceReference" to row.sourceReference,"originalSnapshotJson" to row.originalSnapshotJson)
    private suspend fun until(label:String, f:suspend ()->Boolean) {
        note("Checking $label")
        withTimeout(45000) { while(!f()) delay(200) }
        note("PASS $label")
    }

    @Test fun ledgerRoundTrip() = runBlocking {
        check(Build.HARDWARE in listOf("ranchu","goldfish") && app.authManager.userId.isEmpty())
        val name = "history-qa-" + java.util.UUID.randomUUID()
        val fb = FirebaseApp.initializeApp(app, FirebaseOptions.Builder()
            .setProjectId("demo-fynlo").setApplicationId("1:123456789000:android:abcdefabcdef1234567890")
            .setApiKey("demo-fynlo-local-emulator-only").build(),name)
        check(fb.name == name && fb.options.projectId=="demo-fynlo")
        val auth = FirebaseAuth.getInstance(fb)
        auth.useEmulator("localhost",9099)
        val fs = FirebaseFirestore.getInstance(fb)
        fs.useEmulator("localhost",8080)
        val uid = requireNotNull(withTimeout(30000) { auth.signInAnonymously().await() }.user).uid
        note("PASS local Auth emulator")
        val root = fs.collection("users").document(uid)
        val col = root.collection("net_worth_snapshots")
        val meta = root.collection("backup_meta")
        suspend fun server() = col.get(Source.SERVER).await().documents.associate { it.id to it.data }
        suspend fun markers() = meta.get(Source.SERVER).await().documents.associate { it.id to it.data }
        val p = NetWorthSnapshot("2026-12-23",100.01,150.01,50.0,"personal",77L,
            NetWorthHistoryPolicy.LIVE,"personal-origin","original-p")
        val w = p.copy(projectId="work",netWorth=500.02,totalAssets=550.02,
            sourceReference="work-origin",originalSnapshotJson="original-w")
        val p2=p.copy(date="2026-12-22")
        val w2=w.copy(date=p2.date)
        val p3=p.copy(date="2026-12-21")
        val w3=w.copy(date=p3.date)
        val p4=p.copy(date="2026-12-20")
        val w4=w.copy(date=p4.date)
        val w5=w.copy(date="2026-12-19")
        val w5new=w5.copy(createdAt=100L,netWorth=777.77,totalAssets=827.77)
        fun work(row:NetWorthSnapshot) = row.date+"_d29yaw"
        check(server().isEmpty())
        // Day 1 has personal only, day 2 business only, day 3 a legacy business under
        // the date, day 4 is empty and day 5 has both aliases for business.
        val expected = linkedMapOf(p.date to p, work(w2) to w2, w3.date to w3, w5.date to w5,work(w5) to w5new)
        for ((id,row) in expected) col.document(id).set(values(row)).await()
        val one = Room.inMemoryDatabaseBuilder(app,FynloDatabase::class.java).build()
        val two = Room.inMemoryDatabaseBuilder(app,FynloDatabase::class.java).build()
        val directory=java.io.File(app.cacheDir,name).apply { check(mkdir()) }
        val first=SyncManager(uid,one.dao(),backupDirectory=directory,firebaseApp=fb)
        val second=SyncManager(uid,two.dao(),firebaseApp=fb)
        suspend fun matches(db:FynloDatabase):Boolean {
            val rows=db.dao().getAllNetWorthSnapshotsList()
            val business=expected.values.filter { it.projectId=="work" && it!=w5 }.toSet()
            val personal=expected.values.filter { it.projectId=="personal" }.toSet()
            return rows.size==9 && rows.toSet()==business+personal &&
                db.dao().getNetWorthSnapshotsOnce("work").toSet()==business &&
                db.dao().getNetWorthSnapshotsOnce("personal").toSet()==personal
        }
        suspend fun sameCloud() = server()==expected.mapValues { values(it.value) }
        suspend fun synced(manager:SyncManager):Boolean {
            val status=manager.status.value
            check(status !is SyncStatus.Error) { "Unexpected error $status" }
            return status==SyncStatus.Synced
        }
        try {
            listOf(w,p,p2,w2,p3,w4,p4).forEach { one.dao().insertNetWorthSnapshot(it) }
            expected.putAll(mapOf(work(w) to w,p2.date to p2,p3.date+"_cGVyc29uYWw" to p3,
                p4.date to p4,work(w4) to w4))
            first.startListening(compareLocal=true)
            withTimeout(45000) { first.reconcileStartup { auth.currentUser?.uid==uid } }
            note("PASS initial confirmed read and startup comparison")
            until("same date 2026-12-23 personal 100.01 and work 500.02, both upload orders, legacy occupied date and aliases") {
                synced(first) && matches(one) && sameCloud()
            }
            val initialMarkers=markers()
            check(initialMarkers.isNotEmpty())
            first.stopListening()
            fs.disableNetwork().await()
            val next=w.copy(createdAt=120L,netWorth=640.03,totalAssets=690.03)
            one.dao().insertNetWorthSnapshot(next)
            check(one.dao().getNetWorthSnapshotForDate(p.date,"personal")==p)
            expected[work(w)]=next
            first.startListening()
            delay(600)
            fs.enableNetwork().await()
            until("offline work edit to 640.03, personal unchanged at 100.01 after reconnection") {
                synced(first) && matches(one) && sameCloud() && markers()!=initialMarkers
            }
            second.startListening()
            until("empty Room restore preserves 9 distinct ledger-day rows and all originals") {
                synced(second) && matches(two) && sameCloud()
            }
            val revised=p.copy(createdAt=150L,netWorth=177.04,totalAssets=227.04)
            expected[p.date]=revised
            two.dao().insertNetWorthSnapshot(revised)
            until("incremental personal edit to 177.04, work stays 640.03 on both clients") {
                synced(second) && synced(first) && matches(one) && matches(two) && sameCloud()
            }
            val stable=markers()
            FirestoreRepository(uid,fb).publishHistory(listOf(w,p,w2,p2,w3,p3))
            first.stopListening()
            first.startListening(compareLocal=true)
            withTimeout(45000) { first.reconcileStartup { auth.currentUser?.uid==uid } }
            note("PASS warm restart with the saved incremental index")
            until("restart and stale publication do not alter histories") { synced(first) && matches(one) && sameCloud() }
            delay(1300)
            check(markers()==stable && sameCloud() && matches(one) && matches(two))
            note("PASS no repeated index writes or duplicate uploads")
            two.dao().insertNetWorthSnapshot(p2.copy(sourceReference="ambiguous"))
            until("same-ledger conflict surfaced for review without replacing cloud values") {
                second.status.value is SyncStatus.Error && sameCloud()
            }
            check(markers()==stable && app.authManager.userId.isEmpty())
            note("PASS original account untouched and no production connection")
        } finally {
            first.stopListening()
            second.stopListening()
            delay(300)
            one.close()
            two.close()
            fs.terminate().await()
            fb.delete()
        }
        Unit
    }
}

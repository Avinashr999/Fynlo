package app.fynlo

import android.app.Application
import android.util.Log
import app.fynlo.data.AuthManager
import app.fynlo.data.FinanceRepository
import app.fynlo.data.RecalcCoordinator
import app.fynlo.data.local.FynloDao
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import app.fynlo.notifications.ReminderScheduler
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class FynloApplication : Application() {

    @Inject lateinit var database: FynloDatabase
    @Inject lateinit var repository: FinanceRepository
    @Inject lateinit var dao: FynloDao
    @Inject lateinit var recalcCoordinator: RecalcCoordinator

    val authManager: AuthManager by lazy { AuthManager() }

    @Volatile lateinit var syncManager: SyncManager

    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            Log.e("FynloApp", "Unhandled coroutine exception: ${e.message}", e)
            FirebaseCrashlytics.getInstance().recordException(e)
        }
    )

    override fun onCreate() {
        super.onCreate()
        // Hilt injects @Inject fields during super.onCreate() via bytecode transformation

        // Kick off DataStore warm-up immediately on a background thread so the
        // first-frame synchronous reads (theme, onboarding/setup gates) hit a
        // warm cache instead of cold-opening the prefs file on the main thread.
        appScope.launch { app.fynlo.data.UserPreferences.warmUp(this@FynloApplication) }

        // 3.2.72 — diagnostic audit-log for account-balance mutations.
        // Initialised here BEFORE any DAO writes (recalc, sync listener,
        // recurring worker) so every mutation gets captured on launch zero.
        app.fynlo.logic.BalanceAuditLog.init(this)

        FirebaseApp.initializeApp(this)

        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().apply {
            // Verification: enabled in DEBUG too so test crashes/non-fatals reach Firebase
            setCrashlyticsCollectionEnabled(true)
        }

        syncManager = SyncManager("", dao)
        repository.updateRemote(FirestoreRepository(""), syncManager)
        com.google.firebase.auth.FirebaseAuth.getInstance().addAuthStateListener { auth ->
            if (syncManager.userId.isNotBlank() && auth.currentUser?.uid != syncManager.userId) {
                disconnectRemote()
            }
        }

        appScope.launch {
            try { repository.repairLegacyInterestReviewRows() } catch (e: Exception) {
                Log.e("FynloApp", "Legacy interest review repair failed: ${e.message}", e)
                FirebaseCrashlytics.getInstance().recordException(e)
            }

            // C02 (UX_AUDIT §C02): auto-recalc on launch, debounced to once
            // per calendar day. After C01's structural fix, recalc is safe
            // and idempotent — this just keeps the derived `paid` columns
            // and the Dashboard's "Last updated" timestamp fresh without
            // requiring the user to tap Settings → Recalculate Balances.
            // Failure is non-fatal: the app continues with whatever state
            // existed before, and the user can still recalc manually.
            try { recalcCoordinator.runIfStaleOnLaunch() } catch (e: Exception) {
                Log.e("FynloApp", "Auto-recalc on launch failed: ${e.message}", e)
            }

            // Scheduling periodic work initializes the WorkManager subsystem
            // (its own DB + executors). Kept OFF the main thread so it never
            // delays the first frame.
            try { ReminderScheduler.schedule(this@FynloApplication) } catch (e: Exception) {
                Log.e("FynloApp", "ReminderScheduler.schedule failed: ${e.message}")
            }
            try {
                authManager.ensureSignedIn()
                val uid = authManager.userId
                if (uid.isNotEmpty()) initRemote(uid)
            } catch (e: Exception) {
                Log.e("FynloApp", "onCreate init failed: ${e.message}", e)
                FirebaseCrashlytics.getInstance().recordException(e)
            }
        }
    }

    fun triggerTestCrash(): Nothing = throw RuntimeException("Fynlo test crash - Crashlytics verification")

    fun onGoogleSignInComplete(uid: String) {
        appScope.launch {
            try {
                initRemote(uid)
            } catch (e: Exception) {
                Log.e("FynloApp", "onGoogleSignInComplete failed: ${e.message}", e)
                FirebaseCrashlytics.getInstance().recordException(e)
            }
        }
    }

    private var startupSync: kotlinx.coroutines.Job? = null

    @Synchronized
    private fun disconnectRemote() {
        startupSync?.cancel()
        syncManager.stopListening()
        syncManager = SyncManager("", dao)
        repository.updateRemote(FirestoreRepository(""), syncManager)
    }

    @Synchronized
    fun initRemote(uid: String) {
        if (uid.isBlank() || uid != authManager.userId || !authManager.isSignedIn) return
        startupSync?.cancel()
        try {
            if (::syncManager.isInitialized && syncManager.userId.isNotEmpty()) {
                syncManager.stopListening()
            }
            val newFirestore = FirestoreRepository(uid)
            syncManager = SyncManager(uid, dao, getSharedPreferences("cloud_progress", MODE_PRIVATE))
            repository.updateRemote(newFirestore, syncManager)
            syncManager.startListening(compareLocal = true)
        } catch (e: Exception) {
            Log.e("FynloApp", "initRemote setup failed: ${e.message}", e)
            FirebaseCrashlytics.getInstance().recordException(e)
            return
        }

        val manager = syncManager
        startupSync = appScope.launch {
            try {
                // A cached snapshot is not a safe basis for overwriting server records.
                manager.awaitInitialRead()
                if (manager !== syncManager || authManager.userId != uid) return@launch

                try {
                    val allProjects = dao.getAllProjects().first()
                    val firstProject = allProjects.firstOrNull()

                    if (allProjects.isEmpty()) {
                        val orphanedPid = dao.getAllAccounts().first()
                            .firstOrNull()?.projectId?.takeIf { it.isNotBlank() && it != "personal" }
                            ?: dao.getAllBorrowers().first()
                            .firstOrNull()?.projectId?.takeIf { it.isNotBlank() && it != "personal" }

                        val recoveryProject = app.fynlo.data.model.Project(
                            id        = orphanedPid ?: "personal",
                            name      = "Personal",
                            icon      = "person",
                            color     = "#3b82f6",
                            currency  = "INR",
                            createdAt = ""
                        )
                        repository.insertProject(recoveryProject)
                        Log.e("FynloApp", "Recovered missing project record: ${recoveryProject.id}")
                    } else if (allProjects.size == 1 && firstProject != null && firstProject.id != "personal") {
                        val accounts = dao.getAllAccounts().first()
                        if (accounts.isNotEmpty()) {
                            repository.normalizeLegacyProjectIds(firstProject.id)
                        }
                    }
                } catch (e: Exception) {
                    Log.e("FynloApp", "normalization failed (non-fatal): ${e.message}", e)
                }

                if (manager !== syncManager || authManager.userId != uid) return@launch
                manager.reconcileStartup { manager === syncManager && authManager.userId == uid }
                if (manager !== syncManager || authManager.userId != uid) return@launch
                try {
                    repository.takeBackupIfNeeded(uid)
                } catch (e: Exception) {
                    Log.e("FynloApp", "backup failed (non-fatal): ${e.message}", e)
                }

            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manager === syncManager) manager.finishStartup(failed = true)
                Log.e("FynloApp", "initRemote coroutine failed: ${e.message}", e)
                FirebaseCrashlytics.getInstance().recordException(e)
            }
        }
    }
}

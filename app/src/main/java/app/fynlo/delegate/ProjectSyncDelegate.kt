package app.fynlo.delegate

import android.content.Context
import androidx.core.content.edit
import app.fynlo.data.model.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class ProjectSyncDelegate(private val ctx: ViewModelContext) {

    val isPrivacyMode: StateFlow<Boolean> = app.fynlo.data.UserPreferences.privacyModeEnabled(ctx.context)
        .stateIn(ctx.scope, SharingStarted.Eagerly, true)

    fun togglePrivacyMode() {
        ctx.scope.launch {
            app.fynlo.data.UserPreferences.setPrivacyModeEnabled(ctx.context, !isPrivacyMode.value)
        }
    }

    private val _currentProjectId = MutableStateFlow("")
    val currentProjectId: StateFlow<String> = _currentProjectId.asStateFlow()

    val projects = ctx.repository.allProjects
        .stateIn(ctx.scope, SharingStarted.Eagerly, emptyList())

    private val _isSyncReady = MutableStateFlow(false)
    val isSyncReady: StateFlow<Boolean> = _isSyncReady.asStateFlow()

    init {
        ctx.scope.launch(Dispatchers.IO) {
            projects.collect { list ->
                if (_currentProjectId.value.isEmpty() && list.isNotEmpty()) {
                    _currentProjectId.value = list.first().id
                }
                if (list.isNotEmpty()) {
                    _isSyncReady.value = true
                }
            }
        }
        ctx.scope.launch(Dispatchers.IO) {
            delay(30_000)
            if (!_isSyncReady.value) {
                _isSyncReady.value = true
            }
        }
    }

    val currentProject: StateFlow<Project?> = combine(projects, _currentProjectId) { list, pid ->
        list.find { it.id == pid }
    }.stateIn(ctx.scope, SharingStarted.Eagerly, null)

    fun switchProject(projectId: String) { _currentProjectId.value = projectId }

    fun createProject(project: Project, activate: Boolean = false) {
        val origin = _currentProjectId.value
        ctx.runMoneyAction {
            ctx.repository.insertProject(project)
            // Switch only once the new ledger exists. Never interrupt a newer selection.
            if (activate && _currentProjectId.value == origin) switchProject(project.id)
            ctx.onEntry(EntrySaved("Project saved", ledger = _currentProjectId.value.ifBlank { "personal" }))
        }
    }

    fun deleteProject(project: Project) {
        ctx.runMoneyAction {
            ctx.repository.deleteProject(project)
            if (_currentProjectId.value == project.id) switchProject("personal")
            ctx.onEntry(EntrySaved("Project deleted", ledger = _currentProjectId.value))
        }
    }
    
    fun refresh(onComplete: () -> Unit) {
        ctx.scope.launch {
            try {
                ctx.repository.syncManager.refresh()
            } finally {
                onComplete()
            }
        }
    }

    fun resetCloudSyncToLocal(onComplete: (Boolean) -> Unit) {
        ctx.scope.launch(Dispatchers.IO) {
            val ok = runCatching { ctx.repository.resetCloudSyncToLocal() }.isSuccess
            kotlinx.coroutines.withContext(Dispatchers.Main) { onComplete(ok) }
        }
    }

    fun resetAllData(
        context: Context,
        authManager: app.fynlo.data.AuthManager,
        onComplete: (Boolean) -> Unit
    ) {
        ctx.scope.launch(Dispatchers.IO) {
            if (runCatching { ctx.repository.resetAllData(context) }.isFailure) {
                kotlinx.coroutines.withContext(Dispatchers.Main) { onComplete(false) }
                return@launch
            }

            runCatching {
                app.fynlo.data.UserPreferences.clearAll(context)
                app.fynlo.data.UserPreferences.setSetupDone(context, false)
                app.fynlo.data.UserPreferences.setOnboardingDone(context, false)
            }

            runCatching {
                app.fynlo.data.PinManager(context).clearPinSync()
                context.getSharedPreferences("fynlo_prefs", Context.MODE_PRIVATE)
                    .edit(commit = true) { clear() }
                context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                    .edit(commit = true) { clear() }
            }

            runCatching { authManager.signOut() }
            runCatching { androidx.work.WorkManager.getInstance(context).cancelAllWork() }

            kotlinx.coroutines.withContext(Dispatchers.Main) { onComplete(true) }
        }
    }

    fun deleteAccountPermanently(
        authManager: app.fynlo.data.AuthManager,
        onResult: (Boolean) -> Unit
    ) {
        ctx.scope.launch(Dispatchers.IO) {
            val deleted = runCatching {
                ctx.repository.wipeAllData()
                authManager.deleteAccount().getOrThrow()
            }.isSuccess
            kotlinx.coroutines.withContext(Dispatchers.Main) { onResult(deleted) }
        }
    }
}

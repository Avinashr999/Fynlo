package app.fynlo.ui.screens

import android.annotation.SuppressLint
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.FynloApplication
import app.fynlo.data.Analytics
import app.fynlo.data.remote.CloudProgress
import app.fynlo.data.SyncStatus
import app.fynlo.ui.cloudStatusPresentation
import app.fynlo.ui.lastSyncLabel
import app.fynlo.data.GoogleSignInHelper
import app.fynlo.data.GoogleSignInResult
import app.fynlo.data.PinManager
import app.fynlo.data.localLedgerSummary
import app.fynlo.ui.components.FynloConfirmDialog
import app.fynlo.ui.screens.PinMode
import app.fynlo.ui.theme.*
import androidx.credentials.exceptions.GetCredentialCancellationException
import kotlinx.coroutines.launch

@SuppressLint("InlinedApi")
@Composable
fun ProfileScreen(
    onLogout: () -> Unit,
    onSignOut: () -> Unit = {},
    viewModel: app.fynlo.FinanceViewModel? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val app     = context.applicationContext as FynloApplication
    val pinManager = remember { PinManager(context) }
    var pinSet           by remember { mutableStateOf(pinManager.isPinSet) }
    var biometricEnabled by remember { mutableStateOf(pinManager.isBiometricEnabled) }
    var showPinSetup     by remember { mutableStateOf(false) }
    var showRemovePinConfirm by remember { mutableStateOf(false) }
    val authUser by app.authManager.user.collectAsState()
    val isGoogle = authUser?.providerData
        ?.any { it.providerId == com.google.firebase.auth.GoogleAuthProvider.PROVIDER_ID } == true
    val cloud = viewModel?.cloudProgress?.collectAsState(initial = CloudProgress())
        ?.value?.takeIf { isGoogle && it.uid == authUser?.uid }
    val status = viewModel?.syncStatus?.collectAsState()?.value ?: SyncStatus.Initialising
    val presentation = cloudStatusPresentation(status, isGoogle, cloud?.delayed == true)
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var signInError by remember { mutableStateOf("") }
    var pendingGoogleAccount by remember { mutableStateOf<GoogleSignInResult?>(null) }
    var pendingLocalRecords by remember { mutableStateOf(0) }
    var showLocalBackupConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun clearPendingSignIn() {
        pendingGoogleAccount = null
        pendingLocalRecords = 0
        showLocalBackupConfirm = false
        signingIn = false
    }

    fun completeGoogleSignIn(account: GoogleSignInResult) {
        scope.launch {
            signingIn = true
            signInError = ""
            runCatching {
                val signInResult = app.authManager.signInWithGoogle(account.idToken)
                if (signInResult.isSuccess) {
                    Analytics.signIn("google")
                    app.onGoogleSignInComplete(app.authManager.userId)
                    signInError = ""
                    clearPendingSignIn()
                    android.widget.Toast
                        .makeText(context, "Signed in. Cloud backup is starting.", android.widget.Toast.LENGTH_SHORT)
                        .show()
                } else {
                    signInError = profileSignInError(signInResult.exceptionOrNull())
                    clearPendingSignIn()
                }
            }.onFailure { ex ->
                signInError = profileSignInError(ex)
                clearPendingSignIn()
            }
        }
    }

    fun startGoogleSignIn() {
        if (signingIn) return
        scope.launch {
            signingIn = true
            signInError = ""
            runCatching {
                val account = GoogleSignInHelper.signIn(context)
                val localSummary = app.dao.localLedgerSummary()
                if (localSummary.hasUserData) {
                    pendingGoogleAccount = account
                    pendingLocalRecords = localSummary.totalRecords
                    showLocalBackupConfirm = true
                    signingIn = false
                } else {
                    completeGoogleSignIn(account)
                }
            }.onFailure { ex ->
                signInError = profileSignInError(ex)
                signingIn = false
            }
        }
    }

    if (showLocalBackupConfirm) {
        val email = pendingGoogleAccount?.email.orEmpty().ifBlank { "this Google account" }
        FynloConfirmDialog(
            title = "Back up this phone?",
            message = "This phone already has $pendingLocalRecords local records. If you continue, they will be backed up to $email. Continue only if this is your data.",
            confirmText = "Continue",
            destructive = false,
            onDismiss = {
                scope.launch { GoogleSignInHelper.clearCredentialState(context) }
                clearPendingSignIn()
            },
            onConfirm = {
                showLocalBackupConfirm = false
                pendingGoogleAccount?.let(::completeGoogleSignIn)
            }
        )
    }

    // Full-screen PIN set/change flow (same as the lock screen).
    if (showPinSetup) {
        PinScreen(
            mode      = PinMode.SET,
            onSuccess = { pinSet = pinManager.isPinSet; showPinSetup = false },
            onSkip    = { showPinSetup = false }
        )
        return
    }

    // Remove PIN confirmation dialog
    if (showRemovePinConfirm) {
        FynloConfirmDialog(
            title = "Remove PIN?",
            message = "The app will no longer be locked when you switch away. Biometric unlock will also be disabled.",
            confirmText = "Remove",
            destructive = true,
            onDismiss = { showRemovePinConfirm = false },
            onConfirm = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                pinManager.clearPin()
                pinSet = false
                biometricEnabled = false
                showRemovePinConfirm = false
            }
        )
    }

    val bioStatus = remember { biometricStatus(context) }
    val bioHardwareAvailable = bioStatus == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS ||
                               bioStatus == androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
    val onToggleBiometric = {
        when {
            !pinSet -> { showPinSetup = true }
            bioStatus == androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                val intent = android.content.Intent(android.provider.Settings.ACTION_BIOMETRIC_ENROLL).apply {
                    putExtra(android.provider.Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                        androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK)
                }
                try { context.startActivity(intent) } catch (e: Exception) {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
                }
            }
            else -> {
                val newVal = !biometricEnabled
                pinManager.isBiometricEnabled = newVal
                biometricEnabled = newVal
            }
        }
    }

    val email    = authUser?.email.orEmpty()
    val name     = authUser?.displayName.orEmpty()

    Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ── Account card ──────────────────────────────────────────────────────
        Column(
            modifier = Modifier.fillMaxWidth()
                                .background(Color.Transparent)
                .padding(16.dp)
        ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (isGoogle) Icons.Default.AccountCircle else Icons.Default.Person,
                        contentDescription = null,
                        tint     = if (isGoogle) SemanticBlue else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            if (isGoogle) "Google Account" else "Local Account",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        if (isGoogle) {
                            Text(name,  style = MaterialTheme.typography.bodyMedium)
                            Text(email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text(
                                if (signingIn) "Signing in..." else "Not signed in",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

        Spacer(Modifier.height(12.dp))

        // ── Sync status card ──────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth()
                                .background(Color.Transparent)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
                Icon(Icons.Default.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Cloud Sync", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Text(
                        if (isGoogle) presentation.message
                        else if (signingIn) "Opening Google sign-in..."
                        else "Sample data stays on this device. Cloud sync is off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        if (!isGoogle) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    if (signingIn) return@Button
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    startGoogleSignIn()
                },
                enabled = false,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                if (signingIn) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("Offline preview", fontWeight = FontWeight.SemiBold)
                }
            }
            if (signInError.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        signInError,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
            ) {
                Text(
                    lastSyncLabel(cloud?.lastSuccess ?: 0L),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // ── Security card (PIN + biometric) ───────────────────────────────────
        Text(
            "Security",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.Start).padding(start = 2.dp, bottom = 8.dp)
        )
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = Color.Transparent,
            tonalElevation = 0.dp,
            border = null,
        ) {
        Column(Modifier.animateContentSize()) {
            // PIN Lock — tap anywhere to toggle on/off
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (pinSet) showRemovePinConfirm = true else showPinSetup = true
                    }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(
                        if (pinSet) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.surfaceVariant
                    ), Alignment.Center
                ) {
                    Icon(Icons.Default.Lock, null, Modifier.size(20.dp),
                        tint = if (pinSet) MaterialTheme.colorScheme.primary
                              else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.weight(1f)) {
                    Text("PIN Lock",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                    Text(
                        if (pinSet) "App locks when you switch away"
                        else "Tap to set a 4-digit PIN",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = pinSet,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.primary,
                        checkedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.42f),
                        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                        uncheckedBorderColor = MaterialTheme.colorScheme.outline,
                    )
                )
            }
            // Change PIN — only when a PIN is set
            if (pinSet) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                TextButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showPinSetup = true
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Change PIN")
                }
            }
            // Biometric Unlock — only when hardware is present
            if (bioHardwareAvailable) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleBiometric()
                        }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(
                            if (biometricEnabled) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        ), Alignment.Center
                    ) {
                        Icon(Icons.Default.Fingerprint, null, Modifier.size(20.dp),
                            tint = if (biometricEnabled) MaterialTheme.colorScheme.primary
                                   else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Biometric Unlock",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                        Text(
                            when {
                                !pinSet -> "Set a PIN first to enable biometric"
                                bioStatus == androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                                    "No biometrics enrolled — tap to set up"
                                biometricEnabled -> "Fingerprint / face unlock active"
                                else -> "Tap to enable fingerprint / face unlock"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = biometricEnabled,
                        onCheckedChange = null,
                        enabled = bioHardwareAvailable && pinSet,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.primary,
                            checkedTrackColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    )
                }
            }
        }
        }

        Spacer(Modifier.height(24.dp))

        // ── Sign out Google ───────────────────────────────────────────────────
        if (isGoogle) {
            OutlinedButton(
                onClick  = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    app.authManager.signOut()
                    scope.launch { GoogleSignInHelper.clearCredentialState(context) }
                    onSignOut()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shape    = RoundedCornerShape(8.dp)
            ) {
                Icon(Icons.Default.AccountCircle, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Sign out of Google", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
        }

        // ── Lock app ──────────────────────────────────────────────────────────
        OutlinedButton(
            onClick  = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLogout()
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape    = RoundedCornerShape(8.dp)
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Logout & Lock App", fontWeight = FontWeight.Bold)
        }

        // ── Delete account (right-to-erasure) ─────────────────────────────────
        if (isGoogle && viewModel != null) {
            Spacer(Modifier.height(24.dp))
            TextButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showDeleteConfirm = true
                },
                enabled = !deleting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (deleting) "Deleting…" else "Delete my account & all data",
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        if (showDeleteConfirm && viewModel != null) {
            FynloConfirmDialog(
                title = "Delete account permanently?",
                message = "This erases ALL your data from this device and the cloud, and deletes your Fynlo Ledger account. This cannot be undone. Export a backup first if you might want your data later.",
                confirmText = "Delete forever",
                destructive = true,
                onDismiss = { showDeleteConfirm = false },
                onConfirm = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showDeleteConfirm = false
                    deleting = true
                    viewModel.deleteAccountPermanently(app.authManager) { fullyDeleted ->
                        deleting = false
                        if (fullyDeleted) {
                            android.widget.Toast.makeText(context, "Account deleted", android.widget.Toast.LENGTH_LONG).show()
                        } else {
                            android.widget.Toast.makeText(context, "Deletion did not finish. Sign in again and check your records before retrying.", android.widget.Toast.LENGTH_LONG).show()
                        }
                        app.authManager.signOut()
                        onLogout()
                    }
                }
            )
        }
        Spacer(Modifier.height(32.dp))
    }
    }
}


private fun profileSignInError(error: Throwable?): String {
    val message = error?.message.orEmpty()
    return when {
        error is GetCredentialCancellationException -> ""
        error is androidx.credentials.exceptions.NoCredentialException ->
            "No Google account is available. Add one in your phone settings and try again."
        message.contains("10:", ignoreCase = true) ||
            message.contains("developer console", ignoreCase = true) ||
            message.contains("configuration", ignoreCase = true) ->
            "Google sign-in setup is missing for this build."
        else -> "Sign-in failed. Please try again."
    }
}

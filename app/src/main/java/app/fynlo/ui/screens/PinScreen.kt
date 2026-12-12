package app.fynlo.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import app.fynlo.data.PinManager
import app.fynlo.ui.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PinMode { ENTER, SET, CONFIRM }

/** Returns the BiometricManager availability code using WEAK authenticators.
 *  OPPO/Realme optical fingerprints are classified as BIOMETRIC_WEAK, not STRONG.
 *  Checking STRONG causes BIOMETRIC_ERROR_NONE_ENROLLED on these devices. */
fun biometricStatus(context: android.content.Context): Int {
    val mgr = BiometricManager.from(context)
    val weak   = mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
    val strong = mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
    // BIOMETRIC_SUCCESS=0, NONE_ENROLLED=11, NO_HARDWARE=12, HW_UNAVAILABLE=1
    if (weak == BiometricManager.BIOMETRIC_SUCCESS ||
        weak == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) return weak
    return strong
}

@Composable
fun PinScreen(
    mode: PinMode = PinMode.ENTER,
    onSuccess: () -> Unit,
    onSkip: (() -> Unit)?= null
) {
    val context = LocalContext.current
    val haptic  = LocalHapticFeedback.current
    val pinMgr  = remember { PinManager(context) }

    var pin         by remember { mutableStateOf("") }
    var firstPin    by remember { mutableStateOf("") }
    var error       by remember { mutableStateOf("") }
    var currentMode by remember { mutableStateOf(mode) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 660
    val shortSetup = mode != PinMode.ENTER && compact
    val keySize = if (shortSetup) 50.dp else if (compact) 56.dp else 68.dp
    val gap = if (shortSetup) 4.dp else if (compact) 6.dp else 12.dp

    // Only show biometric button when:
    // 1. We're in ENTER mode (not setting a new PIN)
    // 2. User has explicitly enabled biometric in settings
    // 3. Device has biometric hardware with enrolled biometrics
    val bioStatus = remember { biometricStatus(context) }
    val canUseBiometric = remember(mode) {
        mode == PinMode.ENTER &&
        pinMgr.isBiometricEnabled &&
        bioStatus == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun triggerBiometric() {
        if (checking) return
        val activity = context as? FragmentActivity ?: return
        val executor = ContextCompat.getMainExecutor(context)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (!checking) {
                    checking = true
                    onSuccess()
                }
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                // Cancelled / lockout / no hardware — show PIN, clear error
                error = when (code) {
                    BiometricPrompt.ERROR_LOCKOUT,
                    BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> "Biometric locked out. Use PIN."
                    BiometricPrompt.ERROR_NO_BIOMETRICS     -> "No biometrics enrolled. Use PIN."
                    BiometricPrompt.ERROR_HW_NOT_PRESENT,
                    BiometricPrompt.ERROR_HW_UNAVAILABLE    -> "Biometric unavailable. Use PIN."
                    BiometricPrompt.ERROR_CANCELED,
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON   -> "" // user chose PIN — silent
                    else                                    -> ""
                }
            }
            override fun onAuthenticationFailed() {
                error = "Biometric not recognised. Try again or use PIN."
            }
        }
        BiometricPrompt(activity, executor, callback).authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Fynlo Ledger")
                .setSubtitle("Use fingerprint or face unlock")
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
                .setNegativeButtonText("Use PIN instead")
                .setConfirmationRequired(false)
                .build()
        )
    }

    // Auto-trigger on launch only if user has opted in
    LaunchedEffect(Unit) {
        if (canUseBiometric) triggerBiometric()
    }

    // Shake animation on wrong PIN
    val shakeOffset = remember { Animatable(0f) }
    suspend fun shake() {
        shakeOffset.animateTo(10f, tween(50)); shakeOffset.animateTo(-10f, tween(50))
        shakeOffset.animateTo(8f,  tween(50)); shakeOffset.animateTo(-8f,  tween(50))
        shakeOffset.animateTo(0f,  tween(50))
    }

    LaunchedEffect(error) {
        if (error.isNotBlank()) shake()
    }

    fun onKey(key: String) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (checking || pin.length >= 4) return
        val newPin = pin + key
        pin = newPin
        error = ""

        if (newPin.length == 4) {
            when (currentMode) {
                PinMode.ENTER -> {
                    checking = true
                    scope.launch {
                        val matches = withContext(Dispatchers.Default) { pinMgr.verifyPin(newPin) }
                        val resumed = (context as? FragmentActivity)?.lifecycle?.currentState ==
                            androidx.lifecycle.Lifecycle.State.RESUMED
                        if (matches && resumed) {
                            onSuccess()
                        } else {
                            error = if (matches) "" else "Wrong PIN. Try again."
                            pin = ""
                            checking = false
                        }
                    }
                }
                PinMode.SET -> {
                    firstPin = newPin
                    currentMode = PinMode.CONFIRM
                    pin = ""
                }
                PinMode.CONFIRM -> {
                    if (newPin == firstPin) {
                        pinMgr.setPin(newPin)
                        onSuccess()
                    } else {
                        error = "PINs do not match. Try again."
                        firstPin = ""
                        currentMode = PinMode.SET
                        pin = ""
                    }
                }
            }
        }
    }

    val title = when (currentMode) {
        PinMode.ENTER   -> "Enter PIN"
        PinMode.SET     -> "Set a new PIN"
        PinMode.CONFIRM -> "Confirm PIN"
    }
    val subtitle = when (currentMode) {
        PinMode.ENTER   -> if (canUseBiometric) "Enter PIN or use biometric" else "Enter your 4-digit PIN to unlock"
        PinMode.SET     -> "Choose a 4-digit PIN"
        PinMode.CONFIRM -> "Re-enter the same PIN"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = gap),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 380.dp).fillMaxWidth(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap),
                modifier = Modifier.padding(vertical = gap),
            ) {
                if (!shortSetup) Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                    )
                    if (!shortSetup) Spacer(Modifier.height(6.dp))
                    if (!shortSetup) Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.offset { IntOffset(shakeOffset.value.roundToInt(), 0) },
                ) {
                    repeat(4) { i ->
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(
                                    if (i < pin.length) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceContainerHighest
                                )
                        )
                    }
                }

                if (!shortSetup || error.isNotBlank()) Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
                    if (error.isNotBlank()) {
                        Text(
                            error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                        listOf("bio", "0", "<")
                    ).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            row.forEach { key ->
                                when (key) {
                                    "bio" -> if (canUseBiometric) {
                                        FilledTonalIconButton(
                                            onClick  = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                triggerBiometric()
                                            },
                                            modifier = Modifier.size(keySize),
                                            shape    = CircleShape,
                                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                                contentColor = MaterialTheme.colorScheme.primary,
                                            ),
                                        ) {
                                            Icon(Icons.Default.Fingerprint, "Use biometric", Modifier.size(30.dp))
                                        }
                                    } else {
                                        Box(Modifier.size(keySize))
                                    }
                                    "<" -> FilledTonalIconButton(
                                        onClick  = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (!checking && pin.isNotEmpty()) pin = pin.dropLast(1)
                                        },
                                        modifier = Modifier.size(keySize),
                                        shape    = CircleShape,
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                            contentColor = MaterialTheme.colorScheme.onSurface,
                                        ),
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Backspace, "Delete")
                                    }
                                    else -> Button(
                                        onClick  = { onKey(key) },
                                        modifier = Modifier.size(keySize),
                                        shape    = CircleShape,
                                        contentPadding = PaddingValues(0.dp),
                                        colors   = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                            contentColor   = MaterialTheme.colorScheme.onSurface,
                                        )
                                    ) {
                                        Text(key, fontSize = 24.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }

                if (onSkip != null) {
                    TextButton(onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSkip()
                    }) {
                        Text("Skip for now", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

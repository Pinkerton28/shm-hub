package dev.pinkerton.shmhub

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal const val relockTimeoutMs = 300_000L

internal fun shouldRelock(backgroundedAt: Long?, nowMs: Long, timeoutMs: Long = relockTimeoutMs): Boolean {
    if (backgroundedAt == null) return false
    val elapsed = nowMs - backgroundedAt
    return elapsed < 0L || elapsed >= timeoutMs
}

internal fun canUnlockDevice(context: Context): Boolean {
    val keyguard = context.getSystemService(KeyguardManager::class.java)
    if (Build.VERSION.SDK_INT >= 30) {
        val manager = context.getSystemService(BiometricManager::class.java) ?: return keyguard?.isDeviceSecure == true
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        return manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
    }
    return keyguard?.isDeviceSecure == true
}

internal fun requestDeviceUnlock(
    context: Context,
    onSuccess: () -> Unit,
    onCancel: () -> Unit,
    onError: (String) -> Unit,
    launchLegacy: (Intent) -> Unit
): CancellationSignal? {
    val title = "Вход в SHM Hub"
    val subtitle = "Подтвердите вход отпечатком, лицом или PIN"
    if (Build.VERSION.SDK_INT >= 29) {
        val signal = CancellationSignal()
        try {
            val builder = BiometricPrompt.Builder(context)
                .setTitle(title)
                .setSubtitle(subtitle)
            if (Build.VERSION.SDK_INT >= 30) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }
            builder.build().authenticate(
                signal,
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED ||
                            errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                        ) {
                            onCancel()
                        } else {
                            onError(errString?.toString()?.takeIf { it.isNotBlank() } ?: "Не удалось подтвердить вход.")
                        }
                    }
                }
            )
            return signal
        } catch (_: Exception) {
            signal.cancel()
            if (Build.VERSION.SDK_INT >= 30) {
                onError("Не удалось открыть проверку устройства.")
                return null
            }
        }
    }
    @Suppress("DEPRECATION")
    val intent = context.getSystemService(KeyguardManager::class.java)
        ?.createConfirmDeviceCredentialIntent(title, "Подтвердите вход в админку")
    if (intent != null) {
        launchLegacy(intent)
    } else {
        onError("Блокировка экрана недоступна.")
    }
    return null
}

@Composable
internal fun LockScreen(onUnlock: () -> Unit, onForget: () -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf("") }
    var confirmReset by remember { mutableStateOf(false) }
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    val legacyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            error = ""
            onUnlock()
        }
    }
    fun prompt() {
        signal?.cancel()
        error = ""
        signal = requestDeviceUnlock(
            context = context,
            onSuccess = {
                signal = null
                error = ""
                onUnlock()
            },
            onCancel = { signal = null },
            onError = { message ->
                signal = null
                error = message
            },
            launchLegacy = { intent ->
                runCatching { legacyLauncher.launch(intent) }
                    .onFailure { error = "Не удалось открыть проверку устройства." }
            }
        )
    }
    DisposableEffect(Unit) {
        onDispose {
            signal?.cancel()
            signal = null
        }
    }
    LaunchedEffect(Unit) { prompt() }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .safeDrawingPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Brand()
        Spacer(Modifier.height(16.dp))
        Text("SHM Hub", fontWeight = FontWeight.Bold, fontSize = 26.sp, color = colors.onSurface)
        Spacer(Modifier.height(10.dp))
        Text(
            "Подтвердите вход, чтобы открыть сохраненную сессию",
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (error.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(error, color = colors.error, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(24.dp))
        HubAction(onClick = ::prompt, modifier = Modifier.fillMaxWidth()) {
            Text("Разблокировать")
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = { confirmReset = true }) {
            Text("Сбросить сохраненный вход")
        }
    }

    if (confirmReset) {
        HubOverlay("Сбросить вход?", { confirmReset = false }, bottom = true, secure = true, footer = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HubAction({ confirmReset = false }, Modifier.weight(1f), secondary = true) { Text("Отмена") }
                HubAction({
                    confirmReset = false
                    signal?.cancel()
                    signal = null
                    onForget()
                }, Modifier.weight(1f), danger = true) { Text("Сбросить") }
            }
        }) {
            Text("Сохраненная сессия и локальный кэш на устройстве будут удалены. Придется войти снова.")
        }
    }
}

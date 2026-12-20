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
import androidx.core.content.edit
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class UnlockMode(val label: String, val timeoutMs: Long?, val note: String) {
    IMMEDIATE("Сразу", 0L, "При запуске и каждом возврате из фона"),
    MIN_1("1 минута", 60_000L, "При запуске и через 1 минуту в фоне"),
    MIN_5("5 минут", 300_000L, "При запуске и через 5 минут в фоне"),
    MIN_15("15 минут", 900_000L, "При запуске и через 15 минут в фоне"),
    LAUNCH_ONLY("При запуске", null, "Только при холодном запуске, без таймера в фоне"),
    OFF("Выключена", null, "Сохраненный вход откроется без проверки");

    val enabled: Boolean get() = this != OFF
}

internal const val unlockModePrefKey = "unlock_mode"
internal val defaultUnlockMode = UnlockMode.MIN_5

internal val LocalUnlockMode = staticCompositionLocalOf { defaultUnlockMode to { _: UnlockMode -> Unit } }

internal fun parseUnlockMode(raw: String?): UnlockMode =
    UnlockMode.entries.find { it.name == raw } ?: defaultUnlockMode

internal fun loadUnlockMode(context: Context): UnlockMode =
    parseUnlockMode(context.getSharedPreferences("hub", 0).getString(unlockModePrefKey, null))

internal fun saveUnlockMode(context: Context, mode: UnlockMode) {
    context.getSharedPreferences("hub", 0).edit { putString(unlockModePrefKey, mode.name) }
}

internal fun shouldRelock(backgroundedAt: Long?, nowMs: Long, mode: UnlockMode = defaultUnlockMode): Boolean {
    val timeoutMs = mode.timeoutMs ?: return false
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

@Composable
internal fun UnlockModeSheet(
    mode: UnlockMode,
    deviceSecure: Boolean,
    canLockNow: Boolean,
    onSelect: (UnlockMode) -> Unit,
    onLockNow: () -> Unit,
    close: () -> Unit
) {
    HubOverlay("Защита входа", close, bottom = true) {
        if (!deviceSecure) {
            Caption("На устройстве не задана блокировка экрана. Включите PIN или отпечаток в настройках Android.")
        } else {
            Caption("Работает при включенной галочке «Оставаться в системе».")
        }
        Group {
            UnlockMode.entries.forEach { option ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .semantics { selected = option == mode }
                        .clickable { onSelect(option) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(option.label, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
                        Text(option.note, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    if (option == mode) Icon(Icons.Default.Check, null, tint = colors.primary)
                }
            }
        }
        if (mode == UnlockMode.OFF) {
            Text(
                "При выключенной защите любой, кто возьмет разблокированный телефон, сможет открыть сохраненную сессию без подтверждения.",
                color = colors.error,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }
        if (canLockNow) {
            HubAction(onClick = onLockNow, modifier = Modifier.fillMaxWidth(), secondary = true) {
                Text("Заблокировать сейчас")
            }
        }
    }
}

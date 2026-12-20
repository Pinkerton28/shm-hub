package dev.pinkerton.shmhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ShmScreen(connection: ShmConnection) {
    val address = connection.stage == Stage.ADDRESS
    val autofill = LocalAutofillManager.current
    fun leave() {
        autofill?.cancel()
        connection.disconnect()
    }
    BackHandler(enabled = !address) { leave() }
    if (connection.stage == Stage.GATE) {
        Box(Modifier.fillMaxSize().background(Color(0xFF101D38))) {
            connection.background?.let {
                Image(it.asImageBitmap(), "Фон Tinyauth", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .24f)))
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = Color(0xBB101D38), shape = RoundedCornerShape(18.dp), contentColor = Color.White) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = ::leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                            Text(connection.server?.host.orEmpty(), Modifier.padding(end = 16.dp), fontSize = 14.sp)
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(24.dp), color = colors.background.copy(alpha = .97f)) {
                        SignIn(connection)
                    }
                }
            }
        }
        return
    }
    Scaffold(containerColor = colors.background, topBar = {
        if (!address) Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Brand()
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("SHM Hub",
                    fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(connection.server?.origin().orEmpty(),
                    fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
        }
    }) { inset ->
        Column(Modifier.fillMaxSize().padding(inset).consumeWindowInsets(inset).imePadding()) {
            if (connection.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (connection.stage) {
                Stage.ADDRESS -> Address(connection)
                Stage.CHECK -> {
                    Text(connection.error.ifBlank { "Проверка подключения" }, Modifier.padding(20.dp))
                    if (!connection.busy) TextButton(onClick = connection::start) { Text("Повторить") }
                }
                Stage.GATE, Stage.LOGIN -> key(connection.stage) { SignIn(connection) }
                Stage.READY, Stage.DEMO, Stage.LOCKED -> Unit
            }
        }
    }
}

@Composable
private fun Address(connection: ShmConnection) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Brand()
            Text("SHM Hub", fontWeight = FontWeight.Bold, fontSize = 27.sp)
        }
        Spacer(Modifier.height(32.dp))
        HubField(connection.address, { connection.address = it.trim().take(240) },
            label = "Адрес админки SHM", placeholder = { Text("https://admin.example.com", color = colors.onSurfaceVariant) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false,
                imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { connection.start() }))
        if (connection.error.isNotEmpty()) Text(connection.error, color = colors.error)
        Spacer(Modifier.height(16.dp))
        HubAction(connection::start, Modifier.fillMaxWidth(), enabled = !connection.busy && connection.address.isNotBlank()) {
            Text("Подключиться")
        }
        Spacer(Modifier.height(10.dp))
        HubAction(connection::demoMode, Modifier.fillMaxWidth(), secondary = true, enabled = !connection.busy) { Text("Открыть демо") }
        Spacer(Modifier.height(16.dp))
        ThemePicker()
    }
}

@Composable
private fun SignIn(connection: ShmConnection) {
    val context = LocalContext.current
    val autofill = LocalAutofillManager.current
    val gate = connection.stage == Stage.GATE
    val endpoint = if (gate) connection.external else connection.server
    var login by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val onlyCode = gate && connection.otp
    LaunchedEffect(onlyCode) { if (onlyCode) password = "" }
    val ready = !connection.busy && (onlyCode || login.isNotBlank() && password.isNotEmpty()) &&
        (!connection.otp || code.isNotBlank())
    fun submit() {
        if (!ready) return
        if (gate) connection.gateLogin(login, password, code)
        else connection.signIn(login, password, code)
    }
    val frame = if (gate) Modifier.fillMaxWidth() else Modifier.fillMaxSize()
    Column(frame.verticalScroll(rememberScrollState()).padding(if (gate) 18.dp else 22.dp),
        verticalArrangement = Arrangement.Center) {
        if (gate && connection.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (connection.external != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(2) { index ->
                    Box(Modifier.weight(1f).height(4.dp).background(
                        if (index == 0 || !gate) colors.primary else colors.surfaceVariant, RoundedCornerShape(2.dp)))
                }
            }
            Spacer(Modifier.height(12.dp))
            Caption(if (gate) "Шаг 1 из 2" else "Шаг 2 из 2")
        }
        if (!gate) {
            connection.companyLogo?.let { logo ->
                Image(logo.asImageBitmap(),"Логотип компании",Modifier.fillMaxWidth().height(80.dp),
                    contentScale=ContentScale.Fit)
            }
            if (connection.companyName.isNotBlank()) Label(connection.companyName)
        }
        Text(if (gate) "Вход в Tinyauth" else "Вход в SHM",
            fontSize = 25.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(Icons.Default.Lock, null, Modifier.size(16.dp), tint = colors.primary)
            Caption(endpoint?.origin().orEmpty())
        }
        Spacer(Modifier.height(24.dp))
        if (!onlyCode) {
            HubField(login, { login = it }, Modifier.semantics { contentType = ContentType.Username },
                label = if (gate) "Логин Tinyauth" else "Логин SHM",
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next))
            Spacer(Modifier.height(14.dp))
            HubField(password, { password = it }, Modifier.semantics { contentType = ContentType.Password },
                label = if (gate) "Пароль Tinyauth" else "Пароль SHM",
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
                    imeAction = if (connection.otp) ImeAction.Next else ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }))
        }
        if (connection.otp) {
            Spacer(Modifier.height(14.dp))
            HubField(code, { code = it }, Modifier.semantics { contentType = ContentType.SmsOtpCode },
                label = "Код двухфакторной аутентификации",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                visualTransformation = PasswordVisualTransformation(),
                keyboardActions = KeyboardActions(onDone = { submit() }))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)
            .toggleable(connection.keepSession, enabled = !connection.busy, role = Role.Checkbox,
                onValueChange = connection::rememberLogin)
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = connection.keepSession, onCheckedChange = null, enabled = !connection.busy)
            Spacer(Modifier.width(10.dp))
            Text("Оставаться в системе", fontSize = 15.sp)
        }
        if (connection.keepSession) {
            val deviceSecure = remember(context) { canUnlockDevice(context) }
            Caption(
                when {
                    !deviceSecure -> "На устройстве не задана блокировка экрана. Вход откроется без дополнительной проверки."
                    connection.unlockMode == UnlockMode.OFF -> "Защита входа выключена в меню. Вход откроется без дополнительной проверки."
                    connection.unlockMode == UnlockMode.LAUNCH_ONLY -> "При запуске запросит отпечаток или PIN устройства. Режим меняется в меню."
                    connection.unlockMode == UnlockMode.IMMEDIATE -> "При запуске и возврате из фона запросит отпечаток или PIN устройства."
                    else -> "При запуске и после паузы (${connection.unlockMode.label}) запросит отпечаток или PIN устройства."
                }
            )
        }
        if (connection.error.isNotEmpty()) Text(connection.error, Modifier.padding(top = 12.dp), color = colors.error)
        Spacer(Modifier.height(18.dp))
        HubAction(onClick = ::submit, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text(if (connection.busy) "Проверка…" else if (connection.otp) "Подтвердить" else "Войти")
        }
        if (!gate && !connection.otp && connection.keycloakEnabled) {
            val supported = remember { cabinetSupported() }
            var signIn by remember { mutableStateOf(false) }
            Spacer(Modifier.height(10.dp))
            HubAction({ autofill?.cancel(); signIn=true },Modifier.fillMaxWidth(),secondary=true,
                enabled=supported && !connection.busy) { Text("Войти через Keycloak") }
            if (!supported) Caption("Для отдельного окна входа обновите Android System WebView.")
            if (signIn && endpoint!=null) KeycloakScreen(endpoint,connection.keycloakGate(),{ signIn=false }) {
                signIn=false
                connection.finishKeycloak(endpoint,it)
            }
        }
        if (!gate && !connection.otp && connection.passkeyEnabled && android.os.Build.VERSION.SDK_INT >= 28) {
            Spacer(Modifier.height(10.dp))
            HubAction(onClick = {
                autofill?.cancel()
                connection.signInWithKey { options -> selectPasskey(context, options) }
            }, secondary = true, enabled = !connection.busy, modifier = Modifier.fillMaxWidth()) {
                Text("Войти по ключу доступа")
            }
        }
    }
}

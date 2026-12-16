package dev.pinkerton.shmhub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.core.net.toUri
import android.os.PersistableBundle
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

internal class AdminDialog(val action:AdminAction,val key:AdminKey? = null,val bot:BotInfo? = null,
                           val name:String = "")

@Composable
internal fun AdminButtons(section:SettingsBlock,busy:Boolean,open:(AdminDialog)->Unit) {
    val bot = section.bot
    if (bot != null) {
        Group {
            if (bot.chat.isNotBlank()) Item("Тестовое сообщение",bot.chat) {
                if (!busy) open(AdminDialog(AdminAction.SEND,bot = bot))
            }
            Item("Получить обновления") { if (!busy) open(AdminDialog(AdminAction.UPDATES,bot = bot)) }
            Item(if (bot.installed) "Переустановить вебхук" else "Установить вебхук") {
                if (!busy) open(AdminDialog(AdminAction.SET_HOOK,bot = bot))
            }
            if (bot.installed) Item("Удалить вебхук",error = true) {
                if (!busy) open(AdminDialog(AdminAction.DROP_HOOK,bot = bot))
            }
            Item("Удалить бота",error = true) { if (!busy) open(AdminDialog(AdminAction.REMOVE_BOT,bot = bot)) }
        }
        return
    }
    val state = section.access ?: return
    when (section.title) {
        "Двухфакторная аутентификация (OTP)" -> if (state.otp != null && state.passwordDisabled == false) {
            val action = if (state.otp) AdminAction.DISABLE else AdminAction.SETUP
            TextButton(onClick = { open(AdminDialog(action)) },enabled = !busy) { Text(action.title) }
        }
        "Зарегистрированные Passkey" -> if (state.keys != null) {
            for (key in state.keys) {
                Label(key.name)
                Row {
                    TextButton(onClick = { open(AdminDialog(AdminAction.RENAME,key,name = key.name)) },
                        enabled = !busy) { Text("Переименовать") }
                    TextButton(onClick = { open(AdminDialog(AdminAction.REMOVE,key)) },
                        enabled = !busy && (state.passwordDisabled == false || state.keys.size > 1)) { Text("Удалить") }
                }
            }
            if (state.passwordDisabled == true && state.keys.size == 1) Caption("Перед удалением последнего ключа включите вход по паролю.")
            if (android.os.Build.VERSION.SDK_INT >= 28) TextButton(onClick = {
                open(AdminDialog(AdminAction.REGISTER,name = "Passkey ${state.keys.size + 1}"))
            },enabled = !busy) { Text("Добавить Passkey") }
        }
        "Режим только Passkey" -> if (state.passwordDisabled != null) {
            val action = if (state.passwordDisabled) AdminAction.PASSWORD_ON else AdminAction.PASSWORD_OFF
            TextButton(onClick = { open(AdminDialog(action)) },
                enabled = !busy && (state.passwordDisabled || !state.keys.isNullOrEmpty())) { Text(action.title) }
        }
    }
}

@Composable
internal fun AdminActionForm(connection:ShmConnection,dialog:AdminDialog,close:()->Unit,done:(String)->Unit) {
    var setup by remember { mutableStateOf<OtpSetup?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    result?.let { text ->
        ReadOnlyCode("Результат getUpdates","Telegram",remember(text) { text.lines() },"JSON",close)
        return
    }
    val action = if (setup != null) AdminAction.ENABLE else dialog.action
    var request by remember { mutableStateOf<AdminChange?>(null) }
    var name by remember { mutableStateOf(dialog.name) }
    var code by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(dialog.bot?.url.orEmpty()) }
    var bot by remember { mutableStateOf(dialog.bot) }
    val values = remember { mutableStateMapOf<String,String>() }
    val updates = remember {
        mutableStateListOf<String>().apply {
            addAll(if (dialog.bot?.installed == true) dialog.bot.updates else defaultUpdates)
        }
    }
    val title = if (action == AdminAction.SET_HOOK && bot?.installed == true) "Переустановить вебхук" else action.title
    val delete = action in listOf(AdminAction.REMOVE,AdminAction.REMOVE_BOT,AdminAction.DROP_HOOK)
    key(action,attempt) {
        RecordForm(connection,title,delete,false,{
            if (action == AdminAction.ENABLE && request != null && connection.error.isNotEmpty()) {
                request = null
                code = ""
                attempt++
            } else close()
        },{ message ->
            when (action) {
                AdminAction.SETUP -> { setup = request?.setup; request = null }
                AdminAction.UPDATES -> result = request?.result
                else -> done(message)
            }
        },{
            val current = if (action == AdminAction.ADD_BOT) {
                val version = requireNotNull(bot) { "Дождитесь загрузки профилей" }.version
                BotInfo(name.trim(),version,"","","",false,emptyList())
            } else bot
            AdminChange(action,dialog.key,current,name.trim(),code.trim(),url.trim().trimEnd('/'),
                updates.toList(),values.toMap()).also { request = it }
        }) {
            dialog.bot?.let { Group { FieldRow("Профиль",it.name) } }
            dialog.key?.let { Group { FieldRow("Passkey",it.name) } }
            when (action) {
                AdminAction.ENABLE,AdminAction.DISABLE -> {
                    setup?.let { OtpDetails(it) }
                    HubField(code,{ code = it.filter(Char::isDigit).take(8) },label = "Код OTP",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation())
                }
                AdminAction.SETUP -> Text("Добавьте ключ в приложение-аутентификатор и сохраните резервные коды до подтверждения.")
                AdminAction.REGISTER,AdminAction.RENAME -> HubField(name,{ name = it },label = "Имя Passkey")
                AdminAction.PASSWORD_OFF -> Text("Останется только Passkey. SHM отключит OTP.",color = colors.error)
                AdminAction.PASSWORD_ON -> Text("Разрешить вход по паролю? OTP автоматически не включится.")
                AdminAction.ADD_BOT -> {
                    CardData(connection,0,0,fetch = { it.newBotInfo() }) { info ->
                        LaunchedEffect(info) { bot = info }
                    }
                    HubField(name,{ name = it },label = "Имя профиля *")
                    CardData(connection,0,0,fetch = { it.templateNames() }) { names ->
                        Pick("Шаблон",values["template_id"].orEmpty(),listOf("") + names,
                            { it.ifBlank { "Не указан" } }) { values["template_id"] = it }
                    }
                    HubField(values["description"].orEmpty(),{ values["description"] = it },label = "Описание")
                    HubField(values["chat_id"].orEmpty(),{ values["chat_id"] = it },label = "chat_id")
                    for ((key,label) in mapOf("token" to "Токен бота *","secret" to "Секретный ключ для вебхука")) {
                        HubField(values[key].orEmpty(),{ values[key] = it.trim() },label = label,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,autoCorrectEnabled = false),
                            visualTransformation = PasswordVisualTransformation())
                    }
                    LaunchedEffect(Unit) { if ("secret" !in values) values["secret"] = webhookSecret() }
                    TextButton(onClick = { values["secret"] = webhookSecret() }) { Text("Сгенерировать") }
                }
                AdminAction.SET_HOOK -> {
                    HubField(url,{ url = it },label = "URL вебхука",keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    FieldRow("Шаблон",bot?.template.orEmpty())
                    Label("Типы обновлений (allowed_updates)")
                    TextButton(onClick = { updates.clear(); updates.addAll(defaultUpdates) }) { Text("По умолчанию") }
                    Row {
                        TextButton(onClick = { updates.clear(); updates.addAll(updateTypes) }) { Text("Выбрать все") }
                        TextButton(onClick = { updates.clear() }) { Text("Очистить") }
                    }
                    for (type in (updateTypes + updates).distinct()) Flag(type,type in updates) {
                        if (it) updates.add(type) else updates.remove(type)
                    }
                }
                AdminAction.SEND -> FieldRow("chat_id",bot?.chat.orEmpty())
                AdminAction.UPDATES -> Caption("Запрос getUpdates через SHM")
                AdminAction.DROP_HOOK -> Text("Бот перестанет получать обновления через вебхук.")
                AdminAction.REMOVE_BOT -> Text("Вебхук в Telegram удаляется отдельно.")
                AdminAction.REMOVE -> Text("Этот ключ больше не подойдет для входа в SHM.")
            }
        }
    }
}

@Composable
private fun OtpDetails(setup:OtpSetup) {
    val context = LocalContext.current
    var status by remember { mutableStateOf("") }
    val matrix = remember(setup) {
        runCatching { QRCodeWriter().encode(setup.uri,BarcodeFormat.QR_CODE,0,0,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")) }.getOrNull()
    }
    if (matrix != null) Canvas(Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f)) {
        drawRect(Color.White)
        val unit = size.width / matrix.width
        for (x in 0 until matrix.width) for (y in 0 until matrix.height)
            if (matrix[x,y]) drawRect(Color.Black,Offset(x*unit,y*unit),Size(unit,unit))
    }
    TextButton(onClick = {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,setup.uri.toUri())) }
            .onFailure { status = "Не удалось открыть приложение" }
    }) { Text("Открыть в приложении") }
    Label("Секретный ключ")
    Text(setup.secret)
    Label("Резервные коды")
    Text(setup.codes.chunked(2).joinToString("\n") { it.joinToString("     ") })
    fun copy(value:String) {
        status = runCatching {
            val clip = ClipData.newPlainText("OTP",value)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            "Скопировано"
        }.getOrDefault("Ошибка копирования")
    }
    TextButton(onClick = { copy(setup.uri) }) { Text("Скопировать ссылку") }
    TextButton(onClick = { copy(setup.codes.joinToString("\n")) }) { Text("Скопировать резервные коды") }
    if (status.isNotEmpty()) Caption(status)
}

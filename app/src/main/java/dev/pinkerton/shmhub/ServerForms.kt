package dev.pinkerton.shmhub

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

internal val ServerKind.createTitle get() = when (this) {
    ServerKind.SERVER -> "Создание сервера"
    ServerKind.GROUP -> "Создание группы серверов"
    ServerKind.KEY -> "Создание ключа"
}

@Composable
internal fun ServerForm(connection: ShmConnection, kind: ServerKind, source: ServerSource?,
                        action: ServerAction, close: () -> Unit, done: (String,Long?) -> Unit) {
    val v = remember {
        mutableStateMapOf<String,String>().apply {
            put("enabled","1")
            put("type","random")
            put("max_services","0")
            putAll(source?.inputs.orEmpty())
            put("mode",if (get("cmd").isNullOrBlank()) "template" else "cmd")
        }
    }
    var extra by remember { mutableStateOf(source?.extra ?: "{}") }
    val title = when (action) {
        ServerAction.CREATE -> kind.createTitle
        ServerAction.EDIT -> source?.target?.title.orEmpty()
        ServerAction.COPY -> "Дублирование сервера"
        else -> action.title
    }
    var request by remember { mutableStateOf<ServerChange?>(null) }
    RecordForm(connection,title,action == ServerAction.DELETE,action.method == "PUT",close,
        { done(it,request?.resultId) },{
            ServerChange(kind,action,source,v,extra).also { request = it }
        }) {
        if (source != null) Group { FieldRow(source.target.title,source.name) }
        if (action != ServerAction.DELETE) {
            HubField(v["name"].orEmpty(),{ v["name"] = it },label = when (kind) {
                ServerKind.SERVER -> "Имя сервера *"
                ServerKind.GROUP -> "Название *"
                ServerKind.KEY -> "Имя *"
            })
            when (kind) {
                ServerKind.GROUP -> {
                    Pick("Тип *",v.getValue("type"),distributions,::distributionName) { v["type"] = it }
                    Pick("Транспорт *",v["transport"].orEmpty(),serverTransports,
                        { it.ifBlank { "Выберите транспорт" } }) { v["transport"] = it }
                }
                ServerKind.KEY -> if (source == null) IdentityInputs(connection,v)
                ServerKind.SERVER -> ServerInputs(connection,source,action,v,extra) { extra = it }
            }
        }
    }
}

@Composable
private fun IdentityInputs(connection: ShmConnection, v: MutableMap<String,String>) {
    var generating by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf("") }
    val context = LocalContext.current
    HubAction({
        generating = true
        connection.readCard({ it.generateIdentity() }) { pair ->
            v["private_key"] = pair.privateKey
            v["public_key"] = pair.publicKey
            copied = ""
            generating = false
        }
    },Modifier.fillMaxWidth(),secondary = true,enabled = !connection.busy && !v["name"].isNullOrBlank()) {
        Text("Сгенерировать")
    }
    if (generating && !connection.busy) Text(connection.error,color = colors.error)
    for ((key,label) in mapOf("private_key" to "Приватный ключ","public_key" to "Публичный ключ")) {
        val text = v[key].orEmpty()
        ContentField(label,if (key == "private_key" && text.isNotEmpty()) "Задан" else text,false,
            editorText = text) { v[key] = it; copied = "" }
        if (text.isNotBlank()) TextButton(onClick = {
            copied = runCatching {
                val clip = ClipData.newPlainText(label,text)
                if (key == "private_key") clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE",true)
                }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                "$label скопирован"
            }.getOrDefault("Ошибка копирования")
        }) { Text("Скопировать") }
    }
    if (copied.isNotBlank()) Caption(copied)
}

@Composable
private fun ServerInputs(connection: ShmConnection, source: ServerSource?, action: ServerAction,
                         v: MutableMap<String,String>, extra: String, edit: (String) -> Unit) {
    var nested by remember { mutableStateOf<ServerKind?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var diagnostic by remember { mutableStateOf<ServerAction?>(null) }
    var pipeline by remember { mutableStateOf<Long?>(null) }
    var notice by remember { mutableStateOf("") }
    Flag("Включен",v["enabled"] == "1") { v["enabled"] = if (it) "1" else "0" }
    HubField(v["max_services"].orEmpty(),{ v["max_services"] = it },label = "Огр. кол-ва услуг",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    CardData(connection,0,revision,fetch = { it.catalogGroups() }) { groups ->
        val id = v["server_gid"]?.toIntOrNull() ?: 0
        val group = groups.find { it.id == id }
        LaunchedEffect(group) {
            if (group != null) v["transport"] = group.transport
        }
        Pick("Группа *",id,groups.map { it.id },{ key ->
            groups.find { it.id == key }?.display ?: if (key == 0) "Выберите группу" else "#$key"
        }) { key ->
            v["server_gid"] = key.toString()
            val transport = groups.first { it.id == key }.transport
            v["transport"] = transport
            if (transport != "ssh") v["mode"] = "template"
        }
    }
    TextButton(onClick = { nested = ServerKind.GROUP }) { Text(ServerKind.GROUP.createTitle) }
    nested?.let { kind ->
        ServerForm(connection,kind,null,ServerAction.CREATE,{ nested = null }) { message,id ->
            v[if (kind == ServerKind.GROUP) "server_gid" else "key_id"] = requireNotNull(id).toString()
            revision++
            notice = message
            nested = null
        }
    }
    val transport = v["transport"].orEmpty()
    if (transport.isNotBlank()) Group { FieldRow("Транспорт",transport) }
    if (transport != "local") HubField(v["host"].orEmpty(),{ v["host"] = it },label = "Хост *",
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    if (transport == "mail") {
        HubField(v["user"].orEmpty(),{ v["user"] = it },label = "Пользователь")
        if (source?.hasPassword == true) Flag("Удалить сохраненный пароль",v["clear_password"] == "1") {
            v["clear_password"] = if (it) "1" else "0"
        }
        if (v["clear_password"] != "1") HubField(v["password"].orEmpty(),{ v["password"] = it },label = "Пароль",
            placeholder = { if (source?.hasPassword == true) Text("Задан") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,autoCorrectEnabled = false))
        HubField(v["from"].orEmpty(),{ v["from"] = it },label = "Отправитель (FROM)")
        HubField(v["bcc"].orEmpty(),{ v["bcc"] = it },label = "Скрытая Копия (Bcc)")
    }
    if (transport == "ssh") {
        CardData(connection,0,revision,fetch = { it.serverKeys() }) { keys ->
            Pick("Ключ",v["key_id"]?.toLongOrNull() ?: 0L,listOf(0L) + keys.keys,
                { if (it == 0L) "Нет" else "#$it · ${keys[it].orEmpty()}" }) { v["key_id"] = it.toString() }
        }
        TextButton(onClick = { nested = ServerKind.KEY }) { Text(ServerKind.KEY.createTitle) }
    }
    val modes = if (transport == "ssh") listOf("template","cmd") else listOf("template")
    Pick("Использовать *",v.getValue("mode"),modes,{ if (it == "cmd") "Команду" else "Шаблон" }) { v["mode"] = it }
    if (v["mode"] == "cmd") ContentField("Команда *",v["cmd"].orEmpty(),false) { v["cmd"] = it }
    else TemplatePicker(connection,"Шаблон *",v["template_id"].orEmpty()) { v["template_id"] = it }
    ContentField("Настройки",extra,true,change = edit)
    if (action == ServerAction.EDIT && source != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (transport == "mail") TextButton(onClick = { diagnostic = ServerAction.MAIL }) { Text("TEST MAIL") }
            if (transport == "ssh") {
                TextButton(enabled = source.sshTestIssue == null, onClick = { diagnostic = ServerAction.SSH }) { Text("TEST SSH") }
                if (v["mode"] == "template") TextButton(onClick = { diagnostic = ServerAction.INIT }) { Text("INIT") }
            }
        }
        if (transport == "ssh") source.sshTestIssue?.let { Caption(it) }
        diagnostic?.let { test ->
            var request by remember { mutableStateOf<ServerChange?>(null) }
            RecordForm(connection,test.title,false,false,{ diagnostic = null },{
                pipeline = request?.resultId
                notice = it
                diagnostic = null
            },{
                ServerChange(ServerKind.SERVER,test,source,v,extra).also { request = it }
            }) {
                Text(when (test) {
                    ServerAction.MAIL -> "SHM поставит тестовое письмо в очередь."
                    ServerAction.INIT -> "Выполнить шаблон на сервере? Действие может изменить его состояние."
                    else -> "Проверить подключение по SSH командой uname? Не меняйте шаблон сервера до завершения проверки."
                })
                Caption("Настройки формы не сохранятся.")
            }
        }
        pipeline?.let { TaskConsole(connection,it) { pipeline = null } }
    }
    if (notice.isNotBlank()) Caption(notice)
}

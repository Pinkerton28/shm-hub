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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun PeopleActions(connection: ShmConnection, record: ClientRecord, changed: (String) -> Unit) {
    var removing by remember { mutableStateOf<Boolean?>(null) }
    val kind = if (record is ProfileAccount) PeopleKind.ACCOUNT else PeopleKind.PERSONAL
    if (record.owner == null) return
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        HubAction({ removing = false },Modifier.weight(1f),enabled = !connection.busy) { Text("Изменить") }
        HubAction({ removing = true },Modifier.weight(1f),danger = true,enabled = !connection.busy) { Text("Удалить") }
    }
    removing?.let { delete ->
        PeopleForm(connection,kind,record.owner,record,delete,{ removing = null },changed)
    }
}

@Composable
internal fun PeopleForm(connection: ShmConnection, kind: PeopleKind, owner: Long?, record: ClientRecord?,
                        delete: Boolean, close: () -> Unit, done: (String) -> Unit) {
    val account = record as? ProfileAccount
    val personal = record as? PersonalRecord
    val create = record == null
    val title = when {
        create -> kind.title
        account != null -> if (delete) "Удаление аккаунта" else "Аккаунт"
        else -> if (delete) "Удаление профиля" else "Персональные данные"
    }
    var selected by remember { mutableStateOf(owner) }
    var picking by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<PeopleChange?>(null) }
    var token by remember { mutableStateOf<String?>(null) }
    val v = remember {
        mutableStateMapOf("type" to (account?.type ?: "login"),"gid" to account?.group?.toString().orEmpty(),
            "ips" to account?.ips.orEmpty().joinToString(", "),"verified" to if (account?.verified == "Да") "1" else "0")
    }
    var extra by remember { mutableStateOf(personal?.document ?: accountExtra(account)) }
    val secret = token
    if (secret != null) {
        IssuedToken(secret) { token = null; done("Токен создан") }
        return
    }
    RecordForm(connection,title,delete,create,close,{ message ->
        token = request?.takeToken()
        if (token == null) done(message)
    },{
        PeopleChange(kind,selected,account,personal,delete=delete,values=v,extra=extra).also { request = it }
    }) {
        if (kind != PeopleKind.USER) {
            Group {
                val value = selected?.let { "#$it" } ?: "Выберите пользователя"
                if (!delete && (owner == null || account != null))
                    Item("Пользователь *",value) { picking = true }
                else FieldRow("Пользователь",value)
                if (account != null) FieldRow(account.typeName,account.login)
                if (personal != null) FieldRow("ID",personal.id)
            }
            if (picking) SelectRecordUser(connection,title,{ picking = false }) { selected = it; picking = false }
        }
        if (delete) {
            if (account != null) Text("SHM очистит основной логин пользователя даже при удалении дополнительного аккаунта.",color = colors.error)
        } else when (kind) {
            PeopleKind.USER -> {
                HubField(v["full_name"].orEmpty(),{ v["full_name"] = it },label = "Полное имя")
                HubField(v["login"].orEmpty(),{ v["login"] = it.trim() },label = "Логин")
                PasswordInputs(v,false)
                PeopleGroupPicker(connection,v)
            }
            PeopleKind.PERSONAL -> ContentField("Данные",extra,true) { extra = it }
            PeopleKind.ACCOUNT -> {
                val type = v.getValue("type")
                if (create) {
                    Pick("Тип",type,accountTypes.keys.toList(),{ accountTypes.getValue(it) }) { choice ->
                        v["type"] = choice
                        if (choice != type) { v.remove("login"); v.remove("ttl") }
                    }
                    if (type == "token") Pick("Срок действия",v["ttl"].orEmpty(),tokenTimes.keys.toList(),
                        { tokenTimes.getValue(it) }) { v["ttl"] = it }
                    else HubField(v["login"].orEmpty(),{ v["login"] = it },label = "Аккаунт *")
                }
                if (type in loginTypes || type == "token") PeopleGroupPicker(connection,v)
                if (account != null && type == "token") Caption(account.expires)
                HubField(v["ips"].orEmpty(),{ v["ips"] = it },label = "Разрешенные IP",
                    placeholder = { Text("1.2.3.4 или 10.0.0.0/8") },singleLine = false)
                if (account != null && type in loginTypes) {
                    if (type != "login") Flag("Верифицирован",v["verified"] == "1") {
                        v["verified"] = if (it) "1" else "0"
                    }
                    if (!account.primary || account.owner != selected) Flag("Сделать основным логином",v["primary"] == "1") {
                        v["primary"] = if (it) "1" else "0"
                    }
                    var setPassword by remember { mutableStateOf(v["password"] != null) }
                    Flag("Установить пароль",setPassword) {
                        setPassword = it
                        if (!it) { v.remove("password"); v.remove("repeat") }
                    }
                    if (setPassword) PasswordInputs(v,true)
                }
                ContentField("Settings",extra,true) { extra = it }
            }
            else -> Unit
        }
    }
}

@Composable
private fun PeopleGroupPicker(connection: ShmConnection, v: MutableMap<String,String>) {
    CardData(connection,0,0,fetch = { it.profileGroups() }) { choices ->
        Pick("Группа",v["gid"].orEmpty(),listOf("") + choices.keys,{ id ->
            if (id.isBlank()) "По умолчанию" else choices[id] ?: "#$id"
        }) { v["gid"] = it }
    }
}

@Composable
private fun PasswordInputs(v: MutableMap<String,String>, repeat: Boolean) {
    var visible by remember { mutableStateOf(false) }
    for (key in if (repeat) listOf("password","repeat") else listOf("password")) {
        HubField(v[key].orEmpty(),{ v[key] = it },label = if (key == "password") "Пароль" else "Подтвердите пароль",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,autoCorrectEnabled = false),
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation())
    }
    Flag("Показать пароль",visible) { visible = it }
    TextButton(onClick = {
        val password = generateUserPassword()
        v["password"] = password
        if (repeat) v["repeat"] = password
        visible = true
    }) { Text("Сгенерировать пароль") }
}

@Composable
private fun IssuedToken(token: String,close: () -> Unit) {
    val context = LocalContext.current
    var notice by remember { mutableStateOf("") }
    HubOverlay("Токен",close,bottom = true,secure = true) {
        Caption("Скопируйте токен. Повторно он показан не будет.")
        Text(token)
        HubAction({
            notice = runCatching {
                val clip = ClipData.newPlainText("Токен",token)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                "Токен скопирован"
            }.getOrDefault("Ошибка копирования")
        },Modifier.fillMaxWidth()) { Text("Скопировать") }
        if (notice.isNotBlank()) Caption(notice)
        TextButton(onClick = close) { Text("Готово") }
    }
}

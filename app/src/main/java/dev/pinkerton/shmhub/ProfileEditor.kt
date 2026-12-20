package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ProfileEditor(user: UserProfile, connection: ShmConnection, close: () -> Unit, saved: () -> Unit) {
    val edit = user.edit
    val values = remember(edit) { mutableStateMapOf<String,String>().apply { putAll(edit.values) } }
    var groups by remember(edit) { mutableStateOf<Map<String,String>>(emptyMap()) }
    var review by remember(edit) { mutableStateOf<ProfileChange?>(null) }
    var validation by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var json by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val dirty = values.any { (key,value) -> value != edit.values[key] }
    val saving = submitted && connection.busy
    val problem = if (submitted && !saving) connection.error else validation
    fun update(field: String, text: String) {
        values[field] = text
        submitted = false
        validation = ""
    }
    fun leave() {
        when {
            saving -> return
            review != null -> review = null
            dirty -> discard = true
            else -> close()
        }
    }
    HubOverlay("Пользователь #${user.id}", ::leave, bottom = false, secure = true, footer = {
        HorizontalDivider(color = colors.surfaceVariant)
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (problem.isNotBlank()) Text(problem, Modifier.padding(12.dp), color = colors.error)
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubAction(::leave,Modifier.weight(1f),secondary = true,enabled = !saving) {
                Text(if (review == null) "Отмена" else "Назад")
            }
            HubAction({
                focus.clearFocus()
                val change = review
                if (change == null) {
                    try {
                        review = prepareProfileChange(edit,values.toMap(),groups)
                        validation = ""
                    } catch (e: IllegalArgumentException) {
                        validation = e.message?.takeIf { it.any { c -> c in 'А'..'я' } } ?: "Проверьте значения полей"
                    }
                } else {
                    submitted = true
                    connection.saveProfile(change,saved)
                }
            },Modifier.weight(1.3f), enabled = !connection.busy && dirty) {
                Text(if (saving) "Сохранение…" else if (review == null) "Проверить" else "Сохранить")
            }
        }
    }) {
        Caption(connection.server?.origin().orEmpty())
        val change = review
        if (change != null) {
            Group {
                FieldRow("ID",user.id.toString())
                FieldRow("Логин",user.login)
                FieldRow("Полное имя",user.name)
            }
            Label("Изменения")
            Group { change.changes.forEach { (label,text) -> Item(label,text) } }
            change.warnings.forEach { Text(it,color = colors.error) }
        } else {
            @Composable
            fun input(field: String, label: String, type: KeyboardType = KeyboardType.Text,
                      multiline: Boolean = false) {
                HubField(values[field].orEmpty(), { update(field,it) }, label = label,
                    keyboardOptions = KeyboardOptions(keyboardType = type,autoCorrectEnabled = false),
                    singleLine = !multiline,code = field == "settings",
                    placeholder = if (field == autoLimit) ({ Text("Без ограничения") }) else null)
            }
            @Composable
            fun toggle(field: String, label: String) {
                Flag(label,values[field].toBoolean()) { update(field,it.toString()) }
            }
            Label("Основная информация")
            input("full_name","Полное имя")
            Group {
                FieldRow("Логин",user.login)
                FieldRow("ID",user.id.toString())
            }
            input("phone","Телефон",KeyboardType.Phone)
            if (values["phone"] != edit.values["phone"]) Caption("Новый номер добавится к аккаунтам пользователя.")
            input("partner_id","ID агента",KeyboardType.Number)
            if (user.settings != null) input(partnerPercent,"Партнерский %",KeyboardType.Decimal)
            input("comment","Комментарий",multiline = true)
            CardData(connection,user.id,0,fetch = { it.profileGroups() }) { choices ->
                LaunchedEffect(choices) { groups = choices }
                Pick("Группа",values["gid"].orEmpty(),choices.keys.toList(),
                    { choices[it] ?: user.group.ifBlank { "Не задана" } }) { update("gid",it) }
            }
            if (user.id != 1L) toggle("block","Заблокирован")
            Label("Финансы")
            Group {
                FieldRow("Баланс",user.balance)
                FieldRow("Бонусы",user.bonus)
            }
            input("discount","Скидка %",KeyboardType.Number)
            toggle("can_overdraft","Безлимит")
            if (!values["can_overdraft"].toBoolean()) input("credit","Кредит",KeyboardType.Decimal)
            if (user.settings != null) {
                toggle(autoEnabled,"Автоплатежи")
                if (values[autoEnabled].toBoolean()) input(autoLimit,"Ограничение автоплатежа",KeyboardType.Decimal)
                Group {
                    Item("Настройки (JSON)",value = if (json) "Свернуть" else "Открыть") { json = !json }
                }
                if (json) {
                    Caption("Скрытые поля остаются без изменений.")
                    input("settings","Настройки (JSON)",multiline = true)
                }
            } else Caption("Настройки недоступны")
        }
    }
    if (discard) Form("Отменить изменения?", "Не сохранять", { discard = false }, close, bottom = true) {
        Text("Пользователь #${user.id}")
    }
}

package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsEditor(form: ConfigEdit, connection: ShmConnection, close: () -> Unit, saved: () -> Unit) {
    val values = remember(form) { mutableStateMapOf<String,String>() }
    val dirty = form.fields.any { (values[it.path] ?: it.initial) != it.initial }
    var review by remember { mutableStateOf<ConfigChange?>(null) }
    var problem by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val saving = submitted && connection.busy
    val error = if (submitted && !saving) connection.error else problem
    val panel = connection.server?.origin().orEmpty()
    val focus = LocalFocusManager.current
    fun leave() {
        when {
            saving -> return
            review != null -> review = null
            dirty -> discard = true
            else -> close()
        }
    }
    HubOverlay(form.title, ::leave, bottom = false, secure = true, footer = {
        HorizontalDivider(color = colors.surfaceVariant)
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error,Modifier.padding(horizontal = 16.dp,vertical = 8.dp),color = colors.error)
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubAction(::leave,Modifier.weight(1f),secondary = true,enabled = !saving) {
                Text(if (review == null) "Отмена" else "Назад")
            }
            HubAction({
                focus.clearFocus()
                val change = review
                if (change == null) {
                    try {
                        review = configChange(form, values)
                        problem = ""
                    } catch (e: IllegalArgumentException) {
                        problem = e.message?.takeIf { it.any { c -> c in 'А'..'я' } } ?: "Проверьте значения полей"
                    }
                } else {
                    submitted = true
                    connection.saveSettings(change, saved)
                }
            },Modifier.weight(1.3f),enabled = dirty && !connection.busy) {
                Text(if (saving) "Сохранение…" else if (review == null) "Проверить" else "Сохранить")
            }
        }
    }) {
        Caption(panel)
        val change = review
        if (change == null) {
            for (field in form.fields) key(field.path) {
                val value = values[field.path] ?: field.initial
                val update: (String) -> Unit = {
                    values[field.path] = it
                    problem = ""
                    submitted = false
                }
                when {
                    form.key == "telegram" && field.path.endsWith(".template_id") ->
                        CardData(connection,0,0,fetch = { it.templateNames() }) { names ->
                            Pick(field.label,value,listOf("") + names,{ it.ifBlank { "Не указан" } },update)
                        }
                    field.choices.isNotEmpty() -> Pick(field.label,value,field.choices.keys.toList(),
                        { field.choices[it] ?: it },update)
                    field.kind == ConfigKind.FLAG -> Flag(field.label,value=="true") { update(it.toString()) }
                    else -> {
                        val secret = field.kind == ConfigKind.SECRET
                        val multiline = field.kind in listOf(ConfigKind.MULTILINE,ConfigKind.JSON)
                        HubField(value,update,label = field.label,code = multiline,singleLine = !multiline,
                            placeholder = when {
                                secret -> ({ Text("Оставить без изменения") })
                                field.kind == ConfigKind.AMOUNT -> ({ Text("Без ограничения") })
                                else -> null
                            },
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = when (field.kind) {
                                ConfigKind.NUMBER -> KeyboardType.Number
                                ConfigKind.AMOUNT,ConfigKind.PERCENT -> KeyboardType.Decimal
                                ConfigKind.URL -> KeyboardType.Uri
                                ConfigKind.SECRET -> KeyboardType.Password
                                else -> KeyboardType.Text
                            }),
                            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
                        if (form.key == "telegram" && field.path.endsWith(".secret"))
                            TextButton(onClick = { update(webhookSecret()) }) { Text("Сгенерировать") }
                        if (field.kind == ConfigKind.LIST) Caption("Значения через запятую")
                        if (field.kind == ConfigKind.JSON) Caption("Скрытые поля остаются без изменений.")
                    }
                }
            }
        } else {
            Label("Изменения")
            Group {
                for (field in form.fields) {
                    val value = values[field.path] ?: field.initial
                    if (value == field.initial) continue
                    if (field.kind == ConfigKind.JSON) {
                        for (path in change.labels) Item(path)
                    } else {
                        fun display(v: String): String = when {
                            v.isEmpty() -> if (field.kind == ConfigKind.AMOUNT) "Без ограничения" else "Пусто"
                            field.kind == ConfigKind.FLAG -> if (v == "true") "Да" else "Нет"
                            else -> field.choices[v] ?: v
                        }
                        Item(field.label, if (field.kind == ConfigKind.SECRET) "Новое значение"
                            else "${display(field.initial)} → ${display(value)}")
                    }
                }
            }
            Caption("Изменения применятся ко всей панели $panel.")
        }
    }
    if (discard) Form("Отменить изменения?", "Не сохранять", { discard = false }, close, bottom = true) {
        Text(form.title)
    }
}

package dev.pinkerton.shmhub

import org.json.JSONObject
import org.json.JSONTokener

internal val profileColumns = setOf("full_name", "phone", "partner_id", "comment", "gid", "block",
    "discount", "credit", "can_overdraft")
internal const val partnerPercent = "partner.income_percent"
internal const val autoEnabled = "auto_payments.enabled"
internal const val autoLimit = "auto_payments.withdraw.max_amount"

internal class ProfileEdit(
    val id: Long, val login: String, val values: Map<String, String>, val settingsVersion: String?
)

internal class ProfileChange(
    val edit: ProfileEdit, val columns: JSONObject, val settingsPatch: JSONObject,
    val changes: List<Pair<String,String>>, val warnings: List<String>
)

internal fun profileEdit(row: JSONObject): ProfileEdit {
    val id = row.field("user_id").toLong()
    val settings = row.parsedSettings()
    val auto = settings?.child("auto_payments")
    val values = buildMap {
        for (field in profileColumns) {
            if (field == "block" && id == 1L) continue
            val v = if (row.isNull(field)) "" else row.optString(field)
            put(field, when (field) {
                "block", "can_overdraft" -> (v.yesNo() == "Да").toString()
                "partner_id" -> v.takeUnless { it == "0" }.orEmpty()
                else -> v
            })
        }
        if (settings != null) {
            put(partnerPercent,settings.child("partner").field("income_percent"))
            put(autoEnabled,(auto?.field("enabled")?.yesNo() != "Нет").toString())
            put(autoLimit,auto?.child("withdraw")?.field("max_amount").orEmpty())
            put("settings",(protect(settings) as JSONObject).toString(2))
        }
    }
    return ProfileEdit(id,row.field("login"),values,settings?.let(::configVersion))
}

private fun moneyInput(value: String, label: String, percent: Boolean = false): Number {
    val amount = value.trim().replace(',','.').toBigDecimalOrNull()
    require(amount != null && amount.signum() >= 0 && amount.stripTrailingZeros().scale() <= 2 &&
        amount <= (if (percent) "100" else "99999999.99").toBigDecimal()) { "Проверьте поле «$label»" }
    return amount
}

private fun JSONObject.assign(path: String, value: Any) {
    val parts = path.split('.')
    var cursor = this
    for (name in parts.dropLast(1)) cursor = cursor.optJSONObject(name) ?: JSONObject().also { cursor.put(name,it) }
    cursor.put(parts.last(),value)
}

internal fun prepareProfileChange(
    edit: ProfileEdit, draft: Map<String,String>, groups: Map<String,String>
): ProfileChange {
    val columns = JSONObject()
    val changes = mutableListOf<Pair<String,String>>()
    val warnings = mutableListOf<String>()
    val old = edit.values
    val diff = draft.filter { (k,v) -> old[k] != v }
    require(diff.keys.all { it in old }) { "Недоступное поле" }
    val jsonPaths = mutableListOf<String>()
    val removed = mutableSetOf<String>()
    val settings = diff["settings"]?.let { text ->
        val next = try {
            val parser = JSONTokener(text)
            val parsed = parser.nextValue() as JSONObject
            require(parser.nextClean() == 0.toChar())
            parsed
        } catch (_: Exception) { throw IllegalArgumentException("Проверьте Настройки (JSON)") }
        jsonChanges(JSONObject(old.getValue("settings")),next,jsonPaths,removals = removed)
    } ?: JSONObject()
    for ((key,field,label) in listOf(Triple("partner","income_percent","Партнерский %"),
        Triple("auto_payments","withdraw","Ограничение автоплатежа"))) {
        if (settings.has(key) && !settings.isNull(key)) {
            val obj = settings.optJSONObject(key) ?: throw IllegalArgumentException("Проверьте раздел $key")
            if (key == "partner" && obj.has(field) && !obj.isNull(field)) moneyInput(obj.field(field),label,true)
            if (key == "auto_payments") {
                if (obj.has("enabled") && !obj.isNull("enabled")) require(obj.field("enabled").yesNo().isNotBlank()) {
                    "Проверьте значение auto_payments.enabled"
                }
                if (obj.has(field) && !obj.isNull(field)) {
                    val limits = obj.optJSONObject(field) ?: throw IllegalArgumentException("Проверьте раздел $key.$field")
                    if (limits.has("max_amount") && !limits.isNull("max_amount"))
                        moneyInput(limits.field("max_amount"),label)
                }
            }
        }
    }
    for ((field,input) in diff) {
        fun show(label: String, format: (String) -> String = { it.ifBlank { "Нет" } }) {
            changes += label to "${format(old.getValue(field))} → ${format(input)}"
        }
        if (field in listOf(partnerPercent,autoEnabled,autoLimit)) {
            require(jsonPaths.none { it == field || field.startsWith("$it.") || it.startsWith("$field.") }) {
                "Одно поле изменено и в форме, и в JSON. Оставьте одно изменение."
            }
        }
        when (field) {
            "full_name", "comment" -> {
                require(input.codePointCount(0,input.length) <= 255) { "Не больше 255 символов" }
                columns.put(field,if (input.isBlank() && field == "comment") JSONObject.NULL else input)
                show(if (field == "full_name") "Полное имя" else "Комментарий")
            }
            "phone" -> {
                val digits = input.filter { it in '0'..'9' }
                require(digits.isNotEmpty() && input.matches(Regex("""\+?[0-9 ()-]+""")) && digits.length <= 32) {
                    "Введите один номер телефона. Удаление номера выполняется в аккаунтах."
                }
                columns.put(field,digits)
                changes += "Телефон" to "+$digits"
                warnings += "SHM добавит номер как аккаунт. Прежние номера останутся."
            }
            "partner_id" -> {
                val id = input.toLongOrNull()
                require(input.isBlank() || id != null && id in 1..Int.MAX_VALUE.toLong() && id != edit.id) {
                    "Проверьте ID агента"
                }
                columns.put(field,id ?: JSONObject.NULL)
                show("ID агента")
            }
            "gid" -> {
                require(input in groups && input.toLongOrNull() != null) { "Выберите группу из списка SHM" }
                columns.put(field,input.toLong())
                show("Группа") { groups[it] ?: "#$it" }
                warnings += "Смена группы меняет права пользователя."
            }
            "block","can_overdraft" -> {
                require(field != "block" || edit.id != 1L) { "Блокировка недоступна" }
                val enabled = input.toBooleanStrict()
                columns.put(field,if (enabled) 1 else 0)
                show(if (field == "block") "Заблокирован" else "Безлимит") { it.yesNo() }
                if (field == "block" && enabled) warnings += "Блокировка завершит сеансы пользователя."
            }
            "discount" -> {
                val n = input.ifBlank { "0" }.toIntOrNull()
                require(n != null && n in 0..100) { "Скидка должна быть целым числом от 0 до 100" }
                columns.put(field,n)
                show("Скидка %") { it.ifBlank { "0" } }
            }
            "credit" -> {
                val n = moneyInput(input.ifBlank { "0" },"Кредит")
                columns.put(field,n)
                show("Кредит") { it.ifBlank { "0" } }
                if (n.toDouble() > 0) warnings += "SHM может запустить событие изменения кредита."
            }
            partnerPercent -> {
                settings.assign(field,if (input.isBlank()) JSONObject.NULL else moneyInput(input,"Партнерский %",true))
                show("Партнерский %")
            }
            autoEnabled -> {
                settings.assign(field,input.toBooleanStrict())
                show("Автоплатежи") { if (it.toBoolean()) "Включены" else "Отключены" }
            }
            autoLimit -> {
                settings.assign(field,if (input.isBlank()) JSONObject.NULL else moneyInput(input,"Ограничение автоплатежа"))
                show("Ограничение автоплатежа") { it.ifBlank { "Без ограничения" } }
            }
            "settings" -> jsonPaths.forEach { changes += "Настройки (JSON)" to if (it in removed) "Удалить $it" else it }
            else -> throw IllegalArgumentException("Недоступное поле")
        }
    }
    require(columns.length() + settings.length() > 0) { "Нет изменений" }
    return ProfileChange(edit,columns,settings,changes,warnings)
}

internal fun mergeUserSettings(target: JSONObject, patch: JSONObject) {
    for (key in patch.keys()) {
        val value = patch.get(key)
        when {
            value == JSONObject.NULL -> target.remove(key)
            value is JSONObject -> {
                if (!target.isNull(key) && target.optJSONObject(key) == null)
                    throw ConnectionIssue.Failure("Структура настроек изменилась")
                val child = target.optJSONObject(key) ?: JSONObject()
                mergeUserSettings(child,value)
                target.put(key,child)
            }
            else -> target.put(key,value)
        }
    }
}

internal fun saveUserProfile(change: ProfileChange, fetch: (Long) -> JSONObject, write: (JSONObject) -> Unit): JSONObject {
    val edit = change.edit
    require(edit.id > 0 && change.columns.keys().asSequence().all { it in profileColumns })
    require(edit.id != 1L || !change.columns.has("block"))
    val before = fetch(edit.id)
    val current = profileEdit(before)
    val keys = change.columns.keys().asSequence().toList()
    if (edit.id != current.id || current.login != edit.login || keys.any { edit.values[it] != current.values[it] } ||
        change.settingsPatch.length() > 0 && edit.settingsVersion != current.settingsVersion) {
        throw ConnectionIssue.Failure("Карточка изменилась. Обновите данные и проверьте правки.")
    }
    val body = JSONObject(change.columns.toString()).put("user_id", edit.id)
    // POST пользователя заменяет settings целиком. Восстанавливаем скрытые поля только из свежего ответа.
    if (change.settingsPatch.length() > 0) {
        val settings = before.parsedSettings() ?: throw ConnectionIssue.Failure("Не удалось прочитать настройки")
        mergeUserSettings(settings, change.settingsPatch)
        body.put("settings",settings)
    }
    require(body.length() > 1)
    try {
        write(body)
        val saved = fetch(edit.id)
        val verified = keys.all { key ->
            val value = body.get(key)
            when {
                key == "phone" -> saved.field("phone").split(',').any { number ->
                    number.filter(Char::isDigit) == value.toString()
                }
                value == JSONObject.NULL -> saved.isNull(key) || saved.field(key).isBlank()
                value is Number -> saved.field(key).toBigDecimalOrNull()?.compareTo(value.toString().toBigDecimal()) == 0
                else -> saved.opt(key) == value
            }
        }
        if (saved.field("user_id").toLongOrNull() != edit.id || !verified ||
            body.has("settings") && saved.parsedSettings()?.let(::configVersion) != configVersion(body.getJSONObject("settings")))
            throw ConnectionIssue.Failure("SHM не подтвердил все изменения. Обновите карточку перед повтором.")
        return saved
    } catch (e: ConnectionIssue) {
        throw e
    } catch (_: Exception) {
        throw ConnectionIssue.Failure("Не удалось подтвердить сохранение. Проверьте карточку перед повтором.")
    }
}

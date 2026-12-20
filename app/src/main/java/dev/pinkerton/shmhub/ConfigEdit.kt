package dev.pinkerton.shmhub

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal enum class ConfigKind { TEXT, MULTILINE, FLAG, NUMBER, AMOUNT, PERCENT, URL, SECRET, LIST, JSON }

internal class ConfigField(
    val path: String, val label: String, val initial: String, val kind: ConfigKind,
    val choices: Map<String,String> = emptyMap()
)

internal class ConfigEdit(
    val key: String, val title: String, val version: String?, val fields: List<ConfigField>
)

internal class ConfigChange(
    val edit: ConfigEdit, val patch: JSONObject, val labels: List<String>
)

private fun canonicalJson(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
        JSONObject.quote(it) + ":" + canonicalJson(value.opt(it))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.opt(it)) }
    is String -> JSONObject.quote(value)
    is Number -> value.toString().toBigDecimal().stripTrailingZeros().toPlainString()
    else -> value.toString()
}

internal fun configVersion(value: JSONObject): String =
    MessageDigest.getInstance("SHA-256").digest(canonicalJson(value).toByteArray()).joinToString("") { "%02x".format(it) }

private fun JSONObject.lookup(path: String): Any? {
    var current: Any? = this
    for (part in path.split('.')) current = (current as? JSONObject)?.opt(part)
    return current.takeUnless { it == JSONObject.NULL }
}

private fun JSONObject.writePath(path: String, value: Any) {
    val parts = path.split('.')
    var cursor = this
    for (part in parts.dropLast(1)) {
        cursor = cursor.optJSONObject(part) ?: JSONObject().also { cursor.put(part,it) }
    }
    cursor.put(parts.last(), value)
}

internal class FieldSet(private val source: JSONObject) {
    val fields = mutableListOf<ConfigField>()
    fun add(path: String, label: String, kind: ConfigKind = ConfigKind.TEXT, default: String = "",
            choices: Map<String,String> = emptyMap()) {
        val raw = source.lookup(path)
        val value = when {
            kind == ConfigKind.SECRET -> ""
            raw == null -> default
            kind == ConfigKind.FLAG -> (raw.toString().yesNo() == "Да").toString()
            kind == ConfigKind.LIST && raw is JSONArray ->
                (0 until raw.length()).joinToString(", ") { raw.optString(it) }
            kind == ConfigKind.URL && (raw.toString().contains('?') || raw.toString().contains('@')) -> ""
            else -> raw.toString()
        }
        fields += ConfigField(path, label, value, kind, choices)
    }
    fun flag(path: String, label: String, default: Boolean = false) =
        add(path,label,ConfigKind.FLAG,default.toString())
}

private fun ConfigField.convert(input: String): Any {
    val text = if (kind == ConfigKind.SECRET || kind == ConfigKind.MULTILINE) input else input.trim()
    require(text != "Скрыто") { "Нельзя сохранить маску вместо значения" }
    if (choices.isNotEmpty()) require(text in choices) { "Выберите значение поля «$label»" }
    if (path == "name") require(text.isNotBlank()) { "Введите название компании" }
    if (path == "from" && text.isNotEmpty())
        require(text.matches(Regex("""[^@\s]+@[^@\s]+"""))) { "Проверьте email отправителя" }
    if (path.endsWith(".chat_id") && text.isNotEmpty())
        require(text.toLongOrNull() != null || text.matches(Regex("@[a-zA-Z0-9_]+"))) { "Проверьте chat_id" }
    if (path == "rp_id" && text.isNotEmpty()) require(runCatching {
        serverAddress(text).host == text.lowercase()
    }.getOrDefault(false)) { "Укажите домен без протокола и пути" }
    if (kind == ConfigKind.MULTILINE && text.isNotBlank() && path.endsWith(".message")) {
        val expected = if (path.startsWith("email_verify.")) "code" else "link"
        require(Regex("""\{\{\s*$expected\s*\}\}""").containsMatchIn(text)) {
            "В поле «$label» нужна переменная {{ $expected }}"
        }
    }
    return when (kind) {
        ConfigKind.FLAG -> text.toBooleanStrict()
        ConfigKind.NUMBER -> {
            val n = text.toLongOrNull()
            require(n != null && n >= 0 && (path != "server_gid" || n > 0)) { "Проверьте поле «$label»" }
            n
        }
        ConfigKind.AMOUNT, ConfigKind.PERCENT -> {
            if (text.isEmpty() && kind == ConfigKind.AMOUNT) return JSONObject.NULL
            val n = text.replace(',', '.').toBigDecimalOrNull()
            require(n != null && n.signum() >= 0 && n.scale() in 0..6 && n.precision() <= 16 &&
                (kind != ConfigKind.PERCENT || n <= 100.toBigDecimal())) { "Проверьте поле «$label»" }
            n
        }
        ConfigKind.URL -> {
            val url = text.toHttpUrlOrNull()
            require(text.isEmpty() || (url != null && url.username.isEmpty() && url.password.isEmpty())) {
                "Проверьте адрес в поле «$label»"
            }
            text
        }
        ConfigKind.LIST -> JSONArray((listOf("email") + text.split(',').map(String::trim).filter(String::isNotEmpty)).distinct())
        ConfigKind.JSON -> error("Ожидалось отдельное поле")
        else -> text
    }
}

private fun masked(value: Any?): Boolean = when (value) {
    is JSONObject -> value.keys().asSequence().any { it == "Скрыто" || masked(value.opt(it)) }
    is JSONArray -> (0 until value.length()).any { masked(value.opt(it)) }
    else -> value == "Скрыто"
}

internal fun jsonChanges(old: JSONObject, next: JSONObject, labels: MutableList<String>, prefix: String = "",
                         removals: MutableSet<String>? = null): JSONObject {
    val result = JSONObject()
    for (key in (old.keys().asSequence() + next.keys().asSequence()).distinct()) {
        val before = old.opt(key)
        val after = next.opt(key)
        if (old.has(key) && next.has(key) && canonicalJson(before) == canonicalJson(after)) continue
        val path = prefix + key
        require(key.isNotBlank() && key != "Скрыто") { "Недопустимый ключ" }
        if (before is JSONObject && after is JSONObject) {
            val nested = jsonChanges(before, after, labels, "$path.", removals)
            if (nested.length() > 0) result.put(key,nested)
        } else {
            require(!masked(before) && !masked(after)) { "Скрытые поля менять через JSON нельзя" }
            if (!next.has(key) && removals != null) {
                result.put(key,JSONObject.NULL)
                labels += path
                removals += path
                continue
            }
            require(next.has(key) && after != JSONObject.NULL) { "Удаление через JSON отключено. Сохраните все исходные поля." }
            require(before !is JSONObject && (after !is JSONObject || after.length() > 0)) {
                "Нельзя заменить раздел целиком"
            }
            result.put(key,after)
            labels += path
        }
    }
    return result
}

internal fun configChange(edit: ConfigEdit, values: Map<String,String>): ConfigChange {
    val labels = mutableListOf<String>()
    var patch = JSONObject()
    for (field in edit.fields) {
        val input = values[field.path] ?: field.initial
        if (input == field.initial) continue
        if (field.kind == ConfigKind.JSON) {
            val parsed = try {
                val reader = org.json.JSONTokener(input)
                val result = reader.nextValue() as JSONObject
                require(reader.nextClean() == 0.toChar())
                result
            } catch (_: Exception) { throw IllegalArgumentException("Проверьте JSON") }
            patch = jsonChanges(JSONObject(field.initial), parsed, labels)
        } else {
            patch.writePath(field.path,field.convert(input))
            labels += field.label
        }
    }
    require(patch.length() > 0) { "Нет изменений" }
    return ConfigChange(edit,patch,labels)
}

internal fun currentConfig(reply: JSONObject, key: String): JSONObject? {
    val rows = reply.optJSONArray("data") ?: throw ConnectionIssue.Failure("Не удалось проверить настройки")
    val matches = rows.objects().filter { it.field("key") == key }
    if (matches.isEmpty()) return null
    return matches.singleOrNull()?.parsedSettings("value")
        ?: throw ConnectionIssue.Failure("Не удалось прочитать текущее значение")
}

internal fun matchesPatch(actual: JSONObject, patch: JSONObject): Boolean = patch.keys().asSequence().all { name ->
    val value = patch.opt(name)
    val observed = actual.opt(name)
    when {
        value == JSONObject.NULL -> actual.isNull(name)
        value is JSONObject -> observed is JSONObject && matchesPatch(observed,value)
        value is Boolean -> observed?.toString()?.yesNo() == value.toString().yesNo()
        value is Number -> observed?.toString()?.toBigDecimalOrNull()?.compareTo(value.toString().toBigDecimal()) == 0
        else -> canonicalJson(observed) == canonicalJson(value)
    }
}

internal fun saveConfiguration(change: ConfigChange, fetch: () -> JSONObject,
                               write: (String, String, JSONObject) -> Unit) {
    val key = change.edit.key
    require(key.matches(Regex("[a-zA-Z0-9_-]{1,128}")) && change.patch.length() > 0)
    val current = currentConfig(fetch(),key)
    if (current?.let(::configVersion) != change.edit.version)
        throw ConnectionIssue.Failure("Настройки изменились на сервере. Обновите раздел и проверьте значения.")
    try {
        if (current == null) write("PUT", "", JSONObject().put("key",key).put("value",change.patch))
        else write("POST",key,change.patch)
        val updated = currentConfig(fetch(),key)
        if (updated == null || !matchesPatch(updated,change.patch))
            throw ConnectionIssue.Failure("SHM не подтвердил изменения. Обновите раздел и проверьте значения.")
    } catch (e: ConnectionIssue) {
        throw e
    } catch (_: Exception) {
        throw ConnectionIssue.Failure("Не удалось подтвердить сохранение. Проверьте данные на сервере перед повтором.")
    }
}

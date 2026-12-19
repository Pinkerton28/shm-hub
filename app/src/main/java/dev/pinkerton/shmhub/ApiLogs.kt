package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private const val hidden = "Скрыто"
private val sensitiveName = Regex(
    """pass(word|wd|phrase)?|secret|token|credential|private|api.?key|auth.?key|sign(ature|ing)|bearer|session|cookie|authorization|backup.?codes?|recovery|otp|access.?key|hash|webhook_url|(^|[_-])(pin|code|jwt|auth|salt|pwd|key|cvv|card|cert|dsn|url|login|headers?|body|cmd)([_-]|$)""",
    RegexOption.IGNORE_CASE
)
private val sensitiveText = Regex(
    """(?i)(?:bearer|basic)\s+|-----BEGIN|://|eyJ[\w-]{8,}\.|\d{5,}:[\w-]{20,}|[A-Za-z0-9_+-]{32,}|(?:pass(?:word|wd)?|secret|token|session|cookie|api.?key|auth)\S{0,16}\s*[:=]"""
)

internal fun safePath(value: String): String {
    val clean = value.substringBefore('?').substringBefore('#')
    val path = if ("://" in clean) "/" + clean.substringAfter("://").substringAfter('/', "") else clean
    var hideNext = false
    return path.split('/').joinToString("/") { segment ->
        val mask = hideNext || sensitiveText.containsMatchIn(segment) || '%' in segment || '@' in segment
        hideNext = segment.lowercase() in setOf("token", "bot", "secret", "webhook", "password", "reset", "promo")
        if (mask && segment.isNotEmpty()) "…" else segment
    }
}

private fun cleaned(value: Any?, depth: Int = 0, restrict: Boolean = false): Any {
    if (depth > 32) return hidden
    return when (value) {
        null, JSONObject.NULL -> JSONObject.NULL
        is JSONObject -> JSONObject().apply {
            for (key in value.keys()) {
                val privateName = sensitiveText.containsMatchIn(key)
                val child = value.opt(key)
                put(if (privateName) hidden else key, when {
                    privateName || sensitiveName.containsMatchIn(key) -> hidden
                    child is String && key in setOf("filter","args","value") && child.trimStart().startsWith("{") ->
                        runCatching { cleaned(JSONObject(child), depth + 1, restrict) }.getOrDefault(hidden)
                    else -> cleaned(child, depth + 1, restrict)
                })
            }
        }
        is JSONArray -> JSONArray().apply {
            for (i in 0 until value.length()) put(cleaned(value.opt(i), depth + 1, restrict))
        }
        is String -> if (restrict || sensitiveText.containsMatchIn(value) ||
            value.trimStart().startsWith("{") || value.trimStart().startsWith("[")) hidden else value
        else -> value
    }
}

private fun readable(value: Any?): String = when (value) {
    is JSONObject -> value.toString(2)
    is JSONArray -> value.toString(2)
    else -> value?.toString().orEmpty()
}

private fun parseValue(value: Any?): Any? = when {
    value !is String -> value
    value.trimStart().startsWith("{") -> runCatching { JSONObject(value) }.getOrNull() ?: value
    value.trimStart().startsWith("[") -> runCatching { JSONArray(value) }.getOrNull() ?: value
    else -> value
}

internal fun safeSettingsJson(key: String, value: Any?): String {
    val known = key in setOf("api","cli","company","billing","mail","_shm","passkey","oauth2","telegram")
    val parsed = parseValue(value)
    if (!known && parsed !is JSONObject && parsed !is JSONArray) return hidden
    return readable(cleaned(parsed, restrict = !known))
}

internal class ApiLog(
    override val owner: Long?, val route: String, val method: String, val code: String, val time: String,
    val date: String, val ip: String, val description: String, val documents: Map<String, String>
) : ClientRecord {
    fun copyText(): String = buildString {
        appendLine(joinInfo(method, route))
        appendLine(joinInfo(date, code, time))
        owner?.let { appendLine("Пользователь #$it") }
        if (ip.isNotBlank()) appendLine("IP $ip")
        if (description.isNotBlank()) appendLine(description)
        for ((key, text) in documents) {
            appendLine(key)
            appendLine(text)
        }
    }.trimEnd()
}

private val standardLogFields = setOf("date","user_id","method","url","response_code","duration",
    "ip","response_error","descr","args")

internal fun JSONObject.apiLog(): ApiLog {
    val docs = linkedMapOf<String, String>()
    fun add(label: String, value: Any?) {
        if (value == null || value == JSONObject.NULL || value.toString().isBlank()) return
        val parsed = parseValue(value)
        docs[label] = if (parsed is String && label == "Аргументы") hidden else readable(cleaned(parsed))
    }
    add("Ошибка",opt("response_error"))
    add("Аргументы",opt("args"))
    val extra = JSONObject()
    for (name in keys()) if (name !in standardLogFields && !isNull(name)) extra.put(name,opt(name))
    if (extra.length() > 0) add("Прочее",extra)
    return ApiLog(field("user_id").toLongOrNull()?.takeIf { it > 0 },safePath(field("url")),field("method"),
        field("response_code"),field("duration").let { if (it.isBlank()) "" else "$it мс" },
        field("date"),field("ip"),cleaned(field("descr")).toString(),docs)
}

internal fun logStats(raw: JSONArray, total: Int): List<Pair<String,String>> {
    val urls = linkedMapOf<String,Int>()
    var sum = 0.0
    var measured = 0
    for (row in raw.objects()) {
        val url = row.field("url")
        if (url.isNotBlank()) urls[url] = (urls[url] ?: 0) + 1
        row.field("duration").toDoubleOrNull()?.takeIf { it.isFinite() }?.let {
            sum += it
            measured++
        }
    }
    val most = urls.maxByOrNull { it.value }
    val avg = if (urls.isEmpty()) 0.0 else urls.values.sum().toDouble() / urls.size
    return listOf("Всего запросов" to total.toString(), "Отслеживаемых URL" to urls.size.toString(),
        "Самый популярный" to (most?.let { joinInfo(it.value.toString(),safePath(it.key)) } ?: "Нет данных"),
        "В среднем на URL" to String.format(Locale.US,"%.1f",avg),
        "Среднее время ответа" to if (measured == 0) "Нет данных" else String.format(Locale.US,"%.0f мс",sum/measured))
}

internal fun safeTableText(value:Any?):String = readable(cleaned(parseValue(value)))

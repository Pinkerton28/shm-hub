package dev.pinkerton.shmhub

import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

internal sealed interface ClientRecord {
    val owner: Long?
    class Bonus(
        override val owner: Long?, val id: String, val date: String, val amount: String,
        val comment: String, val json: Boolean, val from: Long?
    ) : ClientRecord
    class Storage(
        override val owner: Long?, val name: String, val created: String, val service: Long?,
        val json: Boolean, val settings: String?
    ) : ClientRecord
    class Promo(
        override val owner: Long?, val code: String, val template: String, val created: String,
        val expire: String, val reusable: Boolean, val enabled: Boolean, val remaining: Long?,
        val used: String, val usedBy: Long?, val settings: String?, val expired: Boolean, val version: String = ""
    ) : ClientRecord {
        val redeemed get() = usedBy != null || used.isNotBlank()
        val state get() = when {
            redeemed -> "Использован"
            !enabled -> "Неактивен"
            expired -> "Истек"
            reusable && remaining == 0L -> "Исчерпан"
            else -> "Активен"
        }
    }
}

private fun JSONObject.raw(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONObject.positive(key: String) = raw(key).toLongOrNull()?.takeIf { it > 0 }
private fun JSONObject.timestamp(key: String) = raw(key).takeUnless { it.startsWith("0000-") || it == "0" }.orEmpty()

internal fun JSONObject.bonusRecord(): ClientRecord.Bonus {
    val text = raw("comment")
    val parsed = when {
        text.trimStart().startsWith("{") -> runCatching { JSONObject(text) }.getOrNull()
        text.trimStart().startsWith("[") -> runCatching { JSONArray(text) }.getOrNull()
        else -> null
    }
    val comment = when (parsed) {
        is JSONObject -> (protect(parsed) as JSONObject).toString(2)
        is JSONArray -> (protect(parsed) as JSONArray).toString(2)
        else -> text
    }
    return ClientRecord.Bonus(positive("user_id"), raw("id"), timestamp("date"),
        raw("amount").ifBlank { raw("bonus") }, comment, parsed != null,
        (parsed as? JSONObject)?.positive("from_user_id"))
}

internal fun JSONObject.storageRecord() = ClientRecord.Storage(
    positive("user_id"), raw("name"), timestamp("created"), positive("user_service_id"),
    parsedSettings()?.raw("json")?.yesNo() == "Да", maskedSettings()
)

internal fun JSONObject.promoRecord(now: LocalDateTime = LocalDateTime.now(ZoneId.of("Europe/Moscow"))): ClientRecord.Promo {
    val settings = parsedSettings() ?: JSONObject()
    val expire = timestamp("expire")
    val expired = try {
        expire.isNotEmpty() && LocalDateTime.parse(expire.replace(' ', 'T')).isBefore(now)
    } catch (_: DateTimeParseException) { false }
    return ClientRecord.Promo(positive("user_id"), raw("id"), raw("template_id"), timestamp("created"),
        expire, settings.raw("reusable").yesNo() == "Да", settings.raw("status").yesNo() != "Нет",
        settings.raw("quantity").toLongOrNull(), timestamp("used"), positive("used_by"), maskedSettings(), expired, configVersion(this))
}

internal class PromoUse(val date: String, val user: Long?)
internal class PromoHistory(val original: ClientRecord.Promo?, val uses: List<PromoUse>)

internal fun promoHistory(code: String, fetch: (Map<String, String>) -> JSONObject): PromoHistory {
    require(code.isNotBlank())
    val filter = JSONObject().put("id", JSONObject().put("=", code)).toString()
    val result = mutableListOf<PromoUse>()
    var original: ClientRecord.Promo? = null
    var offset = 0
    do {
        val reply = fetch(mapOf("filter" to filter, "limit" to "100", "offset" to offset.toString(),
            "sort_field" to "user_id", "sort_direction" to "asc"))
        val rows = reply.optJSONArray("data")?.objects() ?: throw ConnectionIssue.Failure("Нет истории в ответе SHM")
        for (row in rows) {
            if (row.raw("id") != code) throw ConnectionIssue.Failure("Промокод не совпадает")
            val who = row.positive("used_by")
            val date = row.timestamp("used")
            if (who != null || date.isNotEmpty()) result += PromoUse(date, who)
            else if (original == null) original = row.promoRecord()
            else throw ConnectionIssue.Failure("Найдено несколько исходных промокодов")
        }
        offset += rows.size
        val total = reply.optInt("items", offset)
        if (offset >= total) break
        if (rows.isEmpty()) throw ConnectionIssue.Failure("Обновите историю использования")
    } while (true)
    return PromoHistory(original, result.sortedByDescending { it.date })
}

internal fun storageUrl(server: HttpUrl, record: ClientRecord.Storage): String {
    val owner = requireNotNull(record.owner)
    val name = record.name
    require(owner > 0 && name.isNotBlank() && name.codePointCount(0, name.length) <= 32 &&
        name !in setOf(".", "..") && name.none { it.isISOControl() || it == '/' || it == '\\' })
    return server.newBuilder().addPathSegments("shm/v1/" + Endpoint.STORAGE.path)
        .addPathSegment(name).addQueryParameter("user_id", owner.toString()).build().toString()
}

internal class StorageContent(val bytes: ByteArray, val json: Boolean) {
    val fileType = if (json) "json" else "conf"
    val singlePage = bytes.size <= 2 * 1024 * 1024
    private val pageSize = 128 * 1024
    val pageCount = if (singlePage) 1 else (bytes.size + pageSize - 1) / pageSize

    fun preview(index: Int): List<String> {
        require(index in 0 until pageCount)
        if (singlePage) return lines
        // Граница страницы не должна проходить внутри символа UTF-8.
        fun boundary(start: Int): Int {
            var i = minOf(start, bytes.size)
            while (i < bytes.size && bytes[i].toInt() and 0xc0 == 0x80) i++
            return i
        }
        val start = boundary(index * pageSize)
        return String(bytes, start, boundary((index + 1) * pageSize) - start, Charsets.UTF_8).lines()
    }
    val text = if (singlePage) bytes.toString(Charsets.UTF_8) else ""
    private val pretty = if (singlePage && text.isNotEmpty()) try {
        when (text.trimStart().firstOrNull()) {
            '{' -> JSONObject(text).toString(2)
            '[' -> JSONArray(text).toString(2)
            else -> null
        }
    } catch (_: org.json.JSONException) { null } else null
    val invalidJson = singlePage && json && pretty == null && text.isNotBlank() &&
        !runCatching { JSONArray("[$text]").length() == 1 && text.trim().let {
            it.startsWith('"') || it.toBigDecimalOrNull() != null || it in listOf("true","false","null")
        } }.getOrDefault(false)
    val language = if (pretty != null || json && !invalidJson) "JSON" else "Текст"
    val lines = if (text.isEmpty()) emptyList() else (pretty ?: text).lines()
}

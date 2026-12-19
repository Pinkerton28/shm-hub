package dev.pinkerton.shmhub

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

// Android JSONTokener принимает комментарии и ключи без кавычек, в отличие от JSON.parse.
internal fun recordJson(text: String): Any {
    val reader = JsonReader(text.reader()).apply { strictness = Strictness.STRICT }
    fun read(depth: Int): Any {
        require(depth <= 64)
        return when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                while (reader.hasNext()) put(read(depth + 1))
                reader.endArray()
            }
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(!has(key))
                    put(key,read(depth + 1))
                }
                reader.endObject()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().toBigDecimal().also { require(it.scale() in -1000..1000) }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Ожидалось значение")
        }
    }
    return try {
        read(0).also { require(reader.peek() == JsonToken.END_DOCUMENT) }
    } catch (_: Exception) { throw IllegalArgumentException("Невалидный JSON. Проверьте синтаксис и повторяющиеся ключи.") }
}

private fun String.validKey() = isNotBlank() && this == trim() && this !in setOf(".", "..", "0") &&
    codePointCount(0,length) <= 32 && none { it.isISOControl() || it == '/' || it == '\\' }

internal sealed interface ReviewedChange {
    val summary: Map<String,String>
}

internal sealed class RecordChange(val endpoint: Endpoint, val method: String) : ReviewedChange {
    private val sent = AtomicBoolean()
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    abstract val key: String
    abstract fun body(current: JSONObject?): JSONObject?
    open val query: Map<String,String> = emptyMap()
}

internal class StorageChange(
    val user: Long, override val key: String, val json: Boolean, val content: String,
    val original: ClientRecord.Storage? = null, val file: StorageContent? = null,
    delete: Boolean = false, confirmation: String = ""
) : RecordChange(Endpoint.STORAGE, when { delete -> "DELETE"; original == null -> "PUT"; else -> "POST" }) {
    init {
        require(user > 0 && key.validKey()) { "Проверьте название (до 32 символов) и пользователя" }
        if (original != null) {
            require(original.owner == user && original.name == key && original.json == json && file != null)
            require(delete || json && file.json) { "Изменение доступно только для JSON" }
        }
        if (delete) require(original != null && confirmation == "delete") { "Введите delete" }
    }
    val largeJson = !delete && json && content.length>chunkThreshold
    val value = if (delete || largeJson) null else if (json) recordJson(content) else content
    fun largePayload(body:JSONObject):ByteArray {
        require(largeJson && !body.has("data"))
        val prefix=body.toString().dropLast(1)+",\"data\":"
        return (prefix+content+"}").toByteArray()
    }
    override val query = if (method == "POST") emptyMap() else mapOf("user_id" to user.toString())
    override val summary = mapOf("Пользователь" to "#$user", "Название" to key,
        "Тип данных" to if (json) "JSON" else "Текст")
    override fun body(current: JSONObject?): JSONObject? {
        if (method == "DELETE") return null
        val body = JSONObject().put("name",key).put("data",value)
        return if (original == null) body.put("settings",JSONObject().put("json",if (json) 1 else 0))
            else body.put("user_id",user)
    }
}

internal class PromoChange(
    val original: ClientRecord.Promo?, override val key: String, val template: String,
    val reusable: Boolean, val active: Boolean, expiry: String, quantity: String,
    count: String, length: String, prefix: String, extra: String, delete: Boolean = false
) : RecordChange(Endpoint.PROMO, when { delete -> "DELETE"; original == null -> "PUT"; else -> "POST" }) {
    private val settings = JSONObject()
    val batch: Int
    val expire: String
    override val summary = linkedMapOf<String,String>()
    init {
        if (original != null) require(!original.redeemed && original.code == key && original.owner != null &&
            original.reusable == reusable && original.template == template) { "Проверьте исходный промокод" }
        if (delete) require(original != null)
        if (reusable || original != null) require(key.validKey()) { "Введите код промокода до 32 символов" }
        if (!delete) require(template.isNotBlank()) { "Выберите шаблон" }
        expire = if (delete || expiry.isBlank()) "" else try {
            LocalDateTime.parse(expiry.trim().replace(' ','T')).format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss"))
        } catch (_: Exception) { throw IllegalArgumentException("Введите срок в формате ГГГГ-ММ-ДД ЧЧ:ММ") }
        batch = if (original != null || reusable) 1 else requireNotNull(count.toIntOrNull()?.takeIf { it in 1..1000 }) {
            "Количество кодов должно быть от 1 до 1000"
        }
        if (original != null || reusable) summary["Промокод"] = key
        summary["Шаблон"] = template
        if (!delete) {
            val old = original?.let { JSONObject(requireNotNull(it.settings)) } ?: JSONObject()
            val next = recordJson(extra) as? JSONObject ?: throw IllegalArgumentException("Настройки должны быть объектом JSON")
            for (field in promoFields) {
                old.remove(field)
                require(!next.has(field)) { "Измените $field в полях формы" }
            }
            val labels = mutableListOf<String>()
            val patch = jsonChanges(old,next,labels,removals = mutableSetOf())
            if (labels.isNotEmpty()) summary["Настройки"] = labels.joinToString()
            settings.put("status",if (active) 1 else 0).put("reusable",if (reusable) 1 else 0)
            summary["Статус"] = if (active) "Активен" else "Неактивен"
            summary["Срок действия"] = expire.ifEmpty { "Без ограничения" }
            if (reusable) {
                if (original == null || quantity != original.remaining?.toString().orEmpty()) {
                    val uses = requireNotNull(quantity.toIntOrNull()?.takeIf { it in 1..1000 }) {
                        "Количество использований должно быть от 1 до 1000"
                    }
                    settings.put("quantity",uses)
                }
                summary["Кол-во исп."] = quantity.ifBlank { "Без ограничения" }
            } else if (original == null) {
                val size = requireNotNull(length.toIntOrNull()?.takeIf { it in 1..30 }) { "Длина кода должна быть от 1 до 30" }
                require((prefix + "A".repeat(size)).validKey()) { "Проверьте префикс. Вместе с кодом до 32 символов." }
                settings.put("count",batch).put("length",size).put("prefix",prefix)
                summary["Кол-во кодов"] = batch.toString()
                summary["Длина кода"] = size.toString()
                summary["Префикс"] = prefix.ifBlank { "Нет" }
            }
            // Сохраняем маркеры удаления для применения к свежим, немаскированным настройкам.
            for (field in patch.keys()) settings.put(field,patch.get(field))
        }
    }
    override fun body(current: JSONObject?): JSONObject? {
        if (method == "DELETE") return null
        val full = if (original == null) JSONObject() else
            JSONObject(requireNotNull(current?.parsedSettings()).toString())
        mergeUserSettings(full,settings)
        return JSONObject().put("template_id",template).put("settings",full).apply {
            if (original != null) put("id",key).put("user_id",original.owner).put("expire",expire.ifBlank { null } ?: JSONObject.NULL)
            else {
                if (reusable) put("code",key)
                if (expire.isNotEmpty()) put("expire",expire)
            }
        }
    }
}

internal val promoFields = setOf("reusable","status","quantity","count","length","prefix")

internal class RecordGateway(
    private val fetch: (Endpoint,Map<String,String>) -> JSONObject,
    private val download: (ClientRecord.Storage) -> StorageContent,
    private val write: (RecordChange,JSONObject?) -> JSONObject
) {
    private fun find(change: RecordChange): JSONObject? {
        val filter = JSONObject()
        if (change is StorageChange) filter.put("user_id",change.user).put("name",JSONObject().put("=",change.key))
        else filter.put("id",JSONObject().put("=",change.key)).put("user_id",(change as PromoChange).original?.owner)
        val reply = fetch(change.endpoint,mapOf("filter" to filter.toString(),"limit" to "2"))
        val rows = reply.optJSONArray("data") ?: throw ConnectionIssue.Failure("Нет списка в ответе SHM")
        if (rows.length() == 0 && reply.optInt("items",0) == 0) return null
        return rows.optJSONObject(0)?.takeIf { rows.length() == 1 && reply.optInt("items",1) == 1 }
            ?: throw ConnectionIssue.Failure("Не удалось однозначно определить запись")
    }

    private fun checkBefore(change: RecordChange): JSONObject? {
        if (change is PromoChange && change.original == null && !change.reusable) return null
        val row = find(change)
        if (change.method == "PUT") {
            if (row != null) throw ConnectionIssue.Failure("Такая запись уже существует")
            return null
        }
        val matches = row != null && when (change) {
            is PromoChange -> configVersion(row) == change.original?.version && !row.promoRecord().redeemed
            is StorageChange -> {
                val item = row.storageRecord()
                val old = requireNotNull(change.original)
                item.owner == old.owner && item.name == old.name && item.json == old.json &&
                    item.created == old.created && item.service == old.service &&
                    download(item).bytes.contentEquals(requireNotNull(change.file).bytes)
            }
        }
        if (!matches) throw ConnectionIssue.Failure("Запись изменилась. Откройте ее заново.")
        return row
    }

    fun apply(change: RecordChange): String {
        change.claim()
        val fingerprint = if (change is StorageChange && change.largeJson) try {
            storageJsonVersion(change.content)
        } catch (e:IllegalArgumentException) { throw ConnectionIssue.Failure(e.message.orEmpty()) } else null
        val body = change.body(checkBefore(change))
        try {
            val reply = write(change,body)
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error"))
            val data = reply.getJSONArray("data")
            if (change.method == "DELETE") {
                check(find(change) == null)
                return if (change is StorageChange) "Запись удалена" else "Промокод удален"
            }
            return when (change) {
                is StorageChange -> {
                    check(data.getJSONObject(0).optString("result") == "successful")
                    val saved = requireNotNull(find(change)).storageRecord()
                    check(saved.owner == change.user && saved.name == change.key && saved.json == change.json)
                    val bytes = download(saved).bytes
                    if (fingerprint!=null) {
                        check(storageJsonVersion(bytes.toString(Charsets.UTF_8)).contentEquals(fingerprint))
                    } else if (change.json) {
                        val actual = recordJson(bytes.toString(Charsets.UTF_8))
                        check(configVersion(JSONObject().put("data",actual)) == configVersion(JSONObject().put("data",change.value)))
                    } else check(bytes.contentEquals(change.content.toByteArray()))
                    "Данные сохранены"
                }
                is PromoChange -> if (change.original == null) {
                    val codes = (0 until data.length()).map { data.get(it) as String }
                    check(codes.distinct().size == change.batch && codes.size == change.batch && codes.none { it.isBlank() })
                    if (change.reusable) check(codes.single() == change.key)
                    "Создано промокодов: ${codes.size}\n" + codes.joinToString("\n")
                } else {
                    val row = requireNotNull(find(change))
                    val saved = row.promoRecord()
                    check(saved.code == change.key && saved.owner == change.original.owner && saved.expire == change.expire &&
                        saved.template == change.template && !saved.redeemed &&
                        configVersion(requireNotNull(row.parsedSettings())) == configVersion(requireNotNull(body).getJSONObject("settings")))
                    "Промокод обновлен"
                }
            }
        } catch (e: ConnectionIssue) {
            throw e
        } catch (_: Exception) {
            throw ConnectionIssue.Failure("Не удалось подтвердить результат. Обновите список перед повтором.")
        }
    }
}

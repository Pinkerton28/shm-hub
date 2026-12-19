package dev.pinkerton.shmhub

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

internal class ConfigKeyChange(val name:String,val expected:String?,text:String="{}") : ReviewedChange {
    val deleting = expected!=null
    private val sent = AtomicBoolean()
    init {
        require(name.isNotBlank() && name==name.trim() && name.codePointCount(0,name.length) in 1..32 &&
            !name.any { it.isISOControl() }) { "Укажите ключ длиной до 32 символов" }
        require(!name.startsWith("_")) { "Системные ключи защищены от удаления" }
    }
    private val value = if (deleting) null else recordJson(text).also {
        require(it is JSONObject || it is org.json.JSONArray) { "Значение должно быть объектом или массивом JSON" }
    }
    val query = if (deleting) mapOf("key" to name) else emptyMap()
    val body = if (deleting) null else JSONObject().put("key",name).put("value",value)
    override val summary = mapOf("Ключ" to name,"Действие" to if (deleting) "Удалить весь раздел конфигурации" else "Создать")
    fun apply(fetch:()->JSONObject,write:()->JSONObject):String {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
        fun current():String? {
            val rows = fetch().getJSONArray("data")
            if (rows.length()==0) return null
            val row=rows.objects().singleOrNull()?.takeIf { it.optString("key")==name && it.has("value") }
                ?: throw ConnectionIssue.Failure("SHM не подтвердил точное совпадение ключа")
            return configKeyVersion(row)
        }
        if (current()!=expected) throw ConnectionIssue.Failure(if (deleting) "Конфигурация изменилась. Обновите список."
            else "Ключ уже существует")
        val response = write()
        val wanted = body?.let(::configKeyVersion)
        if (response.optInt("status",200) !in 200..299 || !response.isNull("error") || current()!=wanted)
            throw ConnectionIssue.Failure("Результат не подтвержден. Обновите список перед повтором.")
        return if (deleting) "Конфигурация удалена" else "Конфигурация создана"
    }
}

internal fun configKeyVersion(row:JSONObject) = configVersion(JSONObject().put("value",row.get("value")))

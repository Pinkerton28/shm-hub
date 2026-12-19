package dev.pinkerton.shmhub

import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean

internal class ConfigKeyChange(val name:String,val expected:String?,text:String="{}",val arrayEdit:Boolean=false) : ReviewedChange {
    val deleting = expected!=null && !arrayEdit
    private val sent = AtomicBoolean()
    init {
        require(name.isNotBlank() && name==name.trim() && name.codePointCount(0,name.length) in 1..32 &&
            !name.any { it.isISOControl() }) { "Укажите ключ длиной до 32 символов" }
        require(!arrayEdit || expected!=null)
        require(!name.startsWith("_")) { "Системные ключи защищены от удаления" }
    }
    private val value = if (deleting) null else recordJson(text).also {
        require(!arrayEdit || it is JSONArray) { "Значение должно остаться массивом" }
        require(it is JSONObject || it is org.json.JSONArray) { "Значение должно быть объектом или массивом JSON" }
    }
    val query = if (deleting) mapOf("key" to name) else emptyMap()
    var body = if (deleting) null else JSONObject().put("key",name).put("value",value)
        private set
    override val summary = mapOf("Ключ" to name,"Действие" to if (deleting) "Удалить весь раздел конфигурации" else if (arrayEdit) "Изменить массив" else "Создать")
    fun apply(fetch:()->JSONObject,write:()->JSONObject):String {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
        fun current():JSONObject? {
            val rows = fetch().getJSONArray("data")
            if (rows.length()==0) return null
            val row=rows.objects().singleOrNull()?.takeIf { it.optString("key")==name && it.has("value") }
                ?: throw ConnectionIssue.Failure("SHM не подтвердил точное совпадение ключа")
            return row
        }
        val before=current()
        if (before?.let(::configKeyVersion)!=expected) throw ConnectionIssue.Failure(if (expected!=null) "Конфигурация изменилась. Обновите список."
            else "Ключ уже существует")
        if (arrayEdit) {
            val original = requireNotNull(before).getJSONArray("value")
            val merged = restoreArray(name,original,value as JSONArray)
            body = JSONObject().put("key",name).put("value",merged)
        }
        try {
            val wanted = body?.let(::configKeyVersion)
            val response = write()
            if (response.optInt("status",200) !in 200..299 || !response.isNull("error") || current()?.let(::configKeyVersion)!=wanted)
                throw ConnectionIssue.Failure("Результат не подтвержден. Обновите список перед повтором.")
        } finally { if (arrayEdit) body=null }
        return if (deleting) "Конфигурация удалена" else if (arrayEdit) "Массив сохранен" else "Конфигурация создана"
    }
}

internal fun configKeyVersion(row:JSONObject) = configVersion(JSONObject().put("value",row.get("value")))

private const val maskedPrefix="Скрыто №"
internal fun markArray(safe:String):JSONArray {
    var id=0
    fun mark(value:Any):Any = when (value) {
        is JSONArray -> JSONArray().apply { for (i in 0 until value.length()) put(mark(value.get(i))) }
        is JSONObject -> JSONObject().apply {
            for (key in value.keys().asSequence().sorted()) put(key,mark(value.get(key)))
        }
        "Скрыто" -> maskedPrefix+(++id)
        else -> value
    }
    return mark(JSONArray(safe)) as JSONArray
}

internal fun restoreArray(key:String,original:JSONArray,edited:JSONArray):JSONArray {
    val safe=markArray(safeSettingsJson(key,original))
    val denied="Нельзя изменить или переместить скрытые значения"
    fun merge(old:Any?,mask:Any?,next:Any?):Any? {
        if (mask is String && mask.startsWith(maskedPrefix)) {
            if (mask!=next || old==null) throw ConnectionIssue.Failure(denied)
            return old
        }
        if (next is String && next.startsWith(maskedPrefix)) throw ConnectionIssue.Failure(denied)
        if (mask is JSONObject) {
            if (old !is JSONObject || old.keys().asSequence().toSet()!=mask.keys().asSequence().toSet())
                throw ConnectionIssue.Failure(denied)
            for (k in mask.keys()) if (next !is JSONObject || !next.has(k)) merge(old.get(k),mask.get(k),null)
        }
        if (mask is JSONArray) {
            if (old !is JSONArray) throw ConnectionIssue.Failure(denied)
            for (i in ((next as? JSONArray)?.length() ?: 0) until mask.length()) merge(old.get(i),mask.get(i),null)
        }
        return when (next) {
            is JSONObject -> JSONObject().apply {
                for (k in next.keys()) put(k,merge((old as? JSONObject)?.opt(k),(mask as? JSONObject)?.opt(k),next.get(k)))
            }
            is JSONArray -> JSONArray().apply {
                for (i in 0 until next.length()) put(merge((old as? JSONArray)?.opt(i),(mask as? JSONArray)?.opt(i),next.get(i)))
            }
            else -> next
        }
    }
    return merge(original,safe,edited) as JSONArray
}

package dev.pinkerton.shmhub

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal val providerSorts = listOf("По алфавиту","Сначала дешевле","Сначала дороже","Сначала оплаченные","Сначала неоплаченные")
private val serviceKeys = setOf("paysystem","need_update_to","version")
private val confidentialField = Regex("secret|pass|token|key|salt|auth|credential|private|signature|proxy$|merchant|^login$|password",RegexOption.IGNORE_CASE)

internal class ProviderField(val schema:JSONObject) {
    val key = schema.getString("name")
    val title = schema.field("label").ifBlank { key }
    val type = schema.field("type").ifBlank { "text" }
    val required = schema.yes("required")
    val secret = type=="password" || confidentialField.containsMatchIn(key) || title.contains("секрет",true)
    val options = schema.objects("options").associate { it.field("value") to it.field("label").ifBlank { it.field("value") } }
    fun display(data:JSONObject):String {
        val raw = if (data.has(key)) data.opt(key) else schema.opt("default")
        return when {
            raw==null || raw==JSONObject.NULL -> ""
            raw is JSONArray -> raw.strings().joinToString(",")
            type=="checkbox" -> (raw.toString().yesNo()=="Да").toString()
            else -> raw.toString()
        }
    }
    fun visible(value:(String)->String):Boolean {
        if (schema.yes("hidden")) return false
        val condition = schema.optJSONObject("visibleIf") ?: return true
        return value(condition.field("field"))==condition.field("value")
    }
    fun parse(text:String):Any {
        val v = if (secret) text else text.trim()
        require(!required || v.isNotBlank()) { "Заполните поле «$title»" }
        if (v.isEmpty() && type !in listOf("checkbox","multiselect")) return ""
        return when (type) {
            "number" -> {
                val n = requireNotNull(v.replace(',','.').toBigDecimalOrNull()?.takeIf { it.toDouble().isFinite() }) { "Проверьте число «$title»" }
                require(schema.field("min").toBigDecimalOrNull()?.let { n>=it }!=false &&
                    schema.field("max").toBigDecimalOrNull()?.let { n<=it }!=false) { "Значение вне диапазона «$title»" }
                n
            }
            "checkbox" -> v=="true"
            "select" -> v.also { require(it in options) { "Выберите значение «$title»" } }
            "multiselect" -> JSONArray(splitValues(v).also { list ->
                require(list.all { it in options } && (!required || list.isNotEmpty())) { "Проверьте выбор «$title»" }
            })
            "email" -> v.also { require(it.matches(Regex("""[^\s@]+@[^\s@]+\.[^\s@]+"""))) { "Проверьте email" } }
            "url" -> v.also { require(it.toHttpUrlOrNull()!=null) { "Проверьте адрес «$title»" } }
            else -> v
        }
    }
}

internal class PaymentProvider(val name:String,val listing:JSONObject?,val config:JSONObject,builtin:JSONObject?) {
    val base = config.optJSONObject(name)
    val title = listing?.field("title").orEmpty().ifBlank { builtin?.field("title").orEmpty() }
        .ifBlank { base?.field("name").orEmpty().ifBlank { name } }
    val price = listing?.field("price")?.toBigDecimalOrNull()
    val paid = base!=null || listing?.yes("configured")==true || listing?.yes("paid")==true
    val needsUpdate = listing!=null && base!=null && (price?.signum()==0 || listing.yes("paid")) &&
        listing.field("version").isNotBlank() && base.field("need_update_to").isBlank() &&
        listing.field("version")!=base.field("version")
    val purchasable = !paid && price!=null && price.signum()>0
    val copies = config.keys().asSequence().filter { it.matches(Regex("${name}_[0-9]+")) &&
        config.optJSONObject(it)?.field("paysystem")==name }.sortedBy { it.substringAfterLast('_').toIntOrNull() }.toList()
    val nextKey get() = name+"_"+((copies.mapNotNull { it.substringAfterLast('_').toLongOrNull() }.maxOrNull() ?: 0L)+1)
    val fields:List<ProviderField> = buildList {
        val definitions = listing?.objects("fields").orEmpty().ifEmpty { builtin?.objects("fields").orEmpty() }
        for (f in definitions) if (f.field("name").isNotBlank() && f.field("name") !in serviceKeys) add(ProviderField(f))
        for (path in listOf(name)+copies) {
            val item = config.optJSONObject(path) ?: continue
            for (key in item.keys()) {
                if (key in serviceKeys || any { it.key==key } || item.opt(key) is JSONObject || item.opt(key) is JSONArray) continue
                add(ProviderField(JSONObject().put("name",key).put("type",if (item.opt(key) is Boolean) "checkbox" else "text")))
            }
        }
    }
    fun save(key:String,values:Map<String,String>,overrides:Set<String>):CloudChange {
        val copy = name!=key
        require(!purchasable && fields.isNotEmpty() && (!copy || base!=null && (key in copies || key==nextKey && !config.has(key)))) {
            "Обновите каталог платежных систем"
        }
        val existing = config.optJSONObject(key) ?: JSONObject()
        val parent = base ?: JSONObject()
        val patch = JSONObject()
        val labels = mutableListOf<String>()
        if (copy) patch.put("paysystem",name)
        require(values.keys.all { keyName -> fields.any { it.key==keyName } }) { "Неизвестное поле" }
        fun input(field:ProviderField):String {
            if (copy && field.key !in overrides) return field.display(parent)
            return values[field.key] ?: field.display(if (existing.has(field.key)) existing else parent)
        }
        for (field in fields) {
            val id=field.key
            if (copy && id !in overrides) {
                if (existing.has(id)) { patch.put(id,JSONObject.NULL); labels.add("Наследовать: ${field.title}") }
                continue
            }
            if (!field.visible { dep -> fields.find { it.key==dep }?.let(::input).orEmpty() } && !field.schema.yes("hidden")) continue
            val v=input(field)
            if (existing.has(id) && (id !in values || field.secret && v.isEmpty()) &&
                (!field.required || field.display(existing).isNotBlank())) continue
            if (field.schema.yes("hidden") && id !in values && v.isBlank()) continue
            if (!field.required && id !in values && v.isBlank()) continue
            if (field.secret && copy && id !in values && !existing.has(id))
                throw IllegalArgumentException("Введите значение «${field.title}» или оставьте наследование")
            patch.put(id,field.parse(v))
            labels.add(field.title)
        }
        if (needsUpdate) patch.put("need_update_to",requireNotNull(listing).getString("version"))
        require(labels.isNotEmpty() || needsUpdate) { "Нет изменений" }
        return CloudChange.provider(config,name,key,patch,labels)
    }
}

internal fun paymentCatalog(remote:List<JSONObject>,config:JSONObject,builtins:List<JSONObject>):List<PaymentProvider> {
    val schemas = builtins.associateBy { it.field("name") }
    val available = remote.associateBy { it.field("name") }
    val local = config.keys().asSequence().filter { key ->
        val item = config.optJSONObject(key)
        item!=null && !(item.has("paysystem") && key.matches(Regex(".*_[0-9]+")))
    }.toList()
    return (available.keys + local).filter { it.matches(Regex("[A-Za-z0-9_-]+")) }
        .map { PaymentProvider(it,available[it],config,schemas[it]) }
}

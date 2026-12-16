package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

internal enum class CatalogAction(val label: String, val method: String) {
    CREATE("Создать","PUT"), COPY("Дублировать","PUT"), EDIT("Изменить","POST"),
    CHILDREN("Дочерние услуги","POST"), RESTORE("Восстановить","POST"), DELETE("Удалить","DELETE")
}

internal val planFlags = linkedMapOf(
    "allow_to_order" to "Доступно к заказу", "is_composite" to "Составная услуга",
    "pay_in_credit" to "Списывать всегда (даже в минус)", "no_discount" to "Не применять скидки",
    "pay_always" to "Всегда платная услуга"
)
internal val configFlags = linkedMapOf(
    "order_only_once" to "Можно заказать только один раз", "no_money_back" to "Не возвращать средства",
    "allow_return_full_wd" to "Возвращать полную сумму при удалении",
    "no_auto_renew" to "Не продлять автоматически", "allow_partial_period" to "Разрешить частичное продление"
)
internal val eventNames = Trigger.entries.associateBy { if (it == Trigger.USER_REGISTERED) "registered" else it.name.lowercase() }
internal val eventKeys = setOf("category","prio","template_id","cmd","subject")
internal val configKeys = configFlags.keys + "limit_bonus_percent"

internal class CatalogSource(val kind: CardKind, row: JSONObject) {
    val id = row.getLong(kind.field)
    val version = configVersion(row)
    val archived = row.field("deleted").yesNo() == "Да"
    val values = (if (kind == CardKind.TARIFF)
        planFlags.keys + listOf("name","category","descr","period","cost","next")
        else listOf("title","name","server_gid")).associateWith { if (row.isNull(it)) "" else row.optString(it) }
    val json = row.maskedSettings(if (kind == CardKind.TARIFF) "config" else "settings")
    val children = row.childTariffs()
    val title = values[if (kind == CardKind.TARIFF) "name" else "title"].orEmpty()
}

internal class CatalogChange(
    val kind: CardKind, val action: CatalogAction, val source: CatalogSource?,
    values: Map<String,String> = emptyMap(), extra: String = "{}", val children: List<Long> = emptyList()
) : ReviewedChange {
    val endpoint = if (action == CatalogAction.CHILDREN) Endpoint.CATALOG_CHILDREN else kind.endpoint
    val query = if (action == CatalogAction.DELETE) mapOf(kind.field to requireNotNull(source).id.toString()) else emptyMap()
    private val sent = AtomicBoolean()
    private val fields = JSONObject()
    private val patch = JSONObject()
    private val event = kind == CardKind.EVENT
    private val jsonKey = if (event) "settings" else "config"
    override val summary = linkedMapOf<String,String>()
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    init {
        require(kind == CardKind.TARIFF || event)
        require((source == null) == (action == CatalogAction.CREATE))
        if (source != null) {
            require(source.id > 0 && kind == source.kind && source.archived == (action == CatalogAction.RESTORE))
            summary["ID"] = "#${source.id} · ${source.title}"
        }
        if (event) require(action in setOf(CatalogAction.CREATE,CatalogAction.EDIT,CatalogAction.DELETE))
        summary["Действие"] = action.label
        when (action) {
            CatalogAction.CHILDREN -> {
                require(children.all { it > 0 && it != source?.id }) {
                    "Проверьте состав услуги"
                }
                summary["Дочерние услуги"] = children.joinToString { "#$it" }.ifEmpty { "Нет" }
            }
            CatalogAction.RESTORE -> fields.put("deleted",0)
            CatalogAction.DELETE -> Unit
            else -> {
                val old = if (source == null) JSONObject() else JSONObject(requireNotNull(source.json))
                val next = recordJson(extra) as? JSONObject ?: throw IllegalArgumentException("Нужен объект JSON")
                for (key in if (event) eventKeys else configKeys) {
                    old.remove(key)
                    require(!next.has(key)) { "Измените $key в полях формы" }
                }
                val labels = mutableListOf<String>()
                val delta = jsonChanges(old,next,labels,removals = mutableSetOf())
                for (key in delta.keys()) patch.put(key,delta.get(key))
                if (labels.isNotEmpty()) summary["JSON"] = labels.joinToString()
                val name = values[if (event) "title" else "name"].orEmpty().trim()
                require(name.isNotEmpty()) { "Введите название" }
                summary["Название"] = name
                if (event) eventFields(values,name) else tariffFields(values,name)
            }
        }
    }

    private fun tariffFields(v: Map<String,String>, name: String) {
        val cost = v["cost"].orEmpty().trim().replace(',','.')
        require(cost.matches(Regex("""[0-9]+(\.[0-9]{1,2})?"""))) { "Проверьте стоимость" }
        val instant = v["instant"] == "1"
        val period = if (instant) "0" else v["period"].orEmpty().trim().replace(',','.')
        require(instant || validPeriod(period)) { "Проверьте период услуги (M.DDHH)" }
        val next = if (instant) -1L else v["next"]?.toLongOrNull() ?: 0L
        require(next >= -1 && (action != CatalogAction.EDIT || next != source?.id)) { "Проверьте следующую услугу" }
        fields.put("name",name).put("cost",cost.toBigDecimal()).put("period",period.toBigDecimal())
            .put("next",if (next == 0L) JSONObject.NULL else next)
            .put("category",v["category"].orEmpty()).put("descr",v["descr"].orEmpty())
        summary["Стоимость"] = cost
        summary["Период услуги"] = period
        summary["Следующая услуга"] = when(next) { -1L -> "Удалить текущую"; 0L -> "Продлить текущую"; else -> "#$next" }
        val originalConfig = source?.json?.let { JSONObject(it) }
        for ((key,label) in planFlags + configFlags) {
            val enabled = v[key].orEmpty().yesNo() == "Да"
            if (key in planFlags) fields.put(key,if (enabled) 1 else 0)
            else if (enabled || originalConfig?.has(key) == true) patch.put(key,if (enabled) 1 else 0)
            if (enabled) summary[label] = "Да"
        }
        require(v["no_money_back"] != "1" || v["allow_return_full_wd"] != "1") { "Выберите один режим возврата" }
        val limit = v["limit_bonus_percent"]
        if (limit != null) {
            val percent = requireNotNull(limit.toIntOrNull()?.takeIf { it in 0..100 }) { "Укажите процент от 0 до 100" }
            patch.put("limit_bonus_percent",percent)
            summary["Процент оплаты бонусами"] = "$percent%"
        } else patch.put("limit_bonus_percent",JSONObject.NULL)
    }

    private fun eventFields(v: Map<String,String>, title: String) {
        val trigger = v["name"].orEmpty()
        val type = requireNotNull(eventNames[trigger]) { "Выберите событие" }
        val group = requireNotNull(v["server_gid"]?.toLongOrNull()?.takeIf { it >= 0 }) { "Выберите группу серверов" }
        require(group > 0 || type.allowsAuto) { "Для этого события нельзя использовать <AUTO>" }
        val category = v["category"].orEmpty()
        require(category.isNotBlank()) { "Введите категорию" }
        fields.put("title",title).put("server_gid",group).put("name",trigger)
        patch.put("category",category)
        val priority = v["prio"].orEmpty()
        patch.put("prio",if (priority.isBlank()) JSONObject.NULL else
            requireNotNull(priority.toIntOrNull()?.takeIf { it in 1..100 }) { "Приоритет от 1 до 100" })
        val mode = ActionMode.valueOf(v["mode"] ?: ActionMode.SERVER.name)
        for ((key,choice) in mapOf("cmd" to ActionMode.COMMAND,"template_id" to ActionMode.TEMPLATE)) {
            if (mode == choice) {
                val value = v[key].orEmpty()
                require(value.isNotBlank() && value != "Скрыто") { "Заполните поле «${choice.label}»" }
                patch.put(key,value)
            } else patch.put(key,JSONObject.NULL)
        }
        if (v.containsKey("subject") && v["subject"] != "Скрыто") patch.put("subject",v["subject"])
        summary["Событие"] = type.title
        summary["Категория"] = category
        summary["Группа серверов"] = if (group == 0L) "<AUTO>" else "#$group"
        summary["Использовать"] = mode.label
        if (mode == ActionMode.TEMPLATE) summary["Шаблон"] = v["template_id"].orEmpty()
    }

    fun body(row: JSONObject?): JSONObject? {
        if (action == CatalogAction.DELETE) return null
        val body = JSONObject(fields.toString())
        if (action.method == "POST") body.put(kind.field,requireNotNull(source).id)
        if (action == CatalogAction.CHILDREN) {
            val list = JSONArray()
            for (id in children) list.put(JSONObject().put("service_id",id))
            body.put("children",list)
        } else if (action != CatalogAction.RESTORE) {
            val full = if (row == null) JSONObject() else JSONObject(requireNotNull(row.parsedSettings(jsonKey)).toString())
            mergeUserSettings(full,patch)
            body.put(jsonKey,full)
        }
        return body
    }
}

internal class CatalogGateway(
    private val fetch: (Endpoint,Map<String,String>) -> JSONObject,
    private val send: (CatalogChange,JSONObject?) -> JSONObject
) {
    private fun find(kind: CardKind,id: Long,deleted: Boolean): JSONObject? {
        val filter = JSONObject().put(kind.field,id)
        if (deleted) filter.put("deleted",1)
        val reply = fetch(kind.endpoint,mapOf("filter" to filter.toString(),"limit" to "2"))
        val data = reply.getJSONArray("data")
        if (data.length() == 0) return null
        return data.objects().singleOrNull()?.takeIf { it.getLong(kind.field) == id }
            ?: throw ConnectionIssue.Failure("Не удалось определить запись")
    }

    private fun checkChildren(change: CatalogChange) {
        val root = requireNotNull(change.source).id
        val graph = fetch(Endpoint.CATALOG,mapOf("limit" to "0")).getJSONArray("data").objects()
            .associate { it.getLong("service_id") to it.childTariffs().map { child -> child.first } }
        fun checkPath(id: Long, path: Set<Long>) {
            if (id in path || id !in graph || path.size >= 5)
                throw ConnectionIssue.Failure("Проверьте вложенность и доступность дочерних услуг")
            graph.getValue(id).distinct().forEach { checkPath(it,path + id) }
        }
        change.children.distinct().forEach { checkPath(it,setOf(root)) }
    }

    fun apply(change: CatalogChange): String {
        change.claim()
        val kind = change.kind
        val action = change.action
        val row = change.source?.let { old ->
            find(kind,old.id,old.archived)?.takeIf { configVersion(it) == old.version }
                ?: throw ConnectionIssue.Failure("Запись изменилась. Откройте ее заново.")
        }
        if (action == CatalogAction.CHILDREN) checkChildren(change)
        val body = change.body(row)
        if (kind == CardKind.EVENT && body != null && body.getJSONObject("settings").has("cmd") && body.getLong("server_gid") == 0L)
            throw ConnectionIssue.Failure("Выберите группу SSH для команды")
        if (kind == CardKind.EVENT && body != null && body.getLong("server_gid") > 0) {
            val gid = body.getLong("server_gid")
            val group = fetch(Endpoint.SERVER_GROUPS,mapOf("filter" to JSONObject().put("group_id",gid).toString()))
                .objects("data").singleOrNull { it.optLong("group_id") == gid }
            if (group == null || body.getJSONObject("settings").has("cmd") && group.field("transport") != "ssh")
                throw ConnectionIssue.Failure("Проверьте группу серверов и транспорт")
        }
        try {
            val reply = send(change,body)
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error"))
            val id = if (action.method == "PUT") reply.getJSONArray("data").getJSONObject(0).getLong(kind.field)
                else requireNotNull(change.source).id
            check(id > 0)
            val archived = action == CatalogAction.DELETE && kind == CardKind.TARIFF
            val after = find(kind,id,archived)
            if (action == CatalogAction.DELETE) {
                check(if (archived) after?.optInt("deleted") == 1 else after == null)
                return if (archived) "Услуга удалена" else "Событие удалено"
            }
            checkNotNull(after)
            if (action == CatalogAction.CHILDREN) {
                check(after.childTariffs().map { it.first }.sorted() == change.children.sorted())
            } else for (key in requireNotNull(body).keys()) {
                val expected = body.get(key)
                check(when {
                    expected is JSONObject -> configVersion(expected) == after.parsedSettings(key)?.let(::configVersion)
                    expected is Number -> after.field(key).toBigDecimalOrNull()?.compareTo(expected.toString().toBigDecimal()) == 0
                    expected == JSONObject.NULL -> after.isNull(key) || key == "next" && after.field(key) == "0"
                    else -> after.optString(key) == expected || expected == "" && after.isNull(key)
                })
            }
            return if (kind == CardKind.EVENT) "Событие #$id сохранено" else "Услуга #$id сохранена"
        } catch (e: ConnectionIssue) { throw e }
        catch (_: Exception) { throw ConnectionIssue.Failure("Нет подтверждения от SHM. Обновите список перед повтором.") }
    }
}

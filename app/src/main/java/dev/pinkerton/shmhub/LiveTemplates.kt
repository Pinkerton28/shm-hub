package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

internal val syntaxNames = linkedMapOf("tt" to defaultSyntax,"plaintext" to "Текст","html" to "HTML",
    "javascript" to "JavaScript","json" to "JSON","shell" to "Shell","perl" to "Perl")
internal val outputFormats = listOf("default","plain","html","json","other","qrcode","qrcode_png")
private val fieldKinds = listOf("text","textarea","number","date","user","select","checkbox")
internal val relativeDates = linkedMapOf("today" to "Сегодня","yesterday" to "Вчера","tomorrow" to "Завтра",
    "start_of_week" to "Начало недели","end_of_week" to "Конец недели","start_of_month" to "Начало месяца",
    "end_of_month" to "Конец месяца","start_of_previous_month" to "Начало прошлого месяца",
    "end_of_previous_month" to "Конец прошлого месяца","start_of_year" to "Начало года",
    "end_of_year" to "Конец года","start_of_previous_year" to "Начало прошлого года",
    "end_of_previous_year" to "Конец прошлого года").mapKeys { "relative:" + it.key }

internal fun formDate(value:String, now:LocalDate = LocalDate.now()):String {
    val monday = now.minusDays(now.dayOfWeek.value.toLong()-1)
    val month = now.withDayOfMonth(1)
    val year = now.withDayOfYear(1)
    return when (value.removePrefix("relative:")) {
        "today" -> now
        "yesterday" -> now.minusDays(1)
        "tomorrow" -> now.plusDays(1)
        "start_of_week" -> monday
        "end_of_week" -> monday.plusDays(6)
        "start_of_month" -> month
        "end_of_month" -> month.plusMonths(1).minusDays(1)
        "start_of_previous_month" -> month.minusMonths(1)
        "end_of_previous_month" -> month.minusDays(1)
        "start_of_year" -> year
        "end_of_year" -> year.plusYears(1).minusDays(1)
        "start_of_previous_year" -> year.minusYears(1)
        "end_of_previous_year" -> year.minusDays(1)
        else -> return value
    }.toString()
}

internal fun Parameter.typed(value:String,validate:Boolean = true):Any {
    if (validate && required) require(value.isNotBlank() && (kind != InputKind.FLAG || value == "true")) {
        "Заполните поле «$label»"
    }
    if (value.isBlank() && kind != InputKind.FLAG) return ""
    return when (kind) {
        InputKind.NUMBER -> requireNotNull(value.replace(',','.').toBigDecimalOrNull()) { "Проверьте число «$label»" }
        InputKind.USER -> requireNotNull(value.toLongOrNull()?.takeIf { it > 0 }) { "Выберите пользователя" }
        InputKind.FLAG -> value == "true" || value == "1"
        InputKind.DATE -> if (!validate && value in relativeDates) value else
            requireNotNull(runCatching { LocalDate.parse(formDate(value)) }.getOrNull()) { "Проверьте дату" }.toString()
        InputKind.LIST -> value.also { require(it in options) { "Проверьте выбор «$label»" } }
        else -> value
    }
}

internal fun JSONObject.copyJson() = JSONObject(toString())
internal fun JSONArray.strings() = (0 until length()).map { optString(it) }
internal fun JSONObject.templatePayload():JSONObject = firstData() ?: this

internal class LiveTemplate(val id:String,val text:String,val settings:JSONObject,val meta:JSONObject) {
    val version = configVersion(body())
    val language = syntaxNames[meta.field("editor_language").ifBlank { settings.field("editor_language") }] ?: defaultSyntax
    val format = settings.field("format").ifBlank { "default" }
    val tags = meta.optJSONArray("tags")?.strings().orEmpty()
    val cloudId = meta.field("cloud_template_id")
    val origin = meta.optJSONObject("import_source")
    val originalFields = meta.child("form").objects("fields")
    val fields = originalFields.map { row ->
        Parameter(row.field("name"),row.field("label"),InputKind.entries.getOrNull(fieldKinds.indexOf(row.field("type"))) ?: InputKind.TEXT,
            row.optString("default",""),row.objects("options").map { it.field("value") },
            row.field("required").yesNo()=="Да",row.field("placeholder"))
    }
    fun body() = JSONObject().put("id",id).put("data",text).put("settings",settings).put("meta",meta)
    fun initial(field:Parameter):String {
        if (field.kind == InputKind.DATE && field.initial in relativeDates) return formDate(field.initial)
        return settings.optString(field.key,field.initial)
    }
    fun arguments(values:Map<String,String>):JSONObject = JSONObject().apply {
        for (f in fields) put(f.key,f.typed(values[f.key] ?: initial(f)))
    }
    fun withForm(next:List<Parameter>,values:Map<String,String>):LiveTemplate {
        require(next.map { it.key }.distinct().size == next.size) { "Ключи параметров повторяются" }
        val updated = settings.copyJson()
        fields.forEach { updated.remove(it.key) }
        val rows = JSONArray()
        for (field in next) {
            field.check()
            require(!updated.has(field.key) && field.key !in setOf("format","allow_public","editor_language")) { "Ключ занят настройкой" }
            val index = fields.indexOfFirst { it.key == field.key }
            val old = fields.getOrNull(index)
            val row = originalFields.getOrNull(index)?.copyJson() ?: JSONObject()
            if (old != field) {
                row.put("name",field.key).put("label",field.label).put("type",fieldKinds[field.kind.ordinal])
                    .put("required",field.required).put("placeholder",field.hint).put("default",field.typed(field.initial,false))
                if (field.kind != InputKind.LIST) row.remove("options")
                else if (old?.options != field.options) row.put("options",JSONArray().apply {
                    field.options.forEach { put(JSONObject().put("label",it).put("value",it)) }
                })
            }
            rows.put(row)
            val value = values[field.key] ?: if (old == field) initial(field) else field.initial
            updated.put(field.key,field.typed(value,false))
        }
        val info = meta.copyJson()
        info.put("form",info.child("form").put("fields",rows))
        return LiveTemplate(id,text,updated,info)
    }
    companion object {
        fun from(row:JSONObject):LiveTemplate {
            require(row.has("data") && (row.isNull("data") || row.opt("data") is String))
            return LiveTemplate(row.getString("id"),if (row.isNull("data")) "" else row.getString("data"),
                requireNotNull(row.parsedSettings()),requireNotNull(row.parsedSettings("meta")))
        }
    }
}

internal val linkFields = listOf("cloud_template_id","import_source","shared_with","shared_access_count","marketplace_tags")
internal fun JSONObject.unlinked() = copyJson().apply { linkFields.forEach { remove(it) } }

internal enum class TemplateAction(val title:String,val endpoint:Endpoint,val method:String = "POST") {
    CREATE("Новый шаблон",Endpoint.TEMPLATES,"PUT"), SAVE("Сохранить",Endpoint.TEMPLATES),
    CLONE("Клонировать",Endpoint.TEMPLATES,"PUT"), RENAME("Переименовать",Endpoint.TEMPLATE_RENAME),
    DELETE("Удалить локальный шаблон",Endpoint.TEMPLATES,"DELETE"),
    FAVORITE("Избранное",Endpoint.FAVORITES), RUN("Выполнить",Endpoint.EXECUTE),
    RUN_SERVICE("Выполнить для услуги",Endpoint.TEMPLATE_SERVICE,"GET"),
    VERSION("Сохранить версию",Endpoint.VERSION_SAVE,"PUT"), AUTHOR("Логин автора",Endpoint.AUTHOR),
    SHARE("Управление доступом",Endpoint.SHARE_TEMPLATE), UNPUBLISH("Снять с публикации",Endpoint.UNPUBLISH),
    VOTE("Оценить",Endpoint.VOTE), TRACK("Проверять обновления",Endpoint.TRACKING),
    REMOVE_VERSION("Удалить версию",Endpoint.DELETE_VERSION), REMOVE_ALL("Удалить все версии",Endpoint.DELETE_VERSIONS)
}

internal class TemplateChange(val action:TemplateAction,val original:LiveTemplate? = null,
    val next:LiveTemplate? = null,val target:String = "",val favorite:Boolean = false,
    val user:Long? = null,val dry:Boolean = true,val arguments:JSONObject = JSONObject(),
    val remote:JSONObject? = null,val details:Map<String,String> = emptyMap(),val service:Long? = null) : ReviewedChange {
    val id = original?.id ?: next?.id.orEmpty()
    val query = when (action) {
        TemplateAction.DELETE -> mapOf("id" to id)
        TemplateAction.RUN_SERVICE -> mapOf("user_id" to user.toString(),"usi" to service.toString(),
            "format" to "default","dry_run" to if (dry) "1" else "0")
        else -> emptyMap()
    }
    private val sent = AtomicBoolean()
    var result:String? = null
    override val summary = linkedMapOf("Действие" to action.title)
    init {
        if (id.isNotBlank()) summary["Шаблон"] = id
        if (target.isNotBlank()) summary["Новое имя"] = target
        when (action) {
            TemplateAction.CREATE,TemplateAction.CLONE,TemplateAction.RENAME -> {
                val path = if (action == TemplateAction.RENAME) target else requireNotNull(next).id
                require(validTemplatePath(path) && path != original?.id) { "Проверьте путь и имя шаблона" }
                require((action == TemplateAction.CREATE) == (original == null))
                summary["Путь"] = path
            }
            TemplateAction.SAVE -> require(original != null && original.id == next?.id)
            TemplateAction.DELETE -> require(original != null)
            TemplateAction.FAVORITE -> summary["Избранное"] = if (favorite) "Добавить" else "Убрать"
            TemplateAction.RUN,TemplateAction.RUN_SERVICE -> {
                if (action==TemplateAction.RUN_SERVICE) {
                    require(service!=null && service>0 && validTemplatePath(id) && arguments.length()==0) {
                        "Проверьте ID услуги и путь шаблона"
                    }
                    summary["ID услуги пользователя"]="#$service"
                }
                require(original != null && user != null && user > 0) { "Выберите пользователя" }
                summary["Пользователь"] = "#$user"
                summary["Режим"] = if (dry) "Тестовый (dry_run)" else "Выполнение с возможными изменениями"
            }
            else -> requireNotNull(remote)
        }
        if (next != null) {
            summary["Публичный шаблон"] = if (next.settings.field("allow_public").yesNo()=="Да") "Да" else "Нет"
            summary["Размер"] = "${next.text.toByteArray().size} байт"
        }
        summary.putAll(details)
    }
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    fun body():JSONObject? = when (action) {
        TemplateAction.CREATE,TemplateAction.CLONE,TemplateAction.SAVE -> requireNotNull(next).body()
        TemplateAction.DELETE,TemplateAction.RUN_SERVICE -> null
        TemplateAction.FAVORITE -> JSONObject().put("id",id).put("favorite",if (favorite) 1 else 0)
        TemplateAction.RENAME -> JSONObject().put("id",id).put("new_id",target)
        TemplateAction.RUN -> JSONObject().put("id",id).put("vars",arguments).put("user_id",user).put("dry_run",dry)
        else -> remote
    }
}

internal class TemplateGateway(
    private val fetch:(Endpoint,Map<String,String>)->JSONObject,
    private val write:(TemplateChange,JSONObject?)->JSONObject
) {
    fun find(id:String):LiveTemplate? {
        require(id.isNotBlank())
        val data = fetch(Endpoint.TEMPLATES,mapOf("id" to id)).getJSONArray("data")
        if (data.length()==0) return null
        val row = data.objects().singleOrNull()?.takeIf { it.optString("id") == id }
            ?: throw ConnectionIssue.Failure("Имя шаблона не совпадает")
        return LiveTemplate.from(row)
    }
    fun favorites() = fetch(Endpoint.FAVORITES,emptyMap()).templatePayload().getJSONArray("favorites").strings()
    fun apply(c:TemplateChange):String {
        c.claim()
        val a = c.action
        val old = c.original
        if (old != null && find(old.id)?.version != old.version)
            throw ConnectionIssue.Failure("Шаблон изменился. Откройте свежую версию перед сохранением.")
        if ((a.method == "PUT" && a.endpoint == Endpoint.TEMPLATES) || a == TemplateAction.RENAME) {
            val path = if (a == TemplateAction.RENAME) c.target else requireNotNull(c.next).id
            if (find(path) != null) throw ConnectionIssue.Failure("Шаблон с таким именем уже существует")
        }
        if (a == TemplateAction.RUN || a == TemplateAction.RUN_SERVICE) userRow(requireNotNull(c.user),fetch)
        if (a == TemplateAction.RUN_SERVICE) {
            val filter = JSONObject().put("user_service_id",c.service).put("user_id",c.user)
            val item = fetch(Endpoint.SERVICES,mapOf("filter" to filter.toString(),"limit" to "2"))
                .objects("data").singleOrNull()
            if (item==null || item.taskId("user_id")!=c.user || item.taskId("user_service_id")!=c.service)
                throw ConnectionIssue.Failure("Услуга не найдена у выбранного пользователя")
        }
        try {
            val reply = write(c,c.body())
            val r = reply.templatePayload()
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error") && (a in setOf(TemplateAction.RUN,TemplateAction.RUN_SERVICE) || r.isNull("error")))
            return when (a) {
                TemplateAction.CREATE,TemplateAction.CLONE,TemplateAction.SAVE -> {
                    val expected = requireNotNull(c.next)
                    check(find(expected.id)?.version == expected.version)
                    if (a == TemplateAction.CREATE && expected.origin != null) {
                        val origin = expected.origin
                        val remote = JSONObject().put("template_id",origin.getString("template_id"))
                            .put("owner_id",origin.getLong("owner_id"))
                        try {
                            for (mode in listOf("initialize","download")) {
                                val data = remote.copyJson().put("mode",mode)
                                if (mode == "initialize") data.put("enabled",1)
                                val track = TemplateChange(TemplateAction.TRACK,remote=data)
                                val result = write(track,data).templatePayload()
                                check(result.isNull("error") && if (mode == "download") result.optLong("downloads") > 0
                                    else !result.isNull("subscribed"))
                            }
                        } catch (_:Exception) {
                            return "Шаблон сохранен. Проверьте подписку на обновления и счетчик скачиваний в SHM Cloud."
                        }
                    }
                    "Сохранено · ${expected.id}"
                }
                TemplateAction.RENAME -> {
                    val moved = requireNotNull(find(c.target))
                    check(find(c.id)==null && LiveTemplate(c.id,moved.text,moved.settings,moved.meta).version == old?.version)
                    "Новое имя · ${c.target}"
                }
                TemplateAction.DELETE -> { check(find(c.id)==null); "Локальный шаблон удален" }
                TemplateAction.FAVORITE -> {
                    check((c.id in favorites()) == c.favorite)
                    if (c.favorite) "Добавлено в избранное" else "Удалено из избранного"
                }
                TemplateAction.RUN,TemplateAction.RUN_SERVICE -> {
                    val output = reply.getJSONArray("data").get(0)
                    c.result = when (output) {
                        is JSONObject -> output.toString(2)
                        is JSONArray -> output.toString(2)
                        else -> output.toString()
                    }
                    "Результат выполнения"
                }
                TemplateAction.VERSION -> {
                    val ref = r.getString("template_id")
                    check(ref.matches(cloudPattern) && (c.remote?.has("template_id") != true || c.remote.getString("template_id") == ref))
                    val local = requireNotNull(old)
                    val meta = c.remote!!.getJSONObject("meta").copyJson()
                    val imported = meta.optJSONObject("import_source")
                    if (imported == null) meta.put("cloud_template_id",ref)
                    else {
                        imported.put("version",meta.field("version"))
                        if (r.has("content_hash")) imported.put("content_hash",r.getString("content_hash"))
                    }
                    try {
                        apply(TemplateChange(TemplateAction.SAVE,local,LiveTemplate(local.id,local.text,local.settings,meta)))
                    } catch (_:Exception) {
                        throw ConnectionIssue.Failure("Облако приняло версию, локальная связь не подтверждена. Проверьте версии перед повтором.")
                    }
                    "Версия сохранена"
                }
                TemplateAction.AUTHOR -> { check(r.field("login").equals(c.remote?.field("login"),true)); "Логин автора сохранен" }
                TemplateAction.TRACK -> {
                    check(r.field("subscribed").yesNo()==c.remote?.field("enabled")?.yesNo())
                    "Подписка обновлена"
                }
                TemplateAction.VOTE -> { check(r.optInt("my_rating")==c.remote?.optInt("rating")); "Оценка сохранена" }
                TemplateAction.REMOVE_ALL -> {
                    check(r.field("success").yesNo()=="Да")
                    val ref = requireNotNull(c.remote).getString("template_id")
                    try {
                        val copies = fetch(Endpoint.TEMPLATES,mapOf("limit" to "0")).getJSONArray("data").objects()
                            .filter { it.child("meta").field("cloud_template_id") == ref }
                        for (row in copies) {
                            val local = requireNotNull(find(row.getString("id")))
                            if (local.cloudId != ref) continue
                            apply(TemplateChange(TemplateAction.SAVE,local,
                                LiveTemplate(local.id,local.text,local.settings,local.meta.unlinked())))
                        }
                    } catch (_:Exception) {
                        return "Версии удалены из облака. Проверьте связи локальных копий вручную."
                    }
                    "Облачные версии удалены, локальные копии отвязаны"
                }
                TemplateAction.SHARE -> {
                    check(r.field("success").yesNo()=="Да" && r.field("template_id")==c.remote?.field("template_id"))
                    "Доступ сохранен"
                }
                else -> { check(r.field("success").yesNo()=="Да"); "Облако подтвердило действие" }
            }
        } catch (e:ConnectionIssue) { throw e }
        catch (_:Exception) { throw ConnectionIssue.Failure("Нет подтверждения от SHM. Проверьте результат перед повтором.") }
    }
}

internal val cloudPattern = Regex("[a-fA-F0-9-]{36}")

// Имя участвует в версии. Устаревший черновик должен остаться устаревшим и после переноса.
internal fun moveTemplateState(item:LiveTemplate, target:String,
                               drafts:MutableMap<String,Pair<String,Document>>, open:MutableList<String>) {
    val draft = drafts[item.id]
    if (draft != null && target !in drafts) {
        val version = if (draft.first == item.version)
            LiveTemplate(target,item.text,item.settings,item.meta).version else draft.first
        drafts[target] = version to draft.second
        drafts.remove(item.id)
    }
    val index = open.indexOf(item.id)
    if (index >= 0) {
        if (target in open) open.removeAt(index) else open[index] = target
    }
}

internal fun serviceTemplateUrl(server:okhttp3.HttpUrl,change:TemplateChange):String {
    require(change.action==TemplateAction.RUN_SERVICE && validTemplatePath(change.id))
    return server.newBuilder().addPathSegments("shm/v1/template").apply {
        change.id.split('/').forEach { addPathSegment(it) }
        change.query.forEach { (key,value) -> addQueryParameter(key,value) }
    }.build().toString()
}

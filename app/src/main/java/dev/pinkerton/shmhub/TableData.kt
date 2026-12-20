package dev.pinkerton.shmhub

import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal data class GridColumn(val key:String,val label:String,val visible:Boolean,val sortable:Boolean)
internal val gridSizes=listOf(50,100,500,1000,5000)
internal val gridTimers=listOf(0,3,5,10,30)
internal val gridFlags = setOf("primary","verified","block","enabled","allow_to_order","auto_bill","is_admin",
    "can_overdraft","create_act","deleted","is_composite","no_discount","pay_always","pay_in_credit")

internal fun TableSource.choices(key:String):Map<String,String> = when {
    key=="is_admin" -> mapOf("0" to "Пользователь","1" to "Администратор")
    key=="enabled" -> mapOf("0" to "Выключен","1" to "Включен")
    key in gridFlags -> mapOf("1" to "Да","0" to "Нет")
    key=="type" && endpoint==Endpoint.SERVER_GROUPS -> distributions.associateWith(::distributionName)
    key=="type" && endpoint==Endpoint.ACCOUNTS -> accountTypes
    key=="default_policy" -> mapOf("allow" to "Разрешить","deny" to "Запретить")
    key=="transport" -> serverTransports.associateWith { it }
    key=="status" && scope?.section?.statuses?.isNotEmpty()==true -> scope.section.statuses.associateWith { it.statusTitle() }
    else -> emptyMap()
}

internal data class TableSource(val endpoint:Endpoint,val scope:ReadQuery?=null,val owner:Long?=null) {
    val columns=tableSchemas.getValue(endpoint)
    val title = when (endpoint) {
        Endpoint.USERS -> "Профили"
        Endpoint.PAYMENTS -> "Платежи"
        Endpoint.CONFIG -> "Все настройки"
        else -> requireNotNull(scope).section.title
    }
    init {
        require(scope==null || scope.section.endpoint==endpoint)
        require(owner==null || endpoint==Endpoint.PAYMENTS && owner>0)
    }
    fun path(key:String):String = when {
        endpoint==Endpoint.EVENTS && key=="category" -> "settings.category"
        endpoint==Endpoint.EVENTS && key=="template" -> "settings.template_id"
        endpoint==Endpoint.SERVERS && key=="max_services" -> "settings.max_services"
        key=="event_name" -> "event.name"
        key=="event_title" -> "event.title"
        else -> key
    }
    val fixed:Map<String,String> = buildMap {
        if (owner!=null) put("user_id",owner.toString())
        if (scope!=null) {
            if (scope.subject!=null) put("user_id",scope.subject.toString())
            if (scope.value.isNotBlank()) put(when {
                endpoint==Endpoint.EVENTS && scope.field=="template_id" -> "template"
                endpoint in listOf(Endpoint.JOBS,Endpoint.ARCHIVE) && scope.field in listOf("name","title") -> "event."+scope.field
                else -> scope.field
            },scope.value)
            if (scope.status.isNotBlank()) put(when (endpoint) {
                Endpoint.GROUPS -> "is_admin"
                Endpoint.SERVERS -> "enabled"
                Endpoint.SERVER_GROUPS -> "type"
                else -> "status"
            },scope.status)
            if (endpoint==Endpoint.CATALOG) put("deleted",if (scope.archived) "1" else "0")
        }
    }
    fun filterable(key:String) = columns.any { it.key==key } && key !in fixed && path(key) !in fixed &&
        key !in setOf("public_key","primary","uniq_key","children","fingerprint","services","progress") &&
        !(endpoint==Endpoint.EVENTS && key=="server_gid")
    fun calculated(key:String) = endpoint==Endpoint.USERS && key=="phone" || endpoint==Endpoint.EVENTS && key=="category"
}

// В 3.10.0 сравнение JSON-колонки через "=" может вернуть все строки.
// Сравниваем структуру на устройстве до разбиения по страницам.
internal val exactDocumentFields=setOf("data","rules","config","args","response_error")
internal fun documentMatchKey(value:Any?):String {
    val parsed=if (value is String) runCatching { recordJson(value) }.getOrDefault(value) else value
    return configVersion(JSONObject().put("data",parsed ?: JSONObject.NULL))
}

internal data class GridOptions(
    val sort:String="",val descending:Boolean=false,val filters:Map<String,String> = emptyMap(),
    val exact:Boolean=false,val size:Int=50,val offset:Int=0
) {
    fun order(key:String):GridOptions = when {
        sort!=key -> copy(sort=key,descending=false,offset=0)
        !descending -> copy(descending=true,offset=0)
        else -> copy(sort="",descending=false,offset=0)
    }
    fun parameters(source:TableSource,start:Int=offset,limit:Int=size):Map<String,String> {
        require(size in gridSizes && start>=0 && limit in 1..5000)
        val params=source.scope?.parameters()?.toMutableMap() ?: mutableMapOf()
        params["offset"]=start.toString()
        params["limit"]=limit.toString()
        val filter=params["filter"]?.let { JSONObject(it) } ?: JSONObject()
        if (source.owner!=null) filter.put("user_id",source.owner)
        for ((key,value) in filters) {
            require(source.filterable(key) && value.isNotBlank() && value.length<=128) { "Проверьте фильтр «$key»" }
            if (source.calculated(key) || exact && key in exactDocumentFields) continue
            val path=source.path(key)
            val term=if (path=="event.name") value.uppercase() else value
            val condition:Any = when {
                key in setOf("settings","comment","event","response","value") -> searchPattern(term)
                exact || source.choices(key).isNotEmpty() -> JSONObject().put("=",term)
                key in setOf("data","rules","config","args","response_error") -> searchPattern(term)
                else -> containsFilter(term)
            }
            if ('.' in path) {
                val root=path.substringBefore('.')
                require(!filter.has(root) || filter.optJSONObject(root)!=null) { "Снимите общий фильтр «$root»" }
                val nested=filter.optJSONObject(root) ?: JSONObject()
                nested.put(path.substringAfter('.'),condition)
                filter.put(root,nested)
            } else {
                require(!filter.has(key)) { "Снимите пересекающиеся условия для «$key»" }
                filter.put(key,condition)
            }
        }
        if (filter.length()>0) params["filter"]=filter.toString()
        if (sort.isNotBlank()) {
            require(source.columns.any { it.key==sort && it.sortable })
            if (!source.calculated(sort)) {
                params["sort_field"]=sort
                params["sort_direction"]=if (descending) "desc" else "asc"
            }
        }
        if ("sort_field" !in params && source.endpoint in listOf(Endpoint.USERS,Endpoint.PAYMENTS)) {
            params["sort_field"]=if (source.endpoint==Endpoint.USERS) "user_id" else "id"
            params["sort_direction"]="desc"
        }
        return params
    }
}

internal data class GridLayout(val order:List<String>,val visible:Set<String>,val widths:Map<String,Int>) {
    fun encode():String = order.joinToString("|") { "$it:${if (it in visible) 1 else 0}:${widths[it] ?: 150}" }
    companion object {
        fun read(columns:List<GridColumn>,raw:String?):GridLayout {
            val keys=columns.map { it.key }
            val defaults=GridLayout(keys,columns.filter { it.visible }.map { it.key }.toSet(),emptyMap())
            if (raw.isNullOrEmpty()) return defaults
            val parts=raw.split('|').map { it.split(':') }.filter { it.size==3 && it[0] in keys }
            val order=parts.map { it[0] }.distinct()
            val visible=parts.filter { it[1]=="1" }.map { it[0] }.toSet()
            if (visible.isEmpty()) return defaults
            return GridLayout(order+(keys-order.toSet()),visible,parts.associate { it[0] to
                (it[2].toIntOrNull() ?: 150).coerceIn(80,400) })
        }
    }
}

internal class GridLine(val cells:Map<String,String>,val route:String?=null,val record:ClientRecord?=null,
                        val configKey:String?=null)
internal class GridPage(val lines:List<GridLine>,val total:Int)
private fun gridLine(source:TableSource,row:JSONObject):GridLine {
    val endpoint=source.endpoint
    val owner=row.taskId("user_id")
    val mapped=source.scope?.let { sectionRow(it.section,row,emptyMap()) }
    val record=mapped?.record
    val route=when {
        endpoint==Endpoint.USERS -> owner?.let { "user:$it" }
        endpoint==Endpoint.PAYMENTS && owner!=null -> row.taskId("id")?.let { BillingTarget(CardKind.PAYMENT,it,owner).route }
        mapped?.groupId!=null -> "user-group:${mapped.groupId}"
        else -> mapped?.billing?.route ?: mapped?.server?.route ?: mapped?.task?.route
    }
    val cells=source.columns.associate { column ->
        val key=column.key
        val path=source.path(key)
        val text=when {
            key=="login" && record is ProfileAccount -> record.login
            key=="host" -> visibleHost(row.field(key))
            key=="url" -> safePath(row.field(key))
            key=="descr" && record is ApiLog -> record.description
            key=="args" && record is ApiLog -> record.documents["Аргументы"].orEmpty()
            key=="response_error" && record is ApiLog -> record.documents["Ошибка"].orEmpty()
            key=="progress" -> row.queueProgress().label
            key=="public_key" -> row.field(key).takeUnless { it.contains("PRIVATE KEY",true) }.orEmpty()
            key=="value" -> safeSettingsJson(row.field("key"),row.opt(key))
            key=="data" && record is PersonalRecord -> record.document.orEmpty()
            key=="settings" && record is ProfileAccount -> record.settings.orEmpty()
            key in setOf("event","response","settings","rules","config","children","services","comment") ->
                safeTableText(row.opt(key))
            '.' in path -> row.child(path.substringBefore('.')).field(path.substringAfter('.'))
            key in gridFlags -> row.field(key).yesNo().ifBlank { row.field(key) }
            else -> row.field(key)
        }
        key to text.replace('\n',' ').take(500)
    }
    return GridLine(cells,route,record,if (endpoint==Endpoint.CONFIG) row.field("key") else null)
}

// phone появляется в SHM после SQL-запроса, категория события находится в settings.
// Для этих полей сначала собираем все подходящие страницы, иначе сортировка обманет на границе страниц.
internal suspend fun gridPage(source:TableSource,options:GridOptions,fetch:(Endpoint,Map<String,String>)->JSONObject):GridPage {
    val documents=if (options.exact) options.filters.filterKeys { it in exactDocumentFields }
        .mapValues { documentMatchKey(it.value) } else emptyMap()
    val local=documents.isNotEmpty() || source.calculated(options.sort) || options.filters.keys.any(source::calculated)
    val lines=mutableListOf<GridLine>()
    var start=if (local) 0 else options.offset
    var total:Int
    do {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val limit=if (local) 100 else minOf(100,options.size-lines.size)
        val reply=fetch(source.endpoint,options.parameters(source,start,limit))
        val data=reply.getJSONArray("data")
        total=reply.optInt("items",start+data.length())
        if (data.length()==0 && start<total) throw ConnectionIssue.Failure("SHM вернул неполную страницу")
        for (index in 0 until data.length()) {
            val row=data.getJSONObject(index)
            val owner=source.owner ?: source.scope?.subject ?: source.fixed["user_id"]?.toLongOrNull()
            if (owner!=null && row.taskId("user_id")!=owner) throw ConnectionIssue.Failure("Пользователь не совпадает")
            if (documents.any { (key,expected) -> documentMatchKey(row.opt(key))!=expected }) continue
            if (local && options.filters.any { (key,value) ->
                if (!source.calculated(key)) false else {
                    val cell=if (key=="phone") row.field(key) else row.child("settings").field("category")
                    if (options.exact) !cell.equals(value,true) else !cell.contains(value,true)
                }
            }) continue
            lines+=gridLine(source,row)
        }
        start+=data.length()
    } while (start<total && (local || lines.size<options.size))
    if (!local) return GridPage(lines,total)
    if (source.calculated(options.sort)) {
        val byValue=compareBy<GridLine> { it.cells[options.sort].orEmpty().lowercase() }
        lines.sortWith(if (options.descending) byValue.reversed() else byValue)
    }
    return GridPage(lines.drop(options.offset).take(options.size),lines.size)
}

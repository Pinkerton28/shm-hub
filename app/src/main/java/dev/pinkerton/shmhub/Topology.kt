package dev.pinkerton.shmhub

import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.sqrt

internal const val layoutName = "topology_layout"
internal const val nodeWidth = 246f
internal const val nodeHeight = 94f
internal val topologyLayers = linkedMapOf(
    "Услуги" to setOf("category"),"Серверы" to setOf("group","server"),"Боты" to setOf("bot"),
    "Публичные входы" to setOf("entry","public"),"Шаблоны" to setOf("template"),"События" to setOf("event")
)
internal val topologyTypes = mapOf("category" to "Категория услуг","event" to "Правило события",
    "group" to "Группа серверов","server" to "Сервер","bot" to "Telegram-бот",
    "entry" to "Публичный вход","public" to "Публичный вход","template" to "Шаблон","note" to "Заметка")
internal data class NodePosition(val x:Float,val y:Float) {
    init { require(x.isFinite() && y.isFinite()) }
}
internal class TopologyNode(row:JSONObject) {
    val uid = row.getString("uid")
    val type = row.field("type")
    val key = row.field("key")
    val title = row.field("title").ifBlank { key.ifBlank { uid } }
    val meta = row.child("meta")
    val subtitle = if (type == "server") joinInfo(meta.field("transport"),visibleHost(meta.field("host")))
        else row.field("subtitle")
    val content = row.optString("content","")
    val label = topologyTypes[type] ?: type
    val badge = when {
        meta.optInt("missing") == 1 -> "Нет в SHM"
        type == "server" && meta.field("enabled").yesNo()=="Нет" -> "Выключен"
        meta.optInt("full")==1 -> "Заполнен"
        meta.optInt("public")==1 -> "Публичный"
        type == "group" -> "${meta.optInt("servers_enabled")}/${meta.optInt("servers_total")}"
        type == "category" -> "${meta.objects("services").size} услуг"
        type == "event" -> "${meta.objects("rules").size} правил"
        else -> ""
    }
    fun match(term:String):String? {
        for ((kind,value) in listOf("Название" to title,"Ключ" to key,"Описание" to subtitle,"Состав" to content,
            "Хост" to meta.field("host"))) if (value.contains(term,true)) return kind
        if (meta.objects("services").any { it.field("name").contains(term,true) || it.field("service_id")==term }) return "Услуги"
        if (meta.objects("rules").any { it.field("title").contains(term,true) }) return "Правила"
        return null
    }
}
internal data class TopologyEdge(val from:String,val to:String,val kind:String,val label:String)
internal class TopologyGraph(value:JSONObject) {
    val nodes = value.getJSONArray("nodes").objects().map(::TopologyNode).associateBy { it.uid }
    val edges = value.getJSONArray("edges").objects().mapNotNull { edge ->
        val from = edge.field("source")
        val to = edge.field("target")
        if (from !in nodes || to !in nodes) null else TopologyEdge(from,to,edge.field("kind"),edge.field("label"))
    }
    val cache = value.child("cache")
    val errors = value.child("errors")
    val events = nodes.values.filter { it.type=="event" }.map { it.key }.filter { it.isNotBlank() }
    fun search(term:String,visible:Set<String>):List<Pair<TopologyNode,String>> {
        if (term.isBlank()) return emptyList()
        return nodes.values.filter { it.uid in visible }.mapNotNull { n -> n.match(term.trim())?.let { n to it } }
            .sortedBy { it.second != "Название" }
    }
    fun chain(id:String,visible:Set<String>):Set<String> {
        val links = edges.filter { it.from in visible && it.to in visible }
        fun walk(map:Map<String,List<String>>):Set<String> {
            val seen = mutableSetOf(id)
            val pending = ArrayDeque<String>()
            pending.add(id)
            while (pending.isNotEmpty()) for (child in map[pending.removeFirst()].orEmpty())
                if (seen.add(child)) pending.add(child)
            return seen
        }
        return walk(links.groupBy({ it.from },{ it.to })) + walk(links.groupBy({ it.to },{ it.from }))
    }

    // В вебке координаты задают левый верхний угол карточки в общей системе графа.
    fun arrange(saved:Map<String,NodePosition> = emptyMap()):Map<String,NodePosition> {
        val positions = saved.filterKeys { it in nodes }.toMutableMap()
        val ranks = mapOf("category" to 0,"event" to 1,"group" to 2,"server" to 3,"bot" to 3,"entry" to 3,"template" to 4)
        val columns = nodes.values.groupBy { ranks[it.type] ?: 5 }.toSortedMap()
        val rowCount = ceil(sqrt(nodes.size * 2.0)).toInt().coerceAtLeast(4)
        val incoming = edges.groupBy { it.to }
        var x = 0f
        for (column in columns.values) {
            val sorted = column.sortedWith(compareBy<TopologyNode> { n ->
                incoming[n.uid].orEmpty().mapNotNull { positions[it.from]?.y }.average().takeIf { it.isFinite() } ?: Double.MAX_VALUE
            }.thenBy { it.title })
            val rows = minOf(rowCount,column.size)
            val occupied = mutableSetOf<Int>()
            var slot = 0
            for (node in sorted) {
                if (node.uid in positions) continue
                while (true) {
                    val left = x + (slot/rows)*336f
                    val top = ((rowCount-rows)/2f + slot%rows)*150f
                    slot++
                    if (saved.values.any { kotlin.math.abs(it.x-left)<nodeWidth+12 && kotlin.math.abs(it.y-top)<nodeHeight+12 }) continue
                    positions[node.uid] = NodePosition(left,top)
                    occupied.add((slot-1)/rows)
                    break
                }
            }
            x += 336f * maxOf((column.size+rows-1)/rows,(occupied.maxOrNull() ?: 0)+1)
        }
        return positions
    }
}

internal fun layoutScope(event:String) = event.ifBlank { "all" }
internal fun layoutPositions(scope:JSONObject):Map<String,NodePosition> = scope.keys().asSequence().associateWith {
    val point = scope.getJSONObject(it)
    NodePosition(point.getDouble("x").toFloat(),point.getDouble("y").toFloat())
}
internal class TopologyData(val graph:TopologyGraph,val scope:JSONObject?,val issue:String = "")
internal class LayoutDraft(val version:String,val points:Map<String,NodePosition>)
internal enum class DiagramAction(val title:String) { SAVE("Сохранить расположение"),CLEAR("Сбросить кеш"),REFRESH("Обновить") }
internal class DiagramChange(val action:DiagramAction,val event:String,val draft:LayoutDraft?=null):ReviewedChange {
    override val summary = linkedMapOf("Действие" to action.title,"Событие" to event.ifBlank { "Все события" })
    init {
        if (action==DiagramAction.SAVE) {
            val points = requireNotNull(draft).points
            require(points.isNotEmpty()) { "Нет узлов для сохранения" }
            summary["Узлов"] = points.size.toString()
            summary["Хранилище"] = "Пользователь #1 · $layoutName"
        }
        if (action==DiagramAction.CLEAR) summary["Кеш"] = "Все события топологии в Redis"
    }
}

internal class DiagramGateway(
    private val fetch:(Endpoint,Map<String,String>)->JSONObject,
    private val read:(ClientRecord.Storage)->StorageContent,
    private val save:(StorageChange)->String,
    private val clear:()->JSONObject
) {
    private class Layout(val record:ClientRecord.Storage?,val file:StorageContent?,val json:JSONObject) {
        fun scope(event:String):JSONObject {
            val scopes = json.getJSONObject("scopes")
            val key = layoutScope(event)
            return if (scopes.has(key)) scopes.getJSONObject(key) else JSONObject()
        }
    }
    private fun layout():Layout {
        val filter = JSONObject().put("user_id",1).put("name",JSONObject().put("=",layoutName))
        val response = fetch(Endpoint.STORAGE,mapOf("filter" to filter.toString(),"limit" to "2"))
        val data = response.getJSONArray("data")
        if (data.length()==0 && response.optInt("items",0)==0)
            return Layout(null,null,JSONObject().put("version",1).put("scopes",JSONObject()))
        val item = data.objects().single().storageRecord()
        require(item.owner==1L && item.name==layoutName && item.json)
        val file = read(item)
        require(file.singlePage)
        val json = recordJson(file.text) as JSONObject
        require(json.optInt("version",1)==1 && json.optJSONObject("scopes")!=null)
        return Layout(item,file,json)
    }
    private fun graph(event:String,refresh:Boolean):TopologyGraph {
        val params = buildMap {
            if (event.isNotBlank()) put("event",event)
            if (refresh) put("refresh","1")
        }
        val reply = fetch(Endpoint.TOPOLOGY,params)
        return TopologyGraph(if (reply.has("nodes")) reply else reply.templatePayload())
    }
    fun load(event:String):TopologyData {
        val graph = graph(event,false)
        return try {
            val scope = layout().scope(event)
            layoutPositions(scope)
            TopologyData(graph,scope)
        } catch (e:ConnectionIssue.SignIn) { throw e }
        catch (e:ConnectionIssue.Gate) { throw e }
        catch (_:Exception) { TopologyData(graph,null,"Не удалось прочитать расположение. Сохранение отключено.") }
    }
    fun apply(change:DiagramChange):String {
        val event = change.event
        when (change.action) {
            DiagramAction.CLEAR -> {
                val result = clear().templatePayload()
                if (result.field("success").yesNo()!="Да") throw ConnectionIssue.Failure(
                    if (result.field("message").contains("Redis")) "Redis недоступен. Кеш не сброшен." else "SHM не подтвердил сброс кеша")
                return "Кеш сброшен · ключей: ${result.optInt("keys_cleared")}"
            }
            DiagramAction.REFRESH -> return "Граф обновлен · узлов: ${graph(event,true).nodes.size}"
            DiagramAction.SAVE -> {
                val draft = requireNotNull(change.draft)
                val latest = layout()
                if (configVersion(latest.scope(event)) != draft.version)
                    throw ConnectionIssue.Failure("Расположение изменилось. Загрузите его с сервера перед повтором.")
                val ids = graph(event,false).nodes.keys
                if (ids != draft.points.keys) throw ConnectionIssue.Failure("Состав графа изменился. Обновите схему.")
                val scope = JSONObject()
                for ((uid,point) in draft.points) scope.put(uid,JSONObject().put("x",point.x.toDouble()).put("y",point.y.toDouble()))
                latest.json.getJSONObject("scopes").put(layoutScope(event),scope)
                latest.json.put("version",1).put("saved_at",System.currentTimeMillis()/1000)
                val text = latest.json.toString()
                require(text.toByteArray().size <= 2*1024*1024) { "Расположение превышает 2 МиБ" }
                save(StorageChange(1,layoutName,true,text,latest.record,latest.file))
                return "Расположение сохранено"
            }
        }
    }
}

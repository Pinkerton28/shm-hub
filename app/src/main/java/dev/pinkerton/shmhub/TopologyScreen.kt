package dev.pinkerton.shmhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp

@Composable
internal fun TopologyScreen(connection:ShmConnection,open:Open,searchRequested:Boolean,onFocused:()->Unit) {
    val event = connection.diagramEvent
    var revision by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    val events = remember { mutableStateListOf<String>().apply { addAll(eventNames.keys) } }
    var panelWidth by rememberSaveable { mutableFloatStateOf(340f) }
    var panelHeight by rememberSaveable { mutableFloatStateOf(260f) }
    var term by remember { mutableStateOf("") }
    var selected by rememberSaveable(event) { mutableStateOf<String?>(null) }
    var list by rememberSaveable { mutableStateOf(false) }
    key(event,revision) {
        CardData(connection,0,revision,fetch = { it.diagram().load(event) }) { data ->
            val graph = data.graph
            val hidden = connection.diagramHidden
            val visible = remember(hidden.toList()) {
                val excluded = hidden.flatMap { topologyLayers[it].orEmpty() }.toSet()
                graph.nodes.values.filter { it.type !in excluded }.map { it.uid }.toSet()
            }
            val scope = data.scope
            val version = remember { scope?.let(::configVersion).orEmpty() }
            val draft = connection.diagramDrafts[event]
            val positions = remember {
                mutableStateMapOf<String,NodePosition>().apply {
                    putAll(graph.arrange(draft?.points ?: scope?.let(::layoutPositions).orEmpty()))
                }
            }
            val density = LocalDensity.current.density
            val camera = remember(density) { DiagramCamera(density) }
            val focus = LocalFocusManager.current
            val requester = remember { FocusRequester() }
            val hits = remember(term,visible) { graph.search(term,visible) }
            var matches by remember { mutableStateOf(false) }
            var popup by remember { mutableStateOf("") }
            var action by remember { mutableStateOf<DiagramAction?>(null) }
            val current = selected?.takeIf { it in visible }?.let { graph.nodes[it] }
            val conflict = draft != null && draft.version != version
            fun fit() { camera.fit(visible.mapNotNull { positions[it] }) }
            fun show(id:String?) {
                focus.clearFocus()
                matches=false
                popup=""
                list=false
                selected=id
                if (id!=null) positions[id]?.let { camera.fit(listOf(it),true) }
            }
            fun changed() {
                connection.diagramDrafts[event] = LayoutDraft(draft?.version ?: version,positions.toMap())
                notice = ""
            }
            LaunchedEffect(graph) { events.addAll(graph.events.filterNot { it in events }) }
            LaunchedEffect(camera.size,visible,list) {
                val point = positions[selected]
                if (point!=null && selected in visible) camera.fit(listOf(point),true) else fit()
            }
            LaunchedEffect(searchRequested) {
                if (searchRequested) { requester.requestFocus(); onFocused() }
            }
            BackHandler(selected!=null || matches) {
                if (matches) { matches=false; focus.clearFocus() } else selected=null
            }
            Column(Modifier.fillMaxSize().padding(horizontal=12.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        HubField(term,{ term=it; matches=it.isNotBlank(); selected=null },Modifier.focusRequester(requester),
                            placeholder={ Text("Поиск…") },trailingIcon=if (term.isBlank()) null else ({
                                TextButton(onClick={ matches=!matches }) { Text(hits.size.toString()) }
                            }))
                    }
                    TextButton(onClick={ popup="event" }) { Text(event.ifBlank { "Все события" }) }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton(onClick={ list=!list; matches=false; selected=null }) { Text(if (list) "Граф" else "Список") }
                    TextButton(onClick={ popup="layers" }) { Text("Показывать") }
                    TextButton(onClick={ selected=null; list=false; fit() }) { Text("Показать все") }
                    TextButton(onClick={ action=DiagramAction.SAVE },enabled=scope!=null && !conflict && positions.isNotEmpty()) {
                        Text(if (draft==null && scope?.length()==positions.size) "Сохранено" else "Сохранить расположение")
                    }
                    TextButton(onClick={ popup="reset" }) { Text("Перестроить") }
                    TextButton(onClick={ action=DiagramAction.REFRESH }) { Text("Обновить") }
                    TextButton(onClick={ action=DiagramAction.CLEAR }) { Text("Кеш") }
                    TextButton(onClick={ popup="restore" }) { Text("Загрузить с сервера") }
                }
                if (data.issue.isNotEmpty() || conflict) Text(if (conflict) "На сервере другая раскладка. Загрузите ее перед сохранением."
                    else data.issue,color=colors.error)
                if (notice.isNotBlank()) Caption(notice)
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.horizontalScroll(rememberScrollState())) {
                    Caption("Узлов: ${visible.size} · Связей: ${graph.edges.count { it.from in visible && it.to in visible }}")
                    if (draft!=null) Caption(" · Не сохранено")
                    if (graph.errors.length()>0) TextButton(onClick={ popup="errors" }) { Text("Ошибки: ${graph.errors.length()}",color=colors.error) }
                    if (term.isNotEmpty()) TextButton(onClick={ term=""; matches=false; focus.clearFocus() }) { Text("Очистить") }
                }
                if (matches || list) {
                    val results = if (term.isBlank()) visible.map { graph.nodes.getValue(it) to "" } else hits
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        if (results.isEmpty()) item { Caption("Ничего не найдено") }
                        items(results,key={ it.first.uid }) { (node,where) ->
                            Item(node.title,joinInfo(node.label,node.subtitle),where) { show(node.uid) }
                        }
                    }
                } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val wide = maxWidth>=720.dp
                    val widthLimit=maxOf(260f,maxWidth.value*.62f)
                    val heightLimit=maxOf(100f,maxHeight.value*.68f)
                    val width=panelWidth.coerceIn(260f,widthLimit)
                    val height=panelHeight.coerceIn(100f,heightLimit)
                    val pad = if (current==null) Modifier else if (wide) Modifier.padding(end=width.dp) else Modifier.padding(bottom=height.dp)
                    Box(Modifier.fillMaxSize().then(pad)) {
                        DiagramCanvas(graph,visible,positions,selected,hits.map { it.first.uid }.toSet(),camera,
                            Modifier.fillMaxSize(),{ id ->
                                if (id==null) selected=null else show(id)
                            },{ id,point -> positions[id]=point; changed() })
                        if (visible.isEmpty()) Text("Нет узлов",Modifier.align(Alignment.Center))
                        Surface(Modifier.align(Alignment.BottomEnd).padding(6.dp),shape=RoundedCornerShape(14.dp),
                            color=colors.surface,tonalElevation=4.dp) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                TextButton(onClick={ camera.zoom(.75f) }) { Text("−") }
                                TextButton(onClick={ fit() }) { Text("${camera.percent}%") }
                                TextButton(onClick={ camera.zoom(1.33f) }) { Text("+") }
                            }
                        }
                    }
                    if (current!=null) {
                        val area=if (wide) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(width.dp)
                            else Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(height.dp)
                        Box(area) {
                            TopologyPanel(connection,current,graph,visible,open,{ show(it) },{ selected=null },
                                if (wide) Modifier.padding(start=16.dp) else Modifier.padding(top=16.dp))
                            val bar=if (wide) Modifier.fillMaxHeight().width(16.dp) else Modifier.fillMaxWidth().height(16.dp)
                            Box(bar.pointerInput(wide,density,widthLimit,heightLimit) {
                                detectDragGestures { event,delta ->
                                    event.consume()
                                    if (wide) panelWidth=(panelWidth-delta.x/density).coerceIn(260f,widthLimit)
                                    else panelHeight=(panelHeight-delta.y/density).coerceIn(100f,heightLimit)
                                }
                            },contentAlignment=Alignment.Center) {
                                Box((if (wide) Modifier.width(4.dp).height(64.dp) else Modifier.width(64.dp).height(4.dp))
                                    .background(colors.onSurfaceVariant.copy(alpha=.45f),RoundedCornerShape(4.dp)))
                            }
                        }
                    }
                }
            }
            when (popup) {
                "event" -> ChoiceSheet("Какие события показать",event,listOf("")+events.sorted(),
                    { it.ifBlank { "Все события" } },{ popup="" }) {
                    popup=""
                    connection.diagramEvent=it
                    notice=""
                    term=""
                }
                "layers" -> HubOverlay("Показывать",{ popup="" },true) {
                    for ((name,types) in topologyLayers) Flag("$name · ${graph.nodes.values.count { it.type in types }}",name !in hidden) {
                        if (it) hidden.remove(name) else hidden.add(name)
                        selected=null
                    }
                    TextButton(onClick={ hidden.clear() }) { Text("Показать все") }
                }
                "errors" -> HubOverlay("Шаблоны с ошибкой разбора",{ popup="" },false,secure=true) {
                    for (key in graph.errors.keys()) Item(key,graph.errors.optString(key)) {
                        if ("tpl:$key" in visible) show("tpl:$key")
                    }
                }
                "reset","restore" -> {
                    val reset=popup=="reset"
                    Form(if (reset) "Перестроить раскладку?" else "Загрузить с сервера?",
                        if (reset) "Перестроить" else "Загрузить",{ popup="" },{
                            if (reset) {
                                positions.clear()
                                positions.putAll(graph.arrange())
                                changed()
                                fit()
                            } else {
                                connection.diagramDrafts.remove(event)
                                revision++
                            }
                            popup=""
                        },bottom=true) { Text("Несохраненные перемещения будут потеряны. Серверное расположение останется прежним.") }
                }
            }
            action?.let { operation ->
                RecordForm(connection,operation.title,false,false,{ action=null },{
                    action=null
                    notice=it
                    revision++
                },{
                    DiagramChange(operation,event,if (operation==DiagramAction.SAVE) LayoutDraft(version,positions.toMap()) else null)
                }) {
                    FieldRow("Событие",event.ifBlank { "Все события" })
                    Text(when(operation) {
                        DiagramAction.SAVE -> "Расположение станет доступно в вебке этой панели."
                        DiagramAction.REFRESH -> "SHM заново соберет граф и обновит кеш."
                        DiagramAction.CLEAR -> "SHM очистит кеш топологии для всех событий."
                    })
                }
            }
        }
    }
}

@Composable
private fun TopologyPanel(connection:ShmConnection,node:TopologyNode,graph:TopologyGraph,visible:Set<String>,
                          open:Open,go:(String)->Unit,close:()->Unit,modifier:Modifier) {
    val meta = node.meta
    var source by remember(node) { mutableStateOf<String?>(null) }
    val template = if (node.type=="template") node.key else meta.field("template").ifBlank { meta.field("template_id") }
    val links = remember(node,visible) { graph.edges.filter { it.from in visible && it.to in visible && (it.from==node.uid || it.to==node.uid) } }
    key(node.uid) {
        Column(modifier.fillMaxSize()) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(topologyColor(node.type),RoundedCornerShape(5.dp)))
                Text(node.title,Modifier.weight(1f).padding(horizontal=8.dp),maxLines=2,style=MaterialTheme.typography.titleMedium)
                TextButton(onClick=close) { Text("Закрыть") }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Caption(joinInfo(node.label,node.badge,node.subtitle))
                    Group {
                        if (node.key.isNotBlank()) FieldRow("Ключ",node.key)
                        meta.taskId("group_id")?.let { id ->
                            Item("Группа серверов","#$id") { open(ServerTarget(ServerKind.GROUP,id).route) }
                        }
                        meta.taskId("server_id")?.let { id ->
                            Item("Сервер","#$id") { open(ServerTarget(ServerKind.SERVER,id).route) }
                        }
                        meta.taskId("key_id")?.let { id ->
                            Item("Ключ SSH","#$id") { open(ServerTarget(ServerKind.KEY,id).route) }
                        }
                        if (node.type=="group") {
                            FieldRow("Распределение",distributionName(meta.field("pick")))
                            FieldRow("Серверы",node.badge)
                        }
                        if (node.type=="server") {
                            FieldRow("Статус",serverState(meta.field("enabled")))
                            FieldRow("Кол-во услуг",meta.field("services_count"))
                            FieldRow("Огр. кол-ва услуг",meta.field("max_services"))
                        }
                        if (node.type=="bot") {
                            FieldRow("chat_id",meta.field("chat_id"))
                            FieldRow("Токен задан",meta.field("has_token").yesNo())
                        }
                        if (template.isNotBlank() && meta.optInt("missing")!=1)
                            Item("Посмотреть код",template) { source=template }
                        if (node.content.isNotBlank()) Item("Состав",node.content)
                        if (meta.has("settings")) DocumentRow(node.title,"Настройки",meta.maskedSettings())
                    }
                }
                val services = meta.objects("services")
                if (services.isNotEmpty()) item { Label("Услуги · ${services.size}") }
                items(services) { service ->
                    val id = service.taskId("service_id")
                    Item(service.field("name"),joinInfo(id?.let { "#$it" }.orEmpty(),service.field("category")),
                        service.field("cost").asMoney()) {
                        if (id!=null) open(BillingTarget(CardKind.TARIFF,id,0).route)
                    }
                }
                val rules = meta.objects("rules")
                if (rules.isNotEmpty()) item { Label("События · ${rules.size}") }
                items(rules) { rule ->
                    val id = rule.taskId("event_id")
                    Item(rule.field("title").ifBlank { node.title },joinInfo(rule.field("category"),rule.field("group"),
                        rule.field("template_id")),id?.let { "#$it" }.orEmpty()) {
                        if (id!=null) open(BillingTarget(CardKind.EVENT,id,0).route)
                    }
                }
                for (incoming in listOf(true,false)) {
                    val edges = links.filter { (if (incoming) it.to else it.from) == node.uid }
                    if (edges.isNotEmpty()) item { Label((if (incoming) "Входящие" else "Исходящие")+" · "+edges.size) }
                    items(edges) { edge ->
                        val other = graph.nodes.getValue(if (incoming) edge.from else edge.to)
                        val relation = when (edge.kind) {
                            "match" -> "Подходит по категории"
                            "handler" -> "Обработчик"
                            "route" -> "Маршрут"
                            "calls" -> "Вызывает"
                            else -> "Связь"
                        }
                        Item((if (incoming) "← " else "→ ")+other.title,joinInfo(relation,edge.label)) { go(other.uid) }
                    }
                }
            }
        }
        source?.let { SourceViewer(it,SourceRef.Local(it),connection) { source=null } }
    }
}

package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun CatalogActions(connection: ShmConnection, source: CatalogSource, done: (CatalogAction,String) -> Unit) {
    var selected by remember(source) { mutableStateOf<CatalogAction?>(null) }
    val actions = when {
        source.archived -> listOf(CatalogAction.RESTORE)
        source.kind == CardKind.EVENT -> listOf(CatalogAction.EDIT,CatalogAction.DELETE)
        else -> listOf(CatalogAction.EDIT,CatalogAction.COPY,CatalogAction.CHILDREN,CatalogAction.DELETE)
    }
    Group {
        actions.forEach { action ->
            Item(action.label,error = action == CatalogAction.DELETE) { if (!connection.busy) selected = action }
        }
    }
    selected?.let { action ->
        LiveCatalogForm(connection,source.kind,source,action,{ selected = null }) {
            selected = null
            done(action,it)
        }
    }
}

@Composable
internal fun LiveCatalogForm(connection: ShmConnection, kind: CardKind, source: CatalogSource?,
                             action: CatalogAction, close: () -> Unit, done: (String) -> Unit) {
    val event = kind == CardKind.EVENT
    val original = remember(source) { JSONObject(source?.json ?: "{}") }
    val values = remember {
        mutableStateMapOf<String,String>().apply {
            putAll(source?.values.orEmpty())
            if (event) {
                for (key in eventKeys) if (!original.isNull(key)) put(key,original.optString(key))
                if (source == null) { put("category","%"); put("server_gid","0") }
                put("mode",when {
                    !get("template_id").isNullOrBlank() -> ActionMode.TEMPLATE
                    !get("cmd").isNullOrBlank() -> ActionMode.COMMAND
                    else -> ActionMode.SERVER
                }.name)
            } else {
                if (source == null) put("period","1")
                if (action == CatalogAction.COPY) {
                    put("name","${source?.title} (копия)")
                    put("cost","0")
                    put("allow_to_order","0")
                }
                for (key in configFlags.keys) put(key,if (original.field(key).yesNo() == "Да") "1" else "0")
                if (original.has("limit_bonus_percent")) put("limit_bonus_percent",original.field("limit_bonus_percent"))
                if (get("period")?.toBigDecimalOrNull()?.signum() == 0 && get("next") == "-1") {
                    put("instant","1")
                    put("period","1")
                }
            }
        }
    }
    var extra by remember { mutableStateOf(JSONObject(original.toString()).apply {
        for (key in if (event) eventKeys else configKeys) remove(key)
    }.toString(2)) }
    val children = remember { mutableStateListOf<Long>().apply { addAll(source?.children.orEmpty().map { it.first }) } }
    val title = when (action) {
        CatalogAction.CREATE -> if (event) "Создание события" else "Новая услуга"
        CatalogAction.EDIT -> if (event) "Редактирование события" else "Услуга #${source?.id}"
        CatalogAction.DELETE -> if (event) "Удаление события" else "Удаление услуги"
        else -> action.label
    }
    RecordForm(connection,title,action == CatalogAction.DELETE,action.method == "PUT",close,done,{
        CatalogChange(kind,action,source,values,extra,children.toList())
    }) {
        if (source != null) Group { FieldRow("#${source.id}",source.title) }
        when (action) {
            CatalogAction.DELETE, CatalogAction.RESTORE -> Unit
            CatalogAction.CHILDREN -> CardData(connection,0,0,fetch = { it.availablePlans() }) { options ->
                val available = options.filter { it.id != source?.id }
                if (available.isNotEmpty()) Pick("Добавить услугу",0L,available.map { it.id },
                    { id -> available.find { it.id == id }?.label ?: "Выберите услугу" }) { children.add(it) }
                if (children.isEmpty()) Caption("Нет дочерних услуг")
                children.toList().forEachIndexed { index,id ->
                    Group {
                        Item(options.find { it.id == id }?.label ?: "#$id")
                        TextButton(onClick = { children.removeAt(index) }) { Text("Убрать из состава") }
                    }
                }
            }
            else -> {
                if (event) EventInputs(connection,values) else PlanInputs(connection,values,source,action)
                ContentField(if (event) "Настройки" else "Конфигурация",extra,true) { extra = it }
            }
        }
    }
}

@Composable
private fun PlanInputs(connection: ShmConnection, v: MutableMap<String,String>, source: CatalogSource?, action: CatalogAction) {
    HubField(v["name"].orEmpty(),{ v["name"] = it },label = "Название *")
    HubField(v["category"].orEmpty(),{ v["category"] = it },label = "Категория")
    HubField(v["cost"].orEmpty(),{ v["cost"] = it },label = "Стоимость")
    Flag("Мгновенная услуга",v["instant"] == "1") {
        v["instant"] = if (it) "1" else "0"
        if (!it) v["next"] = "0"
    }
    if (v["instant"] != "1") {
        HubField(v["period"].orEmpty(),{ v["period"] = it },label = "Период услуги")
        CardData(connection,0,0,fetch = { it.availablePlans() }) { options ->
            val ids = options.map { it.id }.filter { action != CatalogAction.EDIT || it != source?.id }
            Pick("Следующая услуга",v["next"]?.toLongOrNull() ?: 0L,listOf(0L,-1L) + ids,{ id ->
                when (id) {
                    0L -> "Не изменять (продлить текущую)"
                    -1L -> "Не продлевать (удалить текущую)"
                    else -> options.find { it.id == id }?.label ?: "#$id"
                }
            }) { v["next"] = it.toString() }
        }
    }
    Label("Биллинг")
    for ((key,label) in planFlags + configFlags) {
        val enabled = when (key) {
            "no_money_back" -> v["allow_return_full_wd"] != "1"
            "allow_return_full_wd" -> v["no_money_back"] != "1"
            else -> true
        }
        Flag(label,v[key] == "1",enabled) { v[key] = if (it) "1" else "0" }
    }
    val limit = "limit_bonus_percent"
    Flag("Ограничение оплаты бонусами",limit in v) { if (it) v[limit] = "50" else v.remove(limit) }
    v[limit]?.let { HubField(it,{ value -> v[limit] = value },label = "Процент оплаты бонусами") }
    HubField(v["descr"].orEmpty(),{ v["descr"] = it },label = "Описание",singleLine = false)
}

@Composable
private fun EventInputs(connection: ShmConnection, v: MutableMap<String,String>) {
    HubField(v["title"].orEmpty(),{ v["title"] = it },label = "Название *")
    HubField(v["category"].orEmpty(),{ v["category"] = it },label = "Категория *")
    Pick("Событие *",v["name"].orEmpty(),eventNames.keys.toList(),{ eventLabel(it).ifBlank { "Выберите событие" } }) {
        v["name"] = it
    }
    var addingGroup by remember { mutableStateOf(false) }
    var groupsRevision by remember { mutableIntStateOf(0) }
    TextButton(onClick={ addingGroup=true },enabled=!connection.busy) { Text(ServerKind.GROUP.createTitle) }
    if (addingGroup) ServerForm(connection,ServerKind.GROUP,null,ServerAction.CREATE,{ addingGroup=false }) { _,id ->
        v["server_gid"]=requireNotNull(id).toString()
        groupsRevision++
        addingGroup=false
    }
    CardData(connection,0,groupsRevision,fetch = { it.catalogGroups() }) { groups ->
        val id = v["server_gid"]?.toIntOrNull() ?: 0
        val group = groups.find { it.id == id }
        LaunchedEffect(group,groupsRevision) {
            if (groupsRevision>0 && group?.transport!="ssh" && v["mode"]==ActionMode.COMMAND.name)
                v["mode"]=ActionMode.SERVER.name
        }
        Pick("Группа серверов *",id,listOf(0) + groups.map { it.id },{ key ->
            if (key == 0) "<AUTO>" else groups.find { it.id == key }?.display ?: "#$key"
        }) { key ->
            v["server_gid"] = key.toString()
            if (groups.find { it.id == key }?.transport != "ssh" && v["mode"] == ActionMode.COMMAND.name)
                v["mode"] = ActionMode.SERVER.name
        }
        HubField(v["prio"].orEmpty(),{ v["prio"] = it },label = "Приоритет",placeholder = { Text("10") })
        val mode = ActionMode.valueOf(v.getValue("mode"))
        val choices = ActionMode.entries.filter { it != ActionMode.COMMAND || group?.transport == "ssh" }
        Pick("Использовать *",mode,choices,{ it.label }) { v["mode"] = it.name }
        when (mode) {
            ActionMode.TEMPLATE -> TemplatePicker(connection,"Шаблон *",v["template_id"].orEmpty()) { v["template_id"] = it }
            ActionMode.COMMAND -> ContentField("Команда",v["cmd"].orEmpty(),false) { v["cmd"] = it }
            ActionMode.SERVER -> Unit
        }
        if (group?.transport == "mail") HubField(v["subject"].orEmpty(),{ v["subject"] = it },label = "Тема письма")
    }
}

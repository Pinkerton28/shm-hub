package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun GroupForm(connection: ShmConnection,group: UserGroup?,delete:Boolean,close:()->Unit,done:(String)->Unit) {
    var name by remember { mutableStateOf(group?.name.orEmpty()) }
    var admin by remember { mutableStateOf(group?.admin == true) }
    var policy by remember { mutableStateOf(group?.policy ?: "allow") }
    var rules by remember { mutableStateOf(group?.rules.orEmpty()) }
    val title = when {
        group == null -> "Создание группы"
        delete -> "Удаление группы"
        else -> "Группа #${group.id}"
    }
    RecordForm(connection,title,delete,group == null,close,done,{
        PeopleChange(PeopleKind.GROUP,group=group,delete=delete,rules=rules,
            values=mapOf("name" to name,"admin" to if (admin) "1" else "0","policy" to policy))
    }) {
        if (group != null) Group { FieldRow("ID","#${group.id} · ${group.name}") }
        if (!delete) {
            HubField(name,{ name = it },label = "Название *")
            if (group?.id != 2L) Pick("Тип группы",admin,listOf(false,true),
                { if (it) "Администратор (доступ к /admin)" else "Пользователь" }) { admin = it }
            else Caption("Тип группы №2 изменить нельзя")
            Pick("Политика по умолчанию",policy,listOf("allow","deny"),{
                if (it == "allow") "Разрешить все, кроме перечисленных ниже правил"
                else "Запретить все, кроме перечисленных ниже правил"
            }) { policy = it }
            if (admin) Text("Группа дает доступ к административной панели.",color = colors.error)
            if (group != null && group.rules == null) Text("Не удалось прочитать правила",color = colors.error)
            else PermissionEditor(connection,admin,policy,rules) { rules = it }
        }
    }
}

@Composable
private fun PermissionEditor(connection:ShmConnection,admin:Boolean,policy:String,rules:List<AccessRule>,
                             update:(List<AccessRule>)->Unit) {
    var edit by remember { mutableStateOf<Int?>(null) }
    var search by remember { mutableStateOf("") }
    val expanded = remember(admin) { mutableStateMapOf<String,Boolean>() }
    Label("Права доступа")
    CardData(connection,if (admin) 1L else 0L,0,fetch = { it.permissionOptions(admin) }) { sections ->
        val options = sections.values.flatten().filter { it.summary.isNotBlank() }
        fun applyTo(items: List<Permission>,enable:(Permission)->Boolean) {
            update(items.fold(rules) { current,item ->
                setAccess(current,policy,item.path,item.method,enable(item))
            })
        }
        TextButton(onClick = { applyTo(options) { it.method == "GET" } }) { Text("Только чтение") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { applyTo(options) { true } }) { Text("Выбрать все") }
            TextButton(onClick = { applyTo(options) { false } }) { Text("Снять все") }
        }
        HubField(search,{ search = it },label = "Поиск по правам")
        for ((section,list) in sections) {
            val shown = list.filter { item -> item.summary.isNotBlank() &&
                listOf(section,item.path,item.method,item.summary).any { it.contains(search.trim(),true) } }
            if (shown.isEmpty()) continue
            Group {
                Item(section,value = shown.size.toString()) { expanded[section] = expanded[section] != true }
                if (expanded[section] == true) {
                    Row {
                        TextButton(onClick = { applyTo(shown) { true } }) { Text("Выбрать все") }
                        TextButton(onClick = { applyTo(shown) { false } }) { Text("Снять все") }
                    }
                    for (item in shown) {
                        val exception = rules.any { it.uri == item.path && it.methods == listOf(item.method) &&
                            it.action == if (policy == "deny") "allow" else "deny" }
                        Flag("${item.summary}\n${item.method} ${item.path}",exception == (policy == "deny")) {
                            update(setAccess(rules,policy,item.path,item.method,it))
                        }
                    }
                }
            }
        }
    }
    Caption("Галочки меняют отдельные методы. Проверьте также правила с масками.")
    Label("Правила · ${rules.size}")
    TextButton(onClick = { edit = -1 }) { Text("Добавить правило") }
    var limit by remember { mutableIntStateOf(20) }
    for ((index,rule) in rules.take(limit).withIndex()) Group {
        Item(rule.uri,rule.methods.joinToString(),if (rule.action == "allow") "Разрешить" else "Запретить") { edit = index }
    }
    if (limit < rules.size) TextButton(onClick = { limit += 20 }) { Text("Показать еще") }
    edit?.let { index ->
        val original = rules.getOrNull(index)
        var path by remember { mutableStateOf(original?.uri ?: "*") }
        var methods by remember { mutableStateOf(original?.methods ?: listOf("*")) }
        var action by remember { mutableStateOf(original?.action ?: if (policy == "deny") "allow" else "deny") }
        HubOverlay("Правило",{ edit = null },bottom = true,secure = true) {
            HubField(path,{ path = it },label = "Location (URI) *")
            Label("Методы")
            for (method in listOf("*") + accessMethods) Flag(if (method == "*") "Все действия" else method,method in methods) {
                methods = when {
                    !it -> methods - method
                    method == "*" -> listOf("*")
                    else -> (methods - "*") + method
                }
            }
            Pick("Действие",action,listOf("allow","deny"),{ if (it == "allow") "Разрешить" else "Запретить" }) { action = it }
            HubAction({
                val rule = AccessRule(path.trim(),methods,action)
                update(if (index < 0) rules + rule else rules.toMutableList().apply { set(index,rule) })
                edit = null
            },Modifier.fillMaxWidth(),enabled = path.isNotBlank() && methods.isNotEmpty()) { Text("Применить") }
            if (original != null) TextButton(onClick = {
                update(rules.toMutableList().apply { removeAt(index) })
                edit = null
            }) { Text("Удалить") }
        }
    }
}

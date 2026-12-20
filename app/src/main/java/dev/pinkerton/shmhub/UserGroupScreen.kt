package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun actionName(value: String) = when (value) {
    "deny" -> "Запретить"
    "allow" -> "Разрешить"
    else -> "Неизвестно"
}

@Composable
internal fun UserGroupScreen(connection: ShmConnection, id: Long, revision: Int) {
    var search by remember(id) { mutableStateOf("") }
    val sections = remember(id) { mutableStateMapOf<String, Boolean>() }
    var removing by remember(id) { mutableStateOf<Boolean?>(null) }
    var deleted by remember(id) { mutableStateOf(false) }
    var saved by remember(id) { mutableIntStateOf(0) }
    var notice by remember(id) { mutableStateOf("") }
    if (deleted) {
        Text(notice,Modifier.padding(16.dp))
        return
    }
    CardData(connection, id, revision, saved, fetch = { it.accessGroup(id) }) { result ->
        val group = result.group
        removing?.let { delete ->
            GroupForm(connection,group,delete,{ removing = null }) {
                removing = null
                notice = it
                if (delete) deleted = true else saved++
            }
        }
        val term = search.trim()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 30.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surfaceVariant) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Caption("Название")
                        Text(group.name, fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            item {
                Group {
                    FieldRow("ID", id.toString())
                    Item("Тип группы", if (group.admin) "Администратор (доступ к /admin)" else "Пользователь")
                    Item("Политика по умолчанию", when (group.policy) {
                        "allow" -> "Разрешить всё, кроме перечисленных ниже правил"
                        "deny" -> "Запретить всё, кроме перечисленных ниже правил"
                        else -> group.policy
                    })
                }
            }
            if (notice.isNotBlank()) item { Text(notice,color = colors.primary) }
            if (id > 1L) item {
                Group {
                    if (group.rules != null) Item("Изменить") { removing = false }
                    if (id > 2L) Item("Удалить",error = true) { removing = true }
                }
            }
            if (id == 1L) item { Caption("Это системная группа администраторов. Она не может быть изменена или удалена.") }
            if (id == 2L) item { Caption("Эта группа не может быть удалена, а её тип нельзя изменить.") }
            item { Label("Правила") }
            val rules = group.rules
            when {
                rules == null -> item { Caption("Не удалось прочитать правила") }
                rules.isEmpty() -> item { Caption("Правил нет") }
                else -> items(rules) { rule ->
                    Group {
                        Item(actionName(rule.action), rule.methods.joinToString(", ") + "  " + rule.uri)
                    }
                }
            }
            item {
                Label("Права доступа")
                Caption("Права этой группы. Дополнительные ограничения аккаунта могут сузить доступ.")
            }
            val permissions = result.permissions
            if (permissions == null) item { Caption("Не удалось загрузить список методов") }
            else {
                item {
                    HubField(search, { search = it }, placeholder = { Text("Поиск по разделу, URI или методу") })
                }
                var matched = false
                for ((name, all) in permissions) {
                    val filtered = if (name.contains(term, true)) all else all.filter {
                        it.summary.contains(term,true) || it.method.contains(term,true) || it.path.contains(term,true)
                    }
                    if (filtered.isEmpty()) continue
                    matched = true
                    val expanded = sections[name] ?: term.isNotEmpty()
                    item {
                        Group {
                            Item(name, value = if (expanded) "Свернуть" else filtered.size.toString()) {
                                sections[name] = !expanded
                            }
                        }
                    }
                    if (expanded) items(filtered) { entry ->
                        Group {
                            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.summary.ifBlank { entry.path }, fontWeight = FontWeight.Medium)
                                Caption("${entry.method}  ${entry.path}")
                                Text(when (entry.action) {
                                    "allow" -> "Разрешено"
                                    "deny" -> "Запрещено"
                                    else -> "Неизвестно"
                                }, color = if (entry.action == "deny") colors.error else colors.primary, fontSize = 14.sp)
                            }
                        }
                    }
                }
                if (!matched) item { Caption("Нет данных") }
            }
        }
    }
}

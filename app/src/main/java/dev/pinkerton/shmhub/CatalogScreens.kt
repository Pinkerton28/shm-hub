package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

private data class Entry(val key: String, val level: Int, val tariff: Tariff)

private fun CatalogState.tree(query: String, deleted: Boolean, sort: String): List<Entry> {
    val filtered = items.filter {
        it.archived == deleted && (query.isBlank() || it.id.toString() == query ||
            it.title.contains(query, true) || it.category.contains(query, true))
    }
    val ordered = when (sort) {
        "Название" -> filtered.sortedBy { it.title }
        "Стоимость" -> filtered.sortedBy { it.cost }
        "Категория" -> filtered.sortedBy { it.category }
        else -> filtered.sortedByDescending { it.id }
    }
    if (query.isNotBlank() || deleted) return ordered.map { Entry(it.id.toString(), 0, it) }
    val nested = ordered.filter { it.composite }.flatMap { it.children }.toSet()
    return buildList {
        fun visit(t: Tariff, path: String, level: Int) {
            add(Entry(path, level, t))
            if (t.composite) ordered.filter { it.id in t.children }.forEach {
                visit(it, "$path/${it.id}", level + 1)
            }
        }
        ordered.filterNot { it.id in nested }.forEach { visit(it, it.id.toString(), 0) }
    }
}

@Composable
fun CatalogList(page: String, open: Open, searchRequested: Boolean, onFocused: () -> Unit) {
    val catalog = page == catalogPage
    val directory = demo.directory
    var add by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var deleted by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf("ID") }
    var options by remember { mutableStateOf(false) }
    var event by rememberSaveable { mutableStateOf<Trigger?>(null) }
    var folded by rememberSaveable { mutableStateOf(listOf<String>()) }
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
    val term = query.trim().removePrefix("#")
    val rows = remember(directory, term, deleted, sort, folded) {
        directory.tree(term, deleted, sort).filterNot { entry -> folded.any { entry.key.startsWith("$it/") } }
    }
    val rules = directory.events.filter { e ->
        (event == null || e.trigger == event) &&
            (term.isBlank() || term == e.id.toString() ||
                listOf(e.title, e.category, e.trigger.title, e.template, directory.group(e.group).title)
                    .any { it.contains(term, true) })
    }.let { rules ->
        when (sort) {
            "Название" -> rules.sortedBy { it.title }
            "Категория" -> rules.sortedBy { it.category }
            "Событие" -> rules.sortedBy { it.trigger.title }
            "Приоритет" -> rules.sortedBy { it.priority }
            else -> rules.sortedByDescending { it.id }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { options = true }) {
                    Text(sort)
                    Icon(Icons.Default.ArrowDropDown, "Сортировка")
                }
                DropdownMenu(options, { options = false }) {
                    val fields = listOf("ID", "Название", "Категория") +
                        if (catalog) listOf("Стоимость") else listOf("Событие", "Приоритет")
                    fields.forEach { name ->
                        DropdownMenuItem(text = { Text(name) }, onClick = { sort = name; options = false })
                    }
                }
            }
            Button(onClick = { focus.clearFocus(); add = true }) {
                Icon(Icons.Default.Add, null)
                Text("Добавить")
            }
        }
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp).focusRequester(requester),
            singleLine = true, placeholder = { Text("Фильтр...") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = if (query.isEmpty()) null else {
                { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Очистить") } }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            shape = RoundedCornerShape(16.dp)
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (catalog) {
                FilterChip(!deleted, { deleted = false }, { Text("Услуги") })
                FilterChip(deleted, { deleted = true }, { Text("Удалена") })
            } else {
                FilterChip(event == null, { event = null }, { Text("Все") })
                Trigger.entries.forEach { type ->
                    FilterChip(event == type, { event = type }, { Text(type.title) })
                }
            }
        }
        Surface(shape = RoundedCornerShape(18.dp), color = colors.surface) {
            key(term, sort, deleted, event) {
                LazyColumn {
                    if (catalog) {
                        if (rows.isEmpty()) item { Item("Нет данных") }
                        items(rows, key = { it.key }) { entry ->
                            val t = entry.tariff
                            Row(Modifier.padding(start = (entry.level.coerceAtMost(3) * 13).dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (term.isEmpty() && !deleted && t.composite && t.children.isNotEmpty()) {
                                    val hidden = entry.key in folded
                                    IconButton(onClick = {
                                        folded = if (hidden) folded - entry.key else folded + entry.key
                                    }) {
                                        Icon(if (hidden) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                                            if (hidden) "Развернуть" else "Свернуть")
                                    }
                                }
                                TariffLine(t) { focus.clearFocus(); open(it) }
                            }
                        }
                    } else {
                        if (rules.isEmpty()) item { Item("Нет данных") }
                        items(rules, key = { it.id }) { rule ->
                            EventLine(rule) { focus.clearFocus(); open(it) }
                        }
                    }
                }
            }
        }
    }
    if (add) {
        val close = { add = false }
        if (catalog) TariffEditor(null, false, close) { id ->
            close()
            query = ""
            deleted = false
            open("tariff:$id")
        } else EventEditor(null, close) { id ->
            close()
            event = null
            query = ""
            open("event:$id")
        }
    }
}

@Composable
fun TariffLine(t: Tariff, open: Open) {
    val category = t.category.ifBlank { "Без категории" }
    val status = when {
        t.archived -> " · Удалена"
        !t.available -> " · Недоступна"
        else -> ""
    }
    Item(t.title, "#${t.id} · $category$status", t.cost.rubles()) { open("tariff:${t.id}") }
}

@Composable
fun TariffDetails(tariff: Tariff, open: Open) {
    val directory = demo.directory
    var action by rememberSaveable { mutableStateOf("") }
    val close = { action = "" }
    Group {
        Item(tariff.title, "${tariff.category} · #${tariff.id}", tariff.cost.rubles())
        Item("Период услуги", value = tariff.period)
        Item("Следующая услуга", nextName(tariff.next))
        Item("Доступно к заказу", value = if (tariff.available && !tariff.archived) "Да" else "Нет")
        if (tariff.description.isNotBlank()) Item("Описание", tariff.description)
    }
    if (tariff.archived) {
        Button(onClick = { demo.directory = directory.save(tariff.copy(archived = false)) },
            modifier = Modifier.fillMaxWidth()) { Text("Восстановить") }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { action = "copy" }, modifier = Modifier.weight(1f)) { Text("Дублировать") }
            Button(onClick = { action = "edit" }, modifier = Modifier.weight(1f)) { Text("Изменить") }
        }
        if (tariff.composite || tariff.children.isNotEmpty()) {
            Label("Дочерние услуги")
            Group {
                tariff.children.forEach { TariffLine(directory.tariff(it), open) }
                TextButton(onClick = { action = "children" }) { Text("Управление дочерними услугами") }
            }
        }
        Label("События услуг")
        Group {
            directory.related(tariff.category).forEach { EventLine(it, open) }
            TextButton(onClick = { action = "event" }) { Text("Добавить") }
        }
    }
    Label("Услуги пользователей")
    val orders = demo.ledger.findServices(tariff.id.toString(), IdFilter.SERVICE)
    Group {
        if (orders.isEmpty()) Item("Нет данных")
        orders.forEach { order ->
            Item("Пользователь #${order.userId}", "US ID ${order.id}", order.status.title) {
                open("service:${order.id}")
            }
        }
    }
    if (!tariff.archived) TextButton(onClick = { action = "delete" }) { Text("Удалить", color = colors.error) }
    when (action) {
        "edit", "copy" -> TariffEditor(tariff, action == "copy", close) { id ->
            close()
            if (id != tariff.id) open("tariff:$id")
        }
        "event" -> EventEditor(null, close, tariff.category.ifBlank { "%" }) { close(); open("event:$it") }
        "delete" -> Form("Удаление услуги", "Удалить", close, {
            demo.directory = directory.save(tariff.copy(archived = true))
            close()
        }) { Text("Удалить услугу «${tariff.title}»?") }
        "children" -> ChildrenEditor(tariff, close)
    }
}

@Composable
private fun ChildrenEditor(t: Tariff, close: () -> Unit) {
    val directory = demo.directory
    var children by rememberSaveable { mutableStateOf(t.children) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val choices = directory.active.filter { it.id != t.id && it.id !in children }
    Form("Управление дочерними услугами", "Сохранить", close, {
        demo.directory = directory.save(t.copy(children = children))
        close()
    }) {
        Caption(t.title)
        if (choices.isNotEmpty()) {
            Pick("Услуги", selected, choices.map { it.id }, {
                if (it == 0) "Выберите услугу..." else "#$it · ${directory.tariff(it).title}"
            }) { selected = it }
            TextButton(enabled = selected != 0, onClick = { children = children + selected; selected = 0 }) {
                Text("Добавить")
            }
        }
        children.forEach { id ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("#$id · ${directory.tariff(id).title}", Modifier.weight(1f))
                TextButton(onClick = { children = children - id }) { Text("Удалить") }
            }
        }
        if (children.isEmpty()) Caption("Нет дочерних услуг")
    }
}

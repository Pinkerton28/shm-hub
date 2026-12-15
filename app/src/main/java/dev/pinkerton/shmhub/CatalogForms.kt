package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
private fun Flag(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, enabled = enabled)
        Spacer(Modifier.width(10.dp))
        Text(label, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
    }
}

private fun json(text: String): JSONObject = runCatching { JSONObject(text) }
    .getOrElse { throw IllegalArgumentException("Невалидный JSON") }

@Composable
fun TariffEditor(original: Tariff?, duplicate: Boolean, close: () -> Unit, saved: (Int) -> Unit) {
    val directory = demo.directory
    val initial = when {
        original == null -> Tariff(directory.nextId, "", 0.toBigDecimal(), category = "", available = false)
        duplicate -> original.duplicate(directory.nextId)
        else -> original
    }
    val creating = original == null || duplicate
    var name by rememberSaveable { mutableStateOf(initial.title) }
    var category by rememberSaveable { mutableStateOf(initial.category) }
    var price by rememberSaveable { mutableStateOf(if (original == null) "" else initial.cost.toPlainString()) }
    var period by rememberSaveable { mutableStateOf(if (initial.instant) "1" else initial.period) }
    var next by rememberSaveable { mutableStateOf(initial.next) }
    var available by rememberSaveable { mutableStateOf(initial.available) }
    var once by rememberSaveable { mutableStateOf(initial.once) }
    var composite by rememberSaveable { mutableStateOf(initial.composite) }
    var credit by rememberSaveable { mutableStateOf(initial.credit) }
    var noDiscount by rememberSaveable { mutableStateOf(initial.noDiscount) }
    var noRefund by rememberSaveable { mutableStateOf(initial.noRefund) }
    var full by rememberSaveable { mutableStateOf(initial.fullRefund) }
    var always by rememberSaveable { mutableStateOf(initial.alwaysPaid) }
    var instant by rememberSaveable { mutableStateOf(initial.instant) }
    var stop by rememberSaveable { mutableStateOf(initial.noAutoRenew) }
    var partial by rememberSaveable { mutableStateOf(initial.partial) }
    var limit by rememberSaveable { mutableStateOf(initial.bonusLimit != null) }
    var percent by rememberSaveable { mutableStateOf((initial.bonusLimit ?: 50).toString()) }
    var description by rememberSaveable { mutableStateOf(initial.description) }
    var config by rememberSaveable { mutableStateOf(initial.config) }
    val title = when {
        duplicate -> "Дублирование: ${original?.title}"
        creating -> "Новая услуга"
        else -> "Услуга: ${initial.title}"
    }
    Form(title, if (creating) "Создать" else "Сохранить", close, {
        val cost = parseCost(price)
        val bonus = if (limit) requireNotNull(percent.toIntOrNull()) { "Введите процент" } else null
        val data = json(config)
        data.put("order_only_once", once).put("no_money_back", noRefund)
            .put("allow_return_full_wd", full).put("no_auto_renew", stop)
            .put("allow_partial_period", partial).put("limit_bonus_percent", bonus)
        val edited = initial.copy(
            title = name.trim(), category = category.trim(), cost = cost,
            period = if (instant) "0" else period.trim().replace(',', '.'),
            next = if (instant) 0 else next, available = available, once = once,
            composite = composite, credit = credit, noDiscount = noDiscount,
            noRefund = noRefund, fullRefund = full, alwaysPaid = always,
            noAutoRenew = stop, partial = partial, bonusLimit = bonus,
            description = description, config = data.toString()
        )
        demo.directory = directory.save(edited)
        saved(edited.id)
    }) {
        Field("Название *", name, false) { name = it }
        Field("Категория", category, false) { category = it }
        Field("Стоимость", price) { price = it }
        if (!instant) {
            Field("Период услуги", period, false) { period = it }
            Caption("M.DDHH · месяцы, дни, часы")
            Pick("Следующая услуга", next, listOf(null, 0) + directory.active.map { it.id }, {
                when (it) {
                    null -> "Не изменять (продлить текущую)"
                    0 -> "Не продлевать (удалить текущую)"
                    else -> "#$it · ${directory.tariff(it).title}"
                }
            }) { next = it }
        }
        Text("Биллинг", style = MaterialTheme.typography.titleMedium)
        Flag("Доступно к заказу", available) { available = it }
        Flag("Можно заказать только один раз", once, available) { once = it }
        Flag("Составная услуга", composite) { composite = it }
        Flag("Списывать всегда (даже в минус)", credit) { credit = it }
        Flag("Не применять скидки", noDiscount) { noDiscount = it }
        Flag("Не возвращать средства", noRefund, !full) { noRefund = it }
        Flag("Возвращать полную сумму при удалении", full, !noRefund) { full = it }
        Flag("Всегда платная услуга", always) { always = it }
        Flag("Мгновенная услуга", instant) { instant = it }
        Flag("Не продлять автоматически", stop) { stop = it }
        Flag("Разрешить частичное продление", partial) { partial = it }
        Flag("Ограничение оплаты бонусами", limit) { limit = it }
        if (limit) Field("Процент оплаты бонусами", percent) { percent = it }
        Field("Описание", description, false) { description = it }
        Field("Конфигурация", config, false) { raw ->
            config = raw
            runCatching { JSONObject(raw) }.getOrNull()?.let { data ->
                once = data.optBoolean("order_only_once", once)
                noRefund = data.optBoolean("no_money_back", noRefund)
                full = data.optBoolean("allow_return_full_wd", full)
                stop = data.optBoolean("no_auto_renew", stop)
                partial = data.optBoolean("allow_partial_period", partial)
                if (data.has("limit_bonus_percent")) {
                    limit = true
                    percent = data.optString("limit_bonus_percent")
                }
            }
        }
    }
}

@Composable
fun EventLine(rule: EventRule, open: Open) {
    val group = demo.directory.group(rule.group)
    val action = when (rule.mode) {
        ActionMode.SERVER -> group.title
        ActionMode.TEMPLATE -> rule.template
        ActionMode.COMMAND -> "Команда"
    }
    Item(rule.title, "${rule.trigger.title} · ${rule.category}\n${group.title} · ${rule.priority}",
        if (rule.mode == ActionMode.SERVER) "" else action.take(12)) { open("event:${rule.id}") }
}

@Composable
fun EventDetails(id: Int, open: Open) {
    val directory = demo.directory
    val rule = directory.events.find { it.id == id }
    if (rule == null) {
        Caption("Событие удалено")
        TextButton(onClick = { open(eventsPage) }) { Text("События услуг") }
        return
    }
    var action by rememberSaveable { mutableStateOf("") }
    val close = { action = "" }
    Group {
        Item(rule.title, rule.trigger.title + " · " + rule.trigger.label)
        Item("Категория", rule.category)
        Item("Группа серверов", directory.group(rule.group).display)
        Item("Приоритет", value = rule.priority.toString())
        Item("Использовать", rule.mode.label)
        if (rule.template.isNotBlank()) Item("Шаблон", rule.template) { action = "template" }
        if (rule.command.isNotBlank()) Item("Команда", rule.command)
        if (rule.subject.isNotBlank()) Item("Тема письма", rule.subject)
        Item("Настройки", rule.settings)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { action = "delete" }) { Text("Удалить", color = colors.error) }
        Button(onClick = { action = "edit" }) { Text("Изменить") }
    }
    Label("Услуги")
    Group {
        val matches = directory.active.filter { rule in directory.related(it.category) }
        if (matches.isEmpty()) Item("Нет данных")
        matches.forEach { TariffLine(it, open) }
    }
    when (action) {
        "edit" -> EventEditor(rule, close) { close() }
        "template" -> TemplateForm(rule.template, close) { close() }
        "delete" -> Form("Удаление события", "Удалить", close, {
            demo.directory = directory.copy(events = directory.events.filterNot { it.id == rule.id })
            close()
            open(eventsPage)
        }) { Text("Удалить событие «${rule.title}»?") }
    }
}

@Composable
private fun TemplateForm(template: String, close: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(template) }
    var text by rememberSaveable { mutableStateOf(demo.directory.templates[template].orEmpty()) }
    Form(if (template.isEmpty()) "Создать новый шаблон" else "Редактировать шаблон", "Сохранить", close, {
        val key = name.trim()
        require(key.isNotEmpty()) { "Введите ID шаблона" }
        require(template.isNotEmpty() || key !in demo.directory.templates) { "Шаблон уже существует" }
        demo.directory = demo.directory.copy(templates = demo.directory.templates + (key to text))
        onSave(key)
    }) {
        if (template.isEmpty()) Field("ID шаблона", name, false) { name = it } else Caption(template)
        Field("Исходный код", text, false) { text = it }
    }
}

@Composable
private fun CreateGroup(close: () -> Unit, saved: (Int) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var transport by rememberSaveable { mutableStateOf("http") }
    var strategy by rememberSaveable { mutableStateOf("Случайно") }
    Form("Создание группы серверов", "Создать", close, {
        require(name.isNotBlank()) { "Введите название группы" }
        val id = demo.directory.groups.maxOf { it.id } + 1
        val group = ServerGroup(id, name.trim(), transport, strategy)
        demo.directory = demo.directory.copy(groups = demo.directory.groups + group)
        saved(id)
    }) {
        Field("Название", name, false) { name = it }
        Pick("Тип", strategy, listOf("Случайно", "По одному (где больше услуг)", "Равномерно (где меньше услуг)"), { it }) { strategy = it }
        Pick("Транспорт", transport, listOf("local", "http", "ssh", "mail", "telegram"), { it }) { transport = it }
    }
}

@Composable
fun EventEditor(original: EventRule?, close: () -> Unit, categoryDefault: String = "%", saved: (Int) -> Unit) {
    val directory = demo.directory
    var title by rememberSaveable { mutableStateOf(original?.title.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(original?.category ?: categoryDefault) }
    var trigger by rememberSaveable { mutableStateOf(original?.trigger) }
    var groupId by rememberSaveable { mutableIntStateOf(original?.group ?: 0) }
    val group = directory.group(groupId)
    var priority by rememberSaveable { mutableStateOf((original?.priority ?: 10).toString()) }
    var mode by rememberSaveable { mutableStateOf(original?.mode ?: ActionMode.SERVER) }
    var template by rememberSaveable { mutableStateOf(original?.template.orEmpty()) }
    var command by rememberSaveable { mutableStateOf(original?.command.orEmpty()) }
    var subject by rememberSaveable { mutableStateOf(original?.subject.orEmpty()) }
    var settings by rememberSaveable { mutableStateOf(original?.settings ?: "{}") }
    var nested by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    fun selectGroup(id: Int) {
        groupId = id
        if (directory.group(id).transport != "ssh" && mode == ActionMode.COMMAND) mode = ActionMode.SERVER
    }
    when (nested) {
        "group" -> CreateGroup({ nested = "" }) {
            groupId = it
            if (mode == ActionMode.COMMAND && demo.directory.group(it).transport != "ssh") mode = ActionMode.SERVER
            nested = ""
        }
        "new", "edit" -> TemplateForm(if (nested == "new") "" else template, { nested = "" }) {
            template = it
            nested = ""
            query = ""
        }
        else -> Form(if (original == null) "Создание события" else "Редактирование события", "Сохранить", close, {
            val type = requireNotNull(trigger) { "Выберите событие" }
            val prio = requireNotNull(priority.toIntOrNull()) { "Введите приоритет" }
            val data = json(settings)
            data.put("category", category.trim()).put("prio", prio)
            if (mode == ActionMode.COMMAND) data.put("cmd", command) else data.remove("cmd")
            if (mode == ActionMode.TEMPLATE) data.put("template_id", template) else data.remove("template_id")
            if (group.transport == "mail") data.put("subject", subject) else data.remove("subject")
            val rule = EventRule(original?.id ?: directory.nextEventId, title.trim(), type,
                category.trim(), groupId, prio, mode, template, command, subject, data.toString())
            demo.directory = directory.save(rule)
            saved(rule.id)
        }) {
            Field("Название *", title, false) { title = it }
            Field("Категория *", category, false) { category = it }
            Pick("Событие *", trigger, Trigger.entries.toList(), {
                it?.let { t -> "${t.title} · ${t.label}" } ?: "Выберите событие"
            }) { trigger = it }
            Pick("Группа серверов *", groupId, directory.groups.map { it.id }, { directory.group(it).display }, ::selectGroup)
            TextButton(onClick = { nested = "group" }) { Text("Добавить группу серверов") }
            Field("Приоритет", priority) { priority = it }
            val modes = ActionMode.entries.filter { it != ActionMode.COMMAND || group.transport == "ssh" }
            Pick("Использовать *", mode, modes, { it.label }) { mode = it }
            when (mode) {
                ActionMode.TEMPLATE -> {
                    if (search) Field("ID шаблона", query, false) { query = it }
                    Pick("Шаблон *", template, directory.templates.keys.filter { it.contains(query, true) },
                        { it.ifEmpty { "Выберите шаблон" } }) { template = it }
                    TextButton(onClick = { search = !search; query = "" }) {
                        Text(if (search) "Переключить на список" else "Переключить на поиск")
                    }
                    if (template.isNotEmpty()) TextButton(onClick = { nested = "edit" }) { Text("Редактировать шаблон") }
                    TextButton(onClick = { nested = "new" }) { Text("Создать новый шаблон") }
                }
                ActionMode.COMMAND -> Field("Команда *", command, false) { command = it }
                ActionMode.SERVER -> Unit
            }
            if (group.transport == "mail") Field("Тема письма", subject, false) { subject = it }
            Field("Настройки", settings, false) { raw ->
                settings = raw
                runCatching { JSONObject(raw) }.getOrNull()?.let { data ->
                    category = data.optString("category", category)
                    priority = data.optString("prio", priority)
                    if (mode == ActionMode.COMMAND) command = data.optString("cmd", command)
                    if (mode == ActionMode.TEMPLATE) template = data.optString("template_id", template)
                    if (group.transport == "mail") subject = data.optString("subject", subject)
                }
            }
        }
    }
}

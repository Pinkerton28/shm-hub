package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*

@Composable
fun Caption(text: String) {
    Text(text, color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surface) {
        Column(content = content)
    }
}

@Composable
fun Label(value: String) {
    Text(value, Modifier.padding(start = 4.dp, top = 21.dp, bottom = 10.dp),
        fontWeight = FontWeight.Bold, fontSize = 18.sp)
}

@Composable
fun Item(
    name: String, note: String = "", value: String = "", icon: ImageVector? = null,
    error: Boolean = false, onClick: (() -> Unit)? = null
) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .heightIn(min = 53.dp).padding(horizontal = 15.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (icon != null && !error) Icon(icon, null, tint = colors.primary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
            if (note.isNotBlank()) Text(note, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
        }
        if (error && icon != null) Icon(icon, null, tint = colors.error, modifier = Modifier.size(22.dp))
        if (value.isNotEmpty()) Text(value, color = if (error) colors.error else colors.onSurface,
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun Dashboard(open: Open) {
    val days = 10..16
    val amounts = remember { demo.totals(days) }
    var cursor by rememberSaveable { mutableIntStateOf(-1) }
    val sea = Color(0xFF70E8CF)
    Surface(shape = RoundedCornerShape(24.dp), color = Color(0xFF101D38), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(19.dp)) {
            Text(if (cursor < 0) "Платежи за последние 7 дней" else "Платежи · ${days.first + cursor} декабря",
                fontSize = 14.sp, color = Color(0xFFBDCBE7))
            Text((amounts.getOrNull(cursor) ?: amounts.sum()).rubles(), fontSize = 36.sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
            Spacer(Modifier.height(14.dp))
            Box {
                Canvas(Modifier.fillMaxWidth().height(104.dp)) {
                    val dx = size.width / amounts.size
                    val points = amounts.mapIndexed { i, amount ->
                        Offset((i + .5f) * dx, size.height * (.97f - .86f * amount / amounts.max()))
                    }
                    val curve = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        points.zipWithNext().forEach { (a, b) ->
                            val x = (a.x + b.x) / 2
                            cubicTo(x, a.y, x, b.y, b.x, b.y)
                        }
                    }
                    repeat(3) {
                        val y = size.height * (.1f + it * .42f)
                        drawLine(Color.White.copy(alpha = .12f), Offset(0f, y), Offset(size.width, y))
                    }
                    drawPath(curve, sea, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                    curve.lineTo(points.last().x, size.height)
                    curve.lineTo(points.first().x, size.height)
                    curve.close()
                    drawPath(curve, Brush.verticalGradient(listOf(sea.copy(alpha = .23f), Color.Transparent)))
                    points.forEachIndexed { index, point ->
                        drawCircle(sea, if (index == cursor) 6.dp.toPx() else 3.dp.toPx(), point)
                        if (index == cursor) drawCircle(Color(0xFF101D38), 3.dp.toPx(), point)
                    }
                }
                Row {
                    days.forEachIndexed { index, day ->
                        Box(Modifier.weight(1f).height(133.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (index == cursor) sea.copy(alpha = .09f) else Color.Transparent)
                            .clickable { cursor = if (index == cursor) -1 else index },
                            contentAlignment = Alignment.BottomCenter) {
                            Text(day.toString(), fontSize = 13.sp, color = if (index == cursor) sea else Color(0xFFBDCBE7))
                        }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Group {
        Item("Общее количество пользователей", value = demo.users.size.toString()) { open(usersPage) }
        Item("Услуги пользователей", value = demo.ledger.roots.size.toString()) { open(servicesPage) }
        Item("Текущие задачи", value = "1 ошибка", icon = Icons.Default.Warning, error = true) { open("job:8124") }
    }
    Label("Платежи")
    Group {
        demo.payments.take(3).forEach { PaymentLine(it, open = open) }
        TextButton(onClick = { open(payPage) }, modifier = Modifier.padding(start = 7.dp)) { Text("Все платежи") }
    }
}

@Composable
private fun PaymentLine(payment: Payment, showIds: Boolean = false, open: Open) {
    Item(
        name = if (showIds) "Пользователь #${payment.userId}" else demo.user(payment.userId).name,
        note = if (showIds) "ID ${payment.id} · ${payment.day}.12 · ${payment.time} · ${payment.system}"
            else "${payment.time} · ${payment.system}",
        value = payment.signedAmount()
    ) {
        open("payment:${payment.id}")
    }
}

@Composable
private fun <T> SearchableList(
    open: Open,
    searchRequested: Boolean,
    onFocused: () -> Unit,
    idHint: String,
    serviceFilter: String? = null,
    find: (String, IdFilter) -> List<T>,
    itemId: (T) -> Int,
    header: (@Composable () -> Unit)? = null,
    line: @Composable (T, Open) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(IdFilter.USER) }
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val matches = remember(query, filter, demo.ledger) { find(query, filter) }
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        header?.invoke()
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IdFilter.entries.filter { it != IdFilter.SERVICE || serviceFilter != null }.forEach { option ->
                HubTab(
                    selected = filter == option,
                    onClick = { filter = option },
                    label = { Text(if (option == IdFilter.SERVICE) serviceFilter.orEmpty() else option.label) },
                    leadingIcon = if (filter == option) {
                        { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }
                    } else null
                )
            }
        }
        HubField(
            value = query,
            onValueChange = { input ->
                val digits = input.trim().removePrefix("#")
                if (digits.all { it in '0'..'9' }) query = digits
            },
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp).focusRequester(requester),
            singleLine = true,
            placeholder = {
                Text(when (filter) {
                    IdFilter.USER -> "ID пользователя"
                    IdFilter.ID -> idHint
                    IdFilter.SERVICE -> serviceFilter.orEmpty()
                })
            },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = if (query.isNotEmpty()) {
                { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Очистить") } }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        if (matches.isEmpty()) {
            Group { Item("Нет данных") }
        } else {
            Surface(shape = RoundedCornerShape(19.dp), color = colors.surface) {
                key(query, filter) {
                    LazyColumn {
                        items(matches, key = { itemId(it) }) { entry ->
                            line(entry) { target ->
                                focus.clearFocus()
                                open(target)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Profile(user: User, open: Open) {
    val accounts = demo.accountsOf(user.id)
    Group {
        Column(Modifier.padding(17.dp)) {
            Text(user.name, fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Caption("${demo.login(user.id)} · #${user.id}")
            Spacer(Modifier.height(17.dp))
            Caption("Баланс")
            Text(demo.balance(user.id).rubles(), fontSize = 30.sp, fontWeight = FontWeight.Bold)
        }
        Item("Управлять аккаунтами", value = accounts.size.toString(), icon = pageIcon(accountsPage)) {
            open("owned:${user.id}")
        }
    }
    Label("Услуги пользователей")
    Group {
        demo.ledger.servicesOf(user.id).forEach { ServiceLine(it, open) }
        AddService(open, user.id)
    }
    UserWithdrawals(user.id, open)
    Label("Платежи")
    Group { demo.payments.filter { it.userId == user.id }.forEach { PaymentLine(it, open = open) } }
}

@Composable
private fun Directory(page: String, open: Open, searchRequested: Boolean, onFocused: () -> Unit) {
    val owner = page.substringAfter(':', "").toIntOrNull()
    val isAccount = page == accountsPage || owner != null
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(searchRequested) {
        if (searchRequested && !isAccount) {
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
    if (owner == null) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            sections.first { it.title == usersPage }.children.forEach { child ->
                val key = "$usersPage/$child"
                val selected = key == page || page == usersPage && child == "Профили"
                HubTab(selected, { if (!selected) open(key) }, { Text(child) })
            }
        }
    } else {
        Item(demo.user(owner).name, "User ID · $owner") { open("user:$owner") }
    }
    HubField(
        value = query, onValueChange = { query = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp).focusRequester(requester),
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (query.isBlank()) null else {
            { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Очистить") } }
        },
        placeholder = { Text(if (isAccount) "Фильтр..." else "Глобальный поиск по пользователям...", fontSize = 13.sp) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
    Group {
        if (isAccount) {
            val matches = demo.accounts.filter { a ->
                (owner == null || owner == a.userId) &&
                    "${a.type} ${a.value} ${a.userId} ${demo.user(a.userId).name}".contains(query.trim().removePrefix("#"), true)
            }
            if (matches.isEmpty()) Item("Нет данных")
            matches.forEach { a ->
                val main = if (a.primary) " · основной" else ""
                Item(a.value, "${a.type}$main · #${a.userId}") { open("account:${demo.accounts.indexOf(a)}") }
            }
        } else {
            val matches = demo.find(query)
            if (matches.isEmpty()) Item("Нет данных")
            matches.forEach { u ->
                Item(u.name, "#${u.id} · ${demo.login(u.id)}", demo.balance(u.id).rubles()) { open("user:${u.id}") }
            }
        }
    }
}

@Composable
fun Pages(page: String, open: Open, connect: () -> Unit, searchRequested: Boolean, onFocused: () -> Unit) {
    when (page) {
        catalogPage, eventsPage -> return CatalogList(page, open, searchRequested, onFocused)
        payPage -> return SearchableList(open, searchRequested, onFocused, "ID платежа",
            find = demo::findPayments, itemId = { it.id }) { payment, navigate ->
            PaymentLine(payment, showIds = true, open = navigate)
        }
        servicesPage -> return SearchableList(open, searchRequested, onFocused, "ID услуги пользователя",
            "ID услуги", demo.ledger::findServices, { it.id }, header = { AddService(open) }) { service, navigate ->
            ServiceLine(service, navigate)
        }
        withdrawalsPage -> return SearchableList(open, searchRequested, onFocused, "ID списания",
            "US ID", demo.ledger::findWithdrawals, { it.id }) { withdrawal, navigate ->
            WithdrawalLine(withdrawal, navigate)
        }
    }
    val id = page.substringAfter(':', "").toIntOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)) {
        when {
            page == homePage -> Dashboard(open)
            page == libraryPage -> key(demo.cloud.user) { Library(open, searchRequested, onFocused) }
            page.startsWith("local:") -> LocalDocument(page.substringAfter(':'), open)
            page.startsWith("published:") -> RemoteDocument(requireNotNull(id), open)
            page == cloudPage || page.startsWith("SHM Cloud/") -> CloudScreen(page, open)
            page.startsWith("tariff:") -> {
                val tariff = demo.directory.items.find { it.id == id }
                if (tariff == null) Caption("Услуга не найдена") else TariffDetails(tariff, open)
            }
            page.startsWith("event:") -> EventDetails(requireNotNull(id), open)
            page == menuPage -> {
                Group {
                    Item("Подключить OTHER", "Только чтение", icon = Icons.Default.Lock, onClick = connect)
                    Item(panelPage, icon = pageIcon(panelPage)) { open(panelPage) }
                }
                sections.forEach { section ->
                    if (section.children.isEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Group { Item(section.title, icon = pageIcon(section.title)) { open(section.title) } }
                    } else {
                        Label(section.title)
                        Group {
                            section.children.forEach { name ->
                                val route = "${section.title}/$name"
                                Item(name, icon = pageIcon(route)) { open(route) }
                            }
                        }
                    }
                }
            }
            page == usersPage || page == profilesPage || page == accountsPage ||
                page.startsWith("owned:") -> Directory(page, open, searchRequested, onFocused)
            page.startsWith("user:") -> Profile(demo.user(requireNotNull(id)), open)
            page.startsWith("account:") -> {
                val a = demo.accounts[requireNotNull(id)]
                Group {
                    Item("Аккаунт", a.value)
                    Item("Тип", value = a.type)
                    Item("Основной", value = if (a.primary) "Да" else "Нет")
                    Item(demo.user(a.userId).name, "Открыть профиль пользователя · #${a.userId}") { open("user:${a.userId}") }
                }
            }
            page.startsWith("payment:") -> {
                val p = demo.payment(requireNotNull(id))
                Group {
                    Item("ID", value = p.id.toString())
                    Item("Сумма", value = p.amount.rubles())
                    Item("Плат. система", value = p.system)
                    Item("Дата", value = "${p.day} декабря · ${p.time}")
                    Item(demo.user(p.userId).name, "Пользователь #${p.userId}") { open("user:${p.userId}") }
                }
                UserWithdrawals(p.userId, open)
            }
            page.startsWith("service:") -> {
                val service = demo.ledger.services.find { it.id == id }
                if (service == null) Caption("Услуга не найдена") else ServiceDetails(service, open)
            }
            page.startsWith("withdrawal:") -> {
                val charge = demo.ledger.withdrawals.find { it.id == id }
                if (charge == null) Caption("Списание не найдено") else WithdrawalDetails(charge, open)
            }
            page == tasksPage || page == "Задачи/Текущие задачи" || page == "Задачи/Архив задач" -> {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sections.first { it.title == tasksPage }.children.forEach { name ->
                        HubTab(page == "Задачи/$name" || page == tasksPage && name == "Текущие задачи",
                            { open("Задачи/$name") }, { Text(name) })
                    }
                }
                Group {
                    demo.tasks.filter { it.error == (page != "Задачи/Архив задач") }.forEach { t ->
                        Item(t.event, "${demo.user(t.userId).name} · ${t.time}",
                            if (t.error) "Ошибка" else "Успешно", error = t.error) { open("job:${t.id}") }
                    }
                }
            }
            page.startsWith("job:") -> {
                val task = demo.tasks.first { it.id == id }
                Group {
                    Item("Событие", value = task.event)
                    Item("Статус", value = if (task.error) "Ошибка" else "Успешно", error = task.error)
                    task.serviceId?.let { serviceId ->
                        val service = demo.ledger.service(serviceId)
                        Item(service.name, task.failure.orEmpty()) { open("service:$serviceId") }
                    }
                    Item(demo.user(task.userId).name, "Пользователь #${task.userId}") { open("user:${task.userId}") }
                }
                Label("Платежи")
                Group { demo.payments.filter { it.userId == task.userId }.forEach { PaymentLine(it, open = open) } }
            }
            else -> {
                val group = sections.firstOrNull { it.title == page }
                val links = group?.children.orEmpty()
                if (links.isNotEmpty()) Group {
                    links.forEach { name ->
                        val route = "$page/$name"
                        Item(name, icon = pageIcon(route)) { open(route) }
                    }
                } else Group { Item(page.replace("/", " / "), "Раздел пока недоступен в демо-версии.") }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

internal val connectedRoutes = setOf(homePage, usersPage, profilesPage, payPage, menuPage, panelPage) +
    ReadSection.entries.map { it.route } + listOf(tasksPage, "Сервера", "Услуги", "Настройки")

internal fun readPage(route: String) = when (route) {
    homePage -> ReadPage.HOME
    usersPage, profilesPage -> ReadPage.USERS
    payPage -> ReadPage.PAYMENTS
    else -> null
}

@Composable
internal fun HubMenu(open: Open, host: String?, connect: () -> Unit, exit: () -> Unit) {
    val live = host != null
    @Composable
    fun entry(title: String, route: String) {
        if (live && route !in connectedRoutes) {
            Box(Modifier.alpha(.53f).semantics { disabled() }) { Item(title, icon = pageIcon(route)) }
        } else Item(title, icon = pageIcon(route)) { open(route) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Group {
            if (live) Item("Выйти", host.orEmpty(), icon = Icons.Default.Lock, onClick = exit)
            else Item("Подключить SHM", "Только чтение", icon = Icons.Default.Lock, onClick = connect)
            entry(panelPage, panelPage)
        }
        sections.forEach { section ->
            if (section.children.isEmpty()) {
                Spacer(Modifier.height(10.dp))
                Group { entry(section.title, section.title) }
            } else {
                Label(section.title)
                Group {
                    section.children.forEach { name -> entry(name, "${section.title}/$name") }
                }
            }
        }
    }
}

@Composable
internal fun ShmData(
    connection: ShmConnection, route: String, open: Open,
    searchRequested: Boolean, onFocused: () -> Unit
) {
    val remote = remoteSection(route)
    if (remote != null) {
        SectionBrowser(connection, remote, open, searchRequested, onFocused)
        return
    }
    val page = readPage(route) ?: return
    var payment by remember { mutableStateOf<ShmPayment?>(null) }
    var selectedUser by remember { mutableStateOf<ShmUser?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (connection.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (connection.error.isNotEmpty()) {
            Text(connection.error, Modifier.padding(vertical = 10.dp), color = colors.error)
        }
        if (page == ReadPage.HOME) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Caption(connection.server?.host.orEmpty())
                        if (connection.updated.isNotEmpty()) Caption("Обновлено в ${connection.updated}")
                    }
                    IconButton(enabled = !connection.busy, onClick = { connection.refresh(ReadPage.HOME) }) {
                        Icon(Icons.Default.Refresh, "Обновить")
                    }
                }
                connection.overview?.let { report ->
                    PaymentChart(report.days)
                    Spacer(Modifier.height(8.dp))
                    Caption("По Москве, без ручных зачислений")
                    Spacer(Modifier.height(14.dp))
                    Group {
                        Item("Общее количество пользователей", value = report.userCount.toString()) { open(usersPage) }
                        Item("Услуги пользователей", value = report.services.toString()) { open(servicesPage) }
                    }
                    TextButton(onClick = { open("Аналитика") }) { Text("Аналитика") }
                    Label("Платежи")
                    Group {
                        connection.recent.forEach { p -> LivePayment(p) { payment = p } }
                        TextButton(onClick = { open(payPage) }, modifier = Modifier.padding(start = 7.dp)) {
                            Text("Все платежи")
                        }
                    }
                    Label("Услуги по статусу")
                    Group {
                        report.byStatus.entries.sortedByDescending { it.value }.forEach { (status, count) ->
                            Item(when (status) {
                                "ACTIVE" -> "Активна"
                                "BLOCK" -> "Заблокирована"
                                "NOT PAID" -> "Не оплачена"
                                "PROGRESS" -> "В обработке"
                                "INIT" -> "Создается"
                                "ERROR" -> "Ошибка"
                                else -> status
                            }, value = count.toString())
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        } else {
            LiveList(connection, page, searchRequested, onFocused, open, { selectedUser = it }, { payment = it })
        }
    }
    selectedUser?.let { user ->
        HubOverlay("Пользователь #${user.id}", { selectedUser = null }, true) {
            Group {
                Item("Полное имя", user.name.ifBlank { "Не указано" })
                Item("Баланс", value = user.balance?.rubles().orEmpty())
                Item("Заблокирован", value = if (user.blocked) "Да" else "Нет")
                for (target in listOf(ReadSection.ACCOUNTS, ReadSection.PERSONAL, ReadSection.SERVICES,
                    ReadSection.WITHDRAWALS, ReadSection.BONUSES, ReadSection.STORAGE)) {
                    Item(target.title, icon = pageIcon(target.route)) {
                        selectedUser = null
                        connection.navigateTo(ReadQuery(target, "user_id", user.id.toString()))
                        open(target.route)
                    }
                }
                Item("Платежи", icon = pageIcon(payPage)) {
                    selectedUser = null
                    connection.filterPayments(user.id)
                    open(payPage)
                }
            }
        }
    }
    payment?.let { row ->
        HubOverlay("Просмотр платежа", { payment = null }, true) {
            Group {
                Item("ID", value = row.id.toString())
                Item("Пользователь", value = row.user.toString()) {
                    payment = null
                    connection.filterUser(row.user)
                    open(usersPage)
                }
                Item("Списания пользователя") {
                    payment = null
                    connection.navigateTo(ReadQuery(ReadSection.WITHDRAWALS, "user_id", row.user.toString()))
                    open(withdrawalsPage)
                }
                Item("Сумма", value = row.amount.rubles())
                Item("Плат. система", row.system)
                Item("Дата", row.date)
            }
        }
    }
}

@Composable
private fun LivePayment(p: ShmPayment, select: () -> Unit) {
    Item("Пользователь #${p.user}", "ID ${p.id} · ${p.date}\n${p.system}",
        p.amount.rubles(), error = p.amount.signum() < 0, onClick = select)
}

@Composable
private fun LiveList(
    connection: ShmConnection, page: ReadPage, searchRequested: Boolean, onFocused: () -> Unit,
    openSection: Open, selectUser: (ShmUser) -> Unit, selectPayment: (ShmPayment) -> Unit
) {
    val users = page == ReadPage.USERS
    val query = if (users) connection.userSearch else connection.paySearch
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
    fun fetch(offset: Int = 0) {
        focus.clearFocus()
        connection.refresh(page, offset)
    }
    if (users) UserSectionLinks(openSection)
    if (!users) Row {
        listOf(true, false).forEach { owner ->
            HubTab(connection.byUser == owner, {
                if (connection.byUser != owner && !connection.busy) {
                    connection.byUser = owner
                    fetch()
                }
            }, { Text(if (owner) "Пользователь" else "ID") })
        }
    }
    HubField(query, { input ->
        if (!connection.busy) {
            if (users) connection.userSearch = input.take(128)
            else {
                val value = input.trim().removePrefix("#")
                if (value.isBlank() || value.all(Char::isDigit) && value.toLongOrNull() != null)
                    connection.paySearch = value
            }
        }
    }, modifier = Modifier.padding(top = 8.dp).focusRequester(requester),
        placeholder = {
            Text(when {
                users -> "ID, логин или имя"
                connection.byUser -> "ID пользователя"
                else -> "ID платежа"
            })
        }, leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (query.isBlank()) null else {
            { IconButton(onClick = { connection.resetFilter(page) }) { Icon(Icons.Default.Close, "Очистить") } }
        }, keyboardOptions = KeyboardOptions(
            keyboardType = if (users) KeyboardType.Text else KeyboardType.Number, imeAction = ImeAction.Search,
            autoCorrectEnabled = false), keyboardActions = KeyboardActions(onSearch = { fetch() }))
    val batch = if (users) connection.users else connection.payments
    val offset = if (users) connection.userOffset else connection.payOffset
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val count = batch?.rows?.size ?: 0
        val total = batch?.total ?: 0
        Caption(if (count == 0) "" else "${offset + 1}–${offset + count} из $total")
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { fetch() }, enabled = !connection.busy) { Text("Искать") }
        IconButton(onClick = { fetch(offset - pageSize) }, enabled = !connection.busy && offset > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Предыдущая страница")
        }
        IconButton(onClick = { fetch(offset + pageSize) },
            enabled = !connection.busy && offset + count < total && count > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Следующая страница")
        }
    }
    key(page, offset, batch) {
        Surface(shape = RoundedCornerShape(19.dp), color = colors.surface) {
            LazyColumn {
                if (batch?.rows?.isEmpty() == true) item { Item("Нет данных") }
                if (users) items(connection.users?.rows.orEmpty()) { user ->
                    Item(user.name.take(65).ifBlank { "Пользователь #${user.id}" },
                        "#${user.id}" + if (user.blocked) " · Заблокирован" else "",
                        user.balance?.rubles().orEmpty()) {
                        focus.clearFocus()
                        selectUser(user)
                    }
                } else items(connection.payments?.rows.orEmpty()) { p ->
                    LivePayment(p) {
                        focus.clearFocus()
                        selectPayment(p)
                    }
                }
            }
        }
    }
}

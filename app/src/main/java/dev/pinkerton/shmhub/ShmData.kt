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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.vectorResource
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
internal fun HubMenu(open: Open, connection: ShmConnection?, connect: () -> Unit, exit: () -> Unit) {
    val host=connection?.server?.host
    var folded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(emptyList<String>()) }
    val live = host != null
    val (unlockMode, changeUnlockMode) = LocalUnlockMode.current
    val context = LocalContext.current
    var showUnlockSheet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val deviceSecure = remember(context, showUnlockSheet) { canUnlockDevice(context) }
    @Composable
    fun entry(title: String, route: String) {
        if (live && route !in connectedRoutes) {
            Box(Modifier.alpha(.53f).semantics { disabled() }) { Item(title, icon = pageIcon(route)) }
        } else Item(title, icon = pageIcon(route)) { open(route) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Group {
            if (live) Item("Выйти", host.orEmpty(), icon = Icons.Default.Lock, onClick = exit)
            else Item("Подключить SHM", icon = Icons.Default.Lock, onClick = connect)
            entry(panelPage, panelPage)
            if (connection!=null) Item("Загрузка данных",value="${connection.downloads.saved.size} из ${connection.downloads.options.parts.size}") {
                connection.downloads.dialog=true
            }
            Item(
                "Защита входа",
                value = if (deviceSecure) unlockMode.label else "Нет блокировки",
                icon = ImageVector.vectorResource(R.drawable.ic_key_round),
                onClick = { showUnlockSheet = true }
            )
        }
        ThemePicker()
        if (connection!=null) PanelMenu(connection,open)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={ folded=emptyList() }) { Text("Развернуть все") }
            TextButton(onClick={ folded=sections.filter { it.children.isNotEmpty() }.map { it.title } }) { Text("Свернуть все") }
        }
        sections.forEach { section ->
            if (section.children.isEmpty()) {
                Spacer(Modifier.height(10.dp))
                Group { entry(section.title, section.title) }
            } else {
                val collapsed=section.title in folded
                TextButton(onClick={ folded=if (collapsed) folded-section.title else folded+section.title },
                    modifier=Modifier.fillMaxWidth()) {
                    Text(section.title,Modifier.weight(1f))
                    Icon(if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                        if (collapsed) "Развернуть" else "Свернуть")
                }
                if (!collapsed) Group {
                    section.children.forEach { name -> entry(name, "${section.title}/$name") }
                }
            }
        }
    }
    if (showUnlockSheet) {
        UnlockModeSheet(
            mode = unlockMode,
            deviceSecure = deviceSecure,
            canLockNow = live && connection != null && connection.keepSession && unlockMode.enabled && deviceSecure,
            onSelect = changeUnlockMode,
            onLockNow = {
                showUnlockSheet = false
                connection?.lockNow()
            },
            close = { showUnlockSheet = false }
        )
    }
}

@Composable
internal fun ShmData(
    connection: ShmConnection, route: String, open: Open,
    searchRequested: Boolean, owner: Long?, revision: Int, navigation: SectionNavigation?, deleted: () -> Unit, onFocused: () -> Unit
) {
    if (route.startsWith("user:")) {
        val id = route.substringAfter(':').toLongOrNull() ?: return
        ProfileScreen(connection, id, revision, open, deleted)
        return
    }
    val remote = remoteSection(route)
    if (remote != null) {
        key(revision) {
            SectionBrowser(connection, remote, open, searchRequested, onFocused, owner, navigation)
        }
        return
    }
    val page = readPage(route) ?: return
    var createPayment by remember { mutableStateOf(false) }
    var paymentRevision by remember { mutableIntStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    if (createPayment) StartBillingAction(connection,owner,true,{ createPayment = false }) {
        createPayment = false
        paymentRevision++
        android.widget.Toast.makeText(context,it.message,android.widget.Toast.LENGTH_SHORT).show()
    }
    fun showPayment(row: ShmPayment) = open(BillingTarget(CardKind.PAYMENT, row.id, row.user).route)
    if (owner != null && page == ReadPage.PAYMENTS) {
        Column(Modifier.fillMaxSize()) {
            Row {
                TextButton(onClick = { createPayment = true }, enabled = !connection.busy) { Text("Начислить платеж") }
                TableButton(connection,TableSource(Endpoint.PAYMENTS,owner=owner),open)
            }
            key(paymentRevision) { ProfilePayments(connection, owner, revision) { showPayment(it) } }
        }
    } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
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
                        connection.recent.forEach { p -> LivePayment(p) { showPayment(p) } }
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
            if (page == ReadPage.PAYMENTS) {
                TextButton(onClick = { createPayment = true }, enabled = !connection.busy) { Text("Начислить платеж") }
            }
            LiveList(connection, page, searchRequested, onFocused, open, { open("user:${it.id}") }, { showPayment(it) })
        }
    }

}

@Composable
internal fun LivePayment(p: ShmPayment, select: () -> Unit) {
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
    if (users) {
        UserSectionLinks(openSection)
        var creating by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf("") }
        TextButton(onClick = { creating = true },enabled = !connection.busy) { Text(PeopleKind.USER.title) }
        if (creating) PeopleForm(connection,PeopleKind.USER,null,null,false,{ creating = false }) {
            creating = false
            notice = it
        }
        if (notice.isNotBlank()) HubOverlay("Профили",{ notice = "" },bottom = true,secure = true) {
            Text(notice)
            HubAction({ notice = "" },Modifier.fillMaxWidth()) { Text("Закрыть") }
        }
    }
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
    val part=if (users) DownloadPart.USERS else DownloadPart.PAYMENTS
    connection.downloads.saved[part]?.let { info ->
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Caption("Копия на устройстве · "+savedTime(info.time)) }
            TextButton(onClick={ connection.downloads.refresh(setOf(part)) },enabled=connection.downloads.active!=part) {
                Text("Обновить")
            }
        }
    }
    val batch = if (users) connection.users else connection.payments
    val offset = if (users) connection.userOffset else connection.payOffset
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val count = batch?.rows?.size ?: 0
        val total = batch?.total ?: 0
        Caption(if (count == 0) "" else "${offset + 1}–${offset + count} из $total")
        Spacer(Modifier.weight(1f))
        TableButton(connection,TableSource(if (users) Endpoint.USERS else Endpoint.PAYMENTS),openSection)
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

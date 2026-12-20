package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first

@Composable
internal fun <T : Any> CardData(
    connection: ShmConnection, id: Long, revision: Int, offset: Int = 0,
    preview: (@Composable () -> Unit)? = null, fetch: (ShmApi) -> T, content: @Composable (T) -> Unit
) {
    var retry by remember(id) { mutableIntStateOf(0) }
    var data by remember(id, revision, offset, retry) { mutableStateOf<T?>(null) }
    var failure by remember(id, revision, offset, retry) { mutableStateOf("") }
    LaunchedEffect(id, revision, offset, retry) {
        snapshotFlow { connection.busy }.first { !it }
        connection.readCard(fetch) { data = it }
        snapshotFlow { connection.busy }.first { !it }
        if (data == null) failure = connection.error.ifBlank { "Не удалось получить данные" }
    }
    when {
        data != null -> content(requireNotNull(data))
        failure.isNotBlank() -> Column(Modifier.padding(20.dp)) {
            preview?.invoke()
            Text(failure, color = colors.error)
            TextButton(onClick = { retry++ }) { Text("Повторить") }
        }
        else -> Column {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            preview?.invoke()
        }
    }
}

@Composable
internal fun FieldRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 45.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 19.sp)
        Text(value.ifBlank { "Нет" }, Modifier.weight(1.22f), fontSize = 15.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun Amount(label: String, amount: String) {
    Text(label, fontSize = 13.sp, color = colors.onSurfaceVariant)
    Text(amount, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 25.sp)
}

@Composable
internal fun ProfileScreen(connection: ShmConnection, id: Long, revision: Int, open: Open, deleted: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var notice by remember(id, revision) { mutableStateOf("") }
    var action by remember(id) { mutableStateOf<ProfileAction?>(null) }
    var cabinet by remember(id) { mutableStateOf<Pair<CabinetAddress,String>?>(null) }
    var editing by remember(id) { mutableStateOf(false) }
    var saved by remember(id, revision) { mutableIntStateOf(0) }
    var account by remember(id, revision) { mutableStateOf<ProfileAccount?>(null) }
    var json by remember(id) { mutableStateOf(false) }
    fun related(route: String) = open("user:$id>$route")
    CardData(connection, id, revision, saved,
        preview = { DownloadPreview(connection.downloads,Endpoint.USERS,id) },
        fetch = { it.profile(id) }) { user ->
        LaunchedEffect(user) { connection.openUsers[id]=user.name.ifBlank { user.login } }
        if (editing) ProfileEditor(user,connection,{ editing = false }) {
            editing = false
            notice = "Пользователь успешно сохранен"
            saved++
        }
        action?.let { kind ->
            UserActionForm(connection, user, kind, { action = null }) { result, address ->
                action = null
                when {
                    kind == ProfileAction.DELETE -> {
                        android.widget.Toast.makeText(context, result.message, android.widget.Toast.LENGTH_SHORT).show()
                        deleted()
                    }
                    address != null && result.cabinetLink != null -> cabinet = address to result.cabinetLink
                    else -> {
                        notice = result.message
                        saved++
                    }
                }
            }
        }
        cabinet?.let { (address,link) ->
            ClientCabinet(id, address, link) { cabinet = null }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 30.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Label("Основная информация") }
                    TextButton(onClick = { editing = true }, enabled = !connection.busy) { Text("Изменить") }
                }
                if (notice.isNotBlank()) Text(notice, color = colors.primary,
                    modifier = Modifier.padding(vertical = 8.dp))
                Group {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Caption("Полное имя")
                        Text(user.name.ifBlank { "Не указано" }, fontSize = 21.sp,
                            fontWeight = FontWeight.SemiBold, lineHeight = 27.sp)
                    }
                    HorizontalDivider(color = colors.surfaceVariant)
                    FieldRow("Логин", user.login)
                    FieldRow("ID", id.toString())
                    FieldRow("Телефон", user.phone)
                    if (user.groupId != null && user.groupId > 0) {
                        Item("Группа", joinInfo("#${user.groupId}", user.group)) { open("user-group:${user.groupId}") }
                    } else FieldRow("Группа", user.group)
                    if (id != 1L) FieldRow("Заблокирован", user.blocked)
                    if (user.agent != null && user.agent != id) {
                        Item("ID агента", value = user.agent.toString()) { open("user:${user.agent}") }
                    } else FieldRow("ID агента", user.agent?.toString().orEmpty())
                    FieldRow("Партнерский %", user.percent)
                    Item("Комментарий", user.comment.ifBlank { "Нет" })
                    HorizontalDivider(color = colors.surfaceVariant)
                    if (user.settings != null) Item("Настройки (JSON)", "Чувствительные поля скрыты") { json = true }
                    else Item("Настройки (JSON)", "Не удалось прочитать настройки")
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in listOf(ProfileAction.CABINET,ProfileAction.PASSWORD)) {
                        HubAction({ action = kind },Modifier.weight(1f),secondary = true,enabled = !connection.busy) {
                            Text(kind.confirm)
                        }
                    }
                }
            }
            item {
                Label("Финансы")
                Group {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) { Amount("Баланс", user.balance) }
                        Column(Modifier.weight(1f)) { Amount("Бонусы", user.bonus) }
                    }
                    HorizontalDivider(color = colors.surfaceVariant)
                    Item("Начислить платеж", icon = pageIcon(payPage)) { action = ProfileAction.PAY }
                    Item("Начислить бонус", icon = pageIcon(ReadSection.BONUSES.route)) { action = ProfileAction.BONUS }
                    HorizontalDivider(color = colors.surfaceVariant)
                    FieldRow("Скидка %", user.discount)
                    FieldRow("Кредит", user.credit)
                    FieldRow("Безлимит", user.unlimited)
                    FieldRow("Ограничение автоплатежа", user.limit)
                    FieldRow("Автоплатежи", user.automatic)
                }
            }
            item {
                Label("Аккаунты")
                Group {
                    when {
                        user.accounts == null -> Item("Не удалось загрузить аккаунты")
                        user.accounts.isEmpty() -> Item("Нет аккаунтов")
                        else -> user.accounts.forEach { entry ->
                            Item(entry.label, entry.login) { account = entry }
                        }
                    }
                    HorizontalDivider(color = colors.surfaceVariant)
                    Item("Аккаунты", icon = pageIcon(accountsPage)) { related(accountsPage) }
                }
            }
            item {
                Label("Дополнительные поля")
                Group { user.additional.forEach { (name,value) -> FieldRow(name,value) } }
            }
            item {
                Label("Даты")
                Group { user.dates.forEach { (name, value) -> FieldRow(name, value) } }
            }
            item {
                Label("Пользователь #$id")
                Group {
                    for (route in listOf(servicesPage, withdrawalsPage, payPage, ReadSection.BONUSES.route,
                        ReadSection.PERSONAL.route, ReadSection.STORAGE.route, ReadSection.PROMO.route,
                        ReadSection.JOBS.route, ReadSection.ARCHIVE.route)) {
                        Item(route.substringAfterLast('/'), icon = pageIcon(route)) { related(route) }
                    }
                }
            }
            if (user.id != 1L && user.groupId != 1L) item {
                HubAction({ action = ProfileAction.DELETE }, Modifier.fillMaxWidth().padding(top = 22.dp),
                    danger = true, enabled = !connection.busy) { Text("Удалить") }
            }
        }
        account?.let { selected ->
            ClientRecordScreen(connection, selected, { route ->
                account = null
                if (route != "user:$id") open(route)
            },{ message ->
                notice = message
                account = null
                saved++
            }) { account = null }
        }
        if (json && user.settings != null) {
            ReadOnlyCode("Пользователь #$id", "Настройки (JSON)", remember(user) { user.settings.lines() },
                "JSON", { json = false })
        }
    }
}

@Composable
internal fun ProfilePayments(connection: ShmConnection, owner: Long, revision: Int, select: (ShmPayment) -> Unit) {
    var offset by rememberSaveable(owner) { mutableIntStateOf(0) }
    CardData(connection, owner, revision, offset, fetch = { api ->
        api.payments(owner.toString(), true, offset).also { batch ->
            if (batch.rows.any { it.user != owner }) throw ConnectionIssue.Failure("Пользователь платежа не совпадает")
        }
    }) { batch ->
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Label("Пользователь #$owner")
            Row(verticalAlignment = Alignment.CenterVertically) {
                val end = offset + batch.rows.size
                Caption(if (batch.rows.isEmpty()) "Нет данных" else "${offset + 1}–$end из ${batch.total}")
                Spacer(Modifier.weight(1f))
                IconButton({ offset -= pageSize }, enabled = offset > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Предыдущая страница")
                }
                IconButton({ offset += pageSize }, enabled = end < batch.total && batch.rows.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Следующая страница")
                }
            }
            LazyColumn {
                items(batch.rows) { payment -> LivePayment(payment) { select(payment) } }
            }
        }
    }
}

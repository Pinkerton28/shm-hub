package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

@Composable
internal fun ColumnScope.ShmData(connection: ShmConnection) {
    val page = connection.tab
    val home = page == ReadPage.HOME
    val users = page == ReadPage.USERS
    val focus = LocalFocusManager.current
    var payment by remember { mutableStateOf<ShmPayment?>(null) }
    fun fetch(offset: Int = 0) {
        focus.clearFocus()
        connection.refresh(offset)
    }
    Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(page.title, Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
            if (connection.updated.isNotEmpty()) Caption(connection.updated)
            IconButton(onClick = { fetch() }, enabled = !connection.busy) { Icon(Icons.Default.Refresh, "Обновить") }
        }
        if (home) {
            val report = connection.overview
            if (report != null) Column(Modifier.verticalScroll(rememberScrollState())) {
                Group {
                    Column(Modifier.padding(16.dp)) {
                        Caption("Платежи за последние 7 дней")
                        Text(report.days.values.fold(BigDecimal.ZERO, BigDecimal::add).rubles(),
                            fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Caption("По Москве, без ручных зачислений")
                    }
                    val max = report.days.values.maxOf { it.abs() }.toFloat().coerceAtLeast(1f)
                    report.days.forEach { (day, value) ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Caption(day.format(DateTimeFormatter.ofPattern("dd.MM")))
                            LinearProgressIndicator(
                                progress = { value.abs().toFloat() / max }, modifier = Modifier.weight(1f),
                                color = if (value.signum() < 0) colors.error else colors.primary
                            )
                            Text(value.rubles(), fontSize = 14.sp)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Spacer(Modifier.height(12.dp))
                Group {
                    Item("Пользователи", value = report.userCount.toString()) { connection.select(ReadPage.USERS) }
                    Item("Услуги пользователей", value = report.services.toString())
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
        } else {
            val query = if (users) connection.userSearch else connection.paySearch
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
            }, placeholder = {
                Text(when {
                    users -> "ID, логин или имя"
                    connection.byUser -> "ID пользователя"
                    else -> "ID платежа"
                })
            }, leadingIcon = {
                IconButton(onClick = { fetch() }) { Icon(Icons.Default.Search, "Искать") }
            }, trailingIcon = if (query.isBlank()) null else {
                { IconButton(onClick = { connection.resetFilter() }) { Icon(Icons.Default.Close, "Очистить") } }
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
                LazyColumn(Modifier.fillMaxSize()) {
                    if (batch?.rows?.isEmpty() == true) item { Caption("Нет данных") }
                    if (users) items(connection.users?.rows.orEmpty()) { user ->
                        Item("Пользователь #${user.id}", user.name.take(65) + if (user.blocked) " · Заблокирован" else "",
                            user.balance?.rubles().orEmpty()) {
                            focus.clearFocus()
                            connection.filterPayments(user.id)
                        }
                        HorizontalDivider(color = colors.surfaceVariant)
                    } else items(connection.payments?.rows.orEmpty()) { p ->
                        Item("Пользователь #${p.user}", "ID ${p.id} · ${p.date}\n${p.system}",
                            p.amount.rubles(), error = p.amount.signum() < 0) { payment = p }
                        HorizontalDivider(color = colors.surfaceVariant)
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly) {
        ReadPage.entries.forEach { dest ->
            HubTab(page == dest, {
                focus.clearFocus()
                connection.select(dest)
            }, { Text(dest.title) })
        }
    }
    payment?.let { row ->
        HubOverlay("Просмотр платежа", { payment = null }, true) {
            Group {
                Item("ID", value = row.id.toString())
                Item("Пользователь", value = row.user.toString())
                Item("Сумма", value = row.amount.rubles())
                Item("Плат. система", row.system)
                Item("Дата", row.date)
            }
        }
    }
}

package dev.pinkerton.shmhub

import java.math.BigDecimal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun Form(
    title: String, action: String, dismiss: () -> Unit,
    submit: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
                error?.let { Text(it, color = colors.error) }
            }
        },
        confirmButton = {
            Button(onClick = {
                try {
                    submit()
                } catch (e: IllegalArgumentException) {
                    error = e.message?.takeIf { it.any { c -> c in 'А'..'я' } } ?: "Проверьте значения полей"
                } catch (_: java.time.DateTimeException) {
                    error = "Введите дату в формате ДД.ММ.ГГГГ"
                }
            }) { Text(action) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Отмена") } }
    )
}

@Composable
internal fun Field(title: String, value: String, number: Boolean = true, change: (String) -> Unit) {
    val decimal = title == "Стоимость" || title == "Цена" || title == "Период услуги"
    OutlinedTextField(
        value, { if (decimal || !number || it.all(Char::isDigit)) change(it) },
        label = { Text(title) }, modifier = Modifier.fillMaxWidth(),
        singleLine = title !in listOf("Settings", "Описание", "Конфигурация", "Настройки", "Исходный код", "Команда *"),
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else if (number) KeyboardType.Number else KeyboardType.Text)
    )
}

@Composable
internal fun <T> Pick(label: String, value: T, choices: List<T>, name: (T) -> String, choose: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Caption(label)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(name(value))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                choices.forEach { option ->
                    DropdownMenuItem(text = { Text(name(option)) }, onClick = {
                        expanded = false
                        choose(option)
                    })
                }
            }
        }
    }
}

private fun settingsObject(text: String): String {
    val parsed = runCatching { JSONObject(text) }.getOrNull()
    require(parsed != null) { "Settings должны содержать объект JSON" }
    return parsed.toString()
}

fun nextName(id: Int?): String = when (id) {
    null -> "Не изменять"
    0 -> "Удалить по истечению"
    else -> demo.directory.items.find { it.id == id }?.title ?: "#$id"
}

@Composable
fun AddService(open: Open, userId: Int? = null) {
    var show by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { show = true }) { Text("Добавить") }
    if (!show) return
    var owner by rememberSaveable { mutableIntStateOf(userId ?: demo.users.first().id) }
    val tariffs = demo.directory.active.filter { it.available }
    if (tariffs.isEmpty()) {
        Form("Новая услуга пользователя", "Закрыть", { show = false }, { show = false }) {
            Text("Нет доступных услуг")
        }
        return
    }
    var tariffId by rememberSaveable { mutableIntStateOf(tariffs.first().id) }
    val tariff = tariffs.find { it.id == tariffId } ?: tariffs.first()
    var price by rememberSaveable(tariffId) { mutableStateOf(tariff.cost.toString()) }
    var period by rememberSaveable(tariffId) { mutableStateOf("1") }
    var settings by rememberSaveable { mutableStateOf("{}") }
    Form("Новая услуга пользователя", "Создать", { show = false }, {
        val id = demo.ledger.nextId()
        demo.applyDemo(demo.order(owner, tariff, parseCost(price), period.toInt(), settingsObject(settings)))
        show = false
        open("service:$id")
    }) {
        Pick("Пользователь", owner, demo.users.map { it.id }, { "#$it · ${demo.user(it).name}" }) { owner = it }
        Pick("Услуга", tariffId, tariffs.map { it.id }, { nextName(it) }) { tariffId = it }
        Field("Стоимость", price) { price = it }
        if (tariff.period == "1") Field("Период (мес)", period) { period = it }
        else Caption(if (tariff.instant) "Мгновенная услуга" else "Период услуги · ${tariff.period}")
        Field("Settings", settings, false) { settings = it }
        val sum = runCatching { parseCost(price) * period.toInt().toBigDecimal() }.getOrNull()
        val balance = demo.balance(owner)
        Caption("Баланс ${balance.rubles()}")
        if (sum != null) {
            Text("Итого ${sum.rubles()}")
            if (sum > balance && !tariff.credit) Text("Недостаточно средств. Услуга останется неоплаченной.", color = colors.error)
        }
    }
}

@Composable
fun ServiceActions(service: UserService) {
    var mode by rememberSaveable { mutableStateOf("") }
    val close = { mode = "" }
    val id = service.id
    val status = service.status
    if (status == ServiceStatus.REMOVED) return
    val active = status == ServiceStatus.ACTIVE
    val blocked = status == ServiceStatus.BLOCK
    val unpaid = status == ServiceStatus.NOT_PAID
    val toggle = if (active) "Заблокировать" else "Активировать"
    val editable = service.parentId == null && (active || blocked || unpaid)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { mode = "edit" }, modifier = Modifier.weight(1f)) { Text("Изменить") }
        if (editable) Button(onClick = { mode = "tariff" }, modifier = Modifier.weight(1f)) { Text("Сменить тариф") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (active || blocked) TextButton(onClick = { mode = "status" }) { Text(toggle) }
        if (blocked || unpaid) TextButton(onClick = { mode = "delete" }) { Text("Удалить", color = colors.error) }
    }
    when (mode) {
        "edit" -> {
            var auto by rememberSaveable { mutableStateOf(service.autoBill) }
            var next by rememberSaveable { mutableStateOf(service.next) }
            var settings by rememberSaveable { mutableStateOf(service.settings) }
            Form("Услуга #$id", "Сохранить", close, {
                demo.applyDemo(demo.ledger.configure(id, auto, next, settingsObject(settings)))
                close()
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Биллинг", Modifier.weight(1f))
                    Switch(auto, { auto = it })
                }
                if (service.parentId == null) {
                    Pick("След. услуга", next, listOf(null, 0) + demo.directory.active.map { it.id }, ::nextName) { next = it }
                }
                Field("Settings", settings, false) { settings = it }
            }
        }
        "status", "delete" -> {
            val remove = mode == "delete"
            val target = when {
                remove -> ServiceStatus.REMOVED
                active -> ServiceStatus.BLOCK
                else -> ServiceStatus.ACTIVE
            }
            Form(if (remove) "Удаление услуги" else "Сменить статус", if (remove) "Удалить" else toggle, close, {
                demo.applyDemo(demo.ledger.changeStatus(id, target))
                close()
            }) {
                Text("${service.name} · #$id")
                Caption("Пользователь #${service.userId}")
                Text("${status.title} → ${target.title}")
                if (demo.ledger.childrenOf(id).isNotEmpty()) Caption("Изменение затронет дочерние услуги.")
            }
        }
        "tariff" -> ChangeTariff(service, close)
    }
}

@Composable
private fun ChangeTariff(service: UserService, close: () -> Unit) {
    val choices = demo.directory.active.filter { it.available && it.id != service.tariffId }
    if (choices.isEmpty()) {
        Form("Смена тарифа услуги", "Закрыть", close, close) { Text("Нет доступных услуг") }
        return
    }
    var target by rememberSaveable { mutableIntStateOf(choices.first().id) }
    val tariff = choices.find { it.id == target } ?: choices.first()
    val available = ChangeMode.entries.filter {
        when (it) {
            ChangeMode.LATER -> service.status == ServiceStatus.ACTIVE
            ChangeMode.PARTIAL -> tariff.partial
            else -> true
        }
    }
    var selected by rememberSaveable(target) { mutableStateOf(available.first()) }
    val preview = runCatching {
        demo.order(service.userId, tariff, replace = service.id, mode = selected)
    }.getOrNull()
    Form("Смена тарифа услуги", "Сменить тариф", close, {
        requireNotNull(preview) { "Проверьте доступный период" }
        demo.applyDemo(preview)
        close()
    }) {
        Caption("Текущая услуга · ${service.name}")
        Pick("Новая услуга", target, choices.map { it.id }, ::nextName) { target = it }
        Pick("Тип смены тарифа", selected, available, { it.title }) { selected = it }
        if (selected == ChangeMode.LATER) {
            Text("После окончания текущей услуги · ${tariff.cost.rubles()}")
        } else {
            Text("Текущая услуга будет завершена сразу")
            preview?.chargesFor(service.id)?.firstOrNull()?.let {
                Caption("Итого ${it.total.rubles()} · ${preview.service(service.id).status.title}")
                if (it.days > 0) Caption("Действует до ${it.expires}")
            }
        }
        if (!tariff.partial) Caption("Выбранная услуга не поддерживает частичный период")
    }
}

@Composable
fun EditWithdrawal(charge: Withdrawal) {
    if (!demo.ledger.editable(charge)) {
        Caption("Списание недоступно для редактирования")
        return
    }
    var show by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) { Text("Изменить") }
    if (!show) return
    val service = demo.ledger.service(charge.serviceId)
    var price by rememberSaveable { mutableStateOf(charge.price.toString()) }
    var count by rememberSaveable { mutableStateOf(charge.count.toString()) }
    var discount by rememberSaveable { mutableStateOf(charge.discount.toString()) }
    var bonuses by rememberSaveable { mutableStateOf(charge.bonuses.toString()) }
    var months by rememberSaveable { mutableStateOf(charge.months.toString()) }
    var end by rememberSaveable { mutableStateOf(charge.expires.orEmpty()) }
    val preview = runCatching {
        charge.copy(
            price = parseCost(price), count = count.toInt(), discount = discount.toInt(),
            bonuses = bonuses.toInt(), months = months.toInt(), expires = end.ifBlank { null }
        )
    }.getOrNull()
    Form("Редактирование списания #${charge.id}", "Сохранить", { show = false }, {
        requireNotNull(preview) { "Проверьте стоимость, период, скидку и бонусы" }
        demo.applyDemo(demo.ledger.revise(preview))
        show = false
    }) {
        Caption("${service.name} · Пользователь #${service.userId}")
        Field("Цена", price) { price = it }
        Field("Количество", count) { count = it }
        Field("Скидка (%)", discount) { discount = it }
        Field("Бонусы", bonuses) { bonuses = it }
        Field("Период (мес.)", months) { text ->
            months = text
            if (service.status == ServiceStatus.ACTIVE && charge.charged != null) {
                text.toIntOrNull()?.takeIf { it in 1..120 }?.let { end = endDate(charge.charged, it) }
            }
        }
        Caption("Дата списания · ${charge.charged ?: "Нет"}")
        if (service.status == ServiceStatus.ACTIVE && charge.charged != null) {
            Field("Дата окончания", end, false) { end = it }
        }
        preview?.let {
            Text("Итого ${it.total.rubles()}", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Caption("Баланс после сохранения · ${(demo.balance(service.userId) + charge.debit - it.debit).rubles()}")
        }
    }
}

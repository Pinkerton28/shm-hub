package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun CloudScreen(page: String, open: Open) {
    val cloud = demo.cloud
    val current = cloud.account
    var modal by rememberSaveable { mutableStateOf("") }
    val close = { modal = "" }
    if (!cloud.connected) {
        CloudLogin()
        return
    }
    when (page) {
        "SHM Cloud/Подписка" -> Subscription()
        "SHM Cloud/Платежные системы" -> Providers()
        "SHM Cloud/Конвертер валют" -> Conversion()
        else -> {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                ProfileSwitch()
                TextButton(onClick = { demo.cloud = cloud.copy(connected = false) }) { Text("Выйти") }
            }
            Group {
                Item(current.email, "Демоаккаунт")
                Item("Баланс", value = current.balance.rubles())
                TextButton(onClick = { modal = "top" }) { Text("Пополнить баланс") }
            }
            Label("Шаблоны")
            Group {
                Item("Библиотека шаблонов", "Локальные · Доступные мне · Маркетплейс", icon = pageIcon(libraryPage)) {
                    open(libraryPage)
                }
                cloud.entries.values.filter { it.owner == cloud.user }.forEach { entry ->
                    Item(entry.path, if (entry.public) "Маркетплейс" else "Получателей: ${entry.recipients.size}",
                        "v${entry.latest.version}") { open("published:${entry.id}") }
                }
            }
            Label("SHM Cloud")
            Group {
                cloudPages.forEach { name ->
                    val route = "$cloudPage/$name"
                    val note = when (name) {
                        "Подписка" -> if (current.subscription) "Активна" else "Не активна"
                        "Платежные системы" -> "Настроено: ${current.providers.size}"
                        else -> "Курсы и надбавки"
                    }
                    Item(name, note, icon = pageIcon(route)) { open(route) }
                }
            }
            Caption("Демо на этом устройстве. Платежи и публикации не отправляются.")
        }
    }
    if (modal == "top") {
        var amount by rememberSaveable { mutableStateOf("500") }
        var system by rememberSaveable { mutableStateOf("ЮKassa") }
        Form("Пополнение баланса", "Пополнить", close, {
            val value = amount.toIntOrNull()
            require(value != null && value in 1..100000 && current.balance <= Int.MAX_VALUE - value) { "Проверьте сумму" }
            demo.cloud = cloud.update(current.copy(balance = current.balance + value))
            close()
        }, bottom = true) {
            Field("Сумма пополнения (₽)", amount) { amount = it }
            Pick("Платежная система", system, listOf("ЮKassa", "СБП"), { it }) { system = it }
            Caption("Изменится только баланс демоаккаунта.")
        }
    }
}

@Composable
private fun CloudLogin() {
    val cloud = demo.cloud
    var login by rememberSaveable { mutableStateOf(cloud.user) }
    var create by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf("") }
    Label("SHM Cloud")
    Caption("Локальная демонстрация. Реальные пароли не нужны.")
    Spacer(Modifier.height(16.dp))
    if (create) Field("Логин", login, false) { login = it }
    else Pick("Демоаккаунт", login, cloud.accounts.keys.toList(), { "@$it" }) { login = it }
    if (error.isNotBlank()) Text(error, color = colors.error)
    HubAction(onClick = {
        try {
            demo.cloud = if (create) cloud.addAccount(login.trim()) else cloud.select(login)
        } catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
    }, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) { Text(if (create) "Зарегистрироваться" else "Войти") }
    TextButton(onClick = { create = !create; login = if (create) "" else cloud.user; error = "" }) {
        Text(if (create) "Вход" else "Регистрация")
    }
}

@Composable
private fun Subscription() {
    val cloud = demo.cloud
    val account = cloud.account
    var months by rememberSaveable { mutableIntStateOf(if (account.subscription) account.renewal else 1) }
    var confirm by remember { mutableStateOf(false) }
    Label("Информация о подписке")
    Group {
        Item("Статус", value = if (account.subscription) "Активно" else "Не оплачено")
        Item("Баланс", value = account.balance.rubles())
    }
    Spacer(Modifier.height(12.dp))
    Pick("Период продления подписки", months, if (account.subscription) listOf(0, 1, 3, 6, 12) else listOf(1, 3, 6, 12),
        { if (it == 0) "Не продлевать" else "$it мес." }) { months = it }
    Caption("Демо · 100 ₽ в месяц")
    val action = if (account.subscription) "Сохранить" else "Оформить подписку"
    HubAction({ confirm = true }, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text(action) }
    if (confirm) {
        val cost = if (account.subscription) 0 else months * 100
        Form("Подписка", action, { confirm = false }, {
            demo.cloud = cloud.update(account.copy(subscription = true, renewal = months, balance = account.balance - cost))
            confirm = false
        }, bottom = true) { Text("С демобаланса спишется ${cost.rubles()}") }
    }
}

fun rateWithAdjustment(base: BigDecimal, mode: String, value: BigDecimal): BigDecimal {
    val result = when (mode) {
        "Фиксированное значение" -> value
        "Числовая надбавка" -> base + value
        "Процентная надбавка" -> base + (base * value).movePointLeft(2)
        else -> base
    }
    require(result.signum() > 0) { "Курс должен быть больше нуля" }
    return result.setScale(4, RoundingMode.HALF_UP)
}

@Composable
private fun Conversion() {
    val cloud = demo.cloud
    val account = cloud.account
    val rates = mapOf("USD" to "90.15", "EUR" to "98.45", "CNY" to "12.67", "GBP" to "114.25")
    var current by rememberSaveable { mutableStateOf("") }
    Caption("Демонстрационные курсы · RUB")
    Group {
        rates.forEach { (currency, base) ->
            val (mode, number) = account.rates[currency] ?: ("Нет" to "0")
            Item(currency, mode, rateWithAdjustment(base.toBigDecimal(), mode, number.toBigDecimal()).toPlainString()) {
                current = currency
            }
        }
    }
    if (current.isNotEmpty()) {
        val base = rates.getValue(current).toBigDecimal()
        var mode by rememberSaveable { mutableStateOf(account.rates[current]?.first ?: "Нет") }
        var number by rememberSaveable { mutableStateOf(account.rates[current]?.second ?: "0") }
        val value = if (mode == "Нет") BigDecimal.ZERO else number.replace(',', '.').takeIf {
            it.matches(Regex("-?[0-9]{1,8}([.][0-9]{1,6})?"))
        }?.toBigDecimalOrNull()
        val rate = value?.let { runCatching { rateWithAdjustment(base, mode, it) }.getOrNull() }
        Form(current, "Сохранить настройки", { current = "" }, {
            require(rate != null) { "Проверьте итоговый курс" }
            demo.cloud = cloud.update(account.copy(rates = account.rates + (current to (mode to value.toPlainString()))))
            current = ""
        }, bottom = true) {
            Text("Базовый курс · $base")
            Pick("Модификатор", mode, listOf("Нет", "Фиксированное значение", "Числовая надбавка",
                "Процентная надбавка"), { it }) { mode = it }
            if (mode != "Нет") Field("Значение", number, false) { number = it }
            Text("Итоговый курс · ${rate ?: "Проверьте значение"}")
        }
    }
}

@Composable
private fun Providers() {
    val context = LocalContext.current
    val schemas = remember {
        val array = JSONArray(context.assets.open("payment-fields.json").bufferedReader().use { it.readText() })
        (0 until array.length()).map { array.getJSONObject(it) }.associateBy { it.getString("name") }
    }
    val account = demo.cloud.account
    var query by rememberSaveable { mutableStateOf("") }
    var active by rememberSaveable { mutableStateOf("") }
    var configured by rememberSaveable { mutableStateOf(false) }
    HubField(query, { query = it }, placeholder = { Text("Поиск по названию") })
    Flag("Настроенные", configured) { configured = it }
    Group {
        val filtered = schemas.values.filter { provider ->
            val key = provider.getString("name")
            val title = provider.getString("title")
            title.contains(query, true) && (!configured || key in account.providers)
        }.sortedBy { it.getString("title") }
        if (filtered.isEmpty()) Item("Нет данных")
        filtered.forEach { provider ->
            val id = provider.getString("name")
            val count = account.providers.keys.count { it.substringBefore(':') == id }
            Item(provider.getString("title"), if (count > 0) "Настроено: $count" else id) { active = id }
        }
    }
    if (active.isNotBlank()) ProviderForm(schemas.getValue(active)) { active = "" }
}

@Composable
private fun ProviderForm(schema: JSONObject, close: () -> Unit) {
    val cloud = demo.cloud
    val account = cloud.account
    val name = schema.getString("name")
    val fields = schema.getJSONArray("fields")
    var key by rememberSaveable { mutableStateOf(name) }
    val main = key == name
    val copies = account.providers.keys.filter { it.startsWith("$name:") }
    var values by remember(key) { mutableStateOf(account.providers[key].orEmpty()) }
    var remove by remember { mutableStateOf(false) }
    if (remove) {
        Form("Удалить копию", "Удалить", { remove = false }, {
            demo.cloud = cloud.update(account.copy(providers = account.providers - key))
            close()
        }, bottom = true) { Text(key.substringAfter(':')) }
        return
    }
    Form(schema.getString("title"), "Сохранить", close, {
        val combined = if (main) values else account.providers[name].orEmpty() + values
        for (index in 0 until fields.length()) {
            val f = fields.getJSONObject(index)
            if (f.optInt("hidden") == 1) continue
            val v = combined[f.getString("name")].orEmpty()
            val label = f.optString("label")
            if (f.optBoolean("required")) require(v.isNotBlank()) { "Заполните поле «$label»" }
            if (f.optString("type") == "number" && v.isNotBlank()) {
                val n = v.toDoubleOrNull()
                require(n != null && n.isFinite() && n >= f.optDouble("min", -Double.MAX_VALUE) &&
                    n <= f.optDouble("max", Double.MAX_VALUE)) { "Проверьте поле «$label»" }
            }
        }
        demo.cloud = cloud.update(account.copy(providers = account.providers + (key to values)))
        close()
    }) {
        Caption("Только вымышленные значения. Не вводите рабочие ключи.")
        Pick("Настройки", key, listOf(name) + copies, { if (it == name) "Основная" else it.substringAfter(':') }) { key = it }
        if (main && name in account.providers) {
            TextButton(onClick = {
                val next = generateSequence(1) { it + 1 }.first { "$name:Копия $it" !in copies }
                key = "$name:Копия $next"
            }) { Text("Создать копию") }
        }
        if (!main) {
            Caption("${key.substringAfter(':')} · выберите поля для переопределения")
            if (key in copies) TextButton(onClick = { remove = true }) { Text("Удалить копию", color = colors.error) }
        }
        for (index in 0 until fields.length()) {
            val f = fields.getJSONObject(index)
            if (f.optInt("hidden") == 1) continue
            val id = f.getString("name")
            val title = f.optString("label", id) + if (f.optBoolean("required")) " *" else ""
            val value = values[id].orEmpty()
            fun set(v: String) { values = values + (id to v) }
            if (!main) {
                Flag(title, id in values) { enabled ->
                    values = if (enabled) values + (id to account.providers[name]?.get(id).orEmpty()) else values - id
                }
                if (id !in values) continue
            }
            val list = f.optJSONArray("options")
            val options = if (list == null) emptyMap() else (0 until list.length()).associate {
                val o = list.getJSONObject(it)
                o.getString("value") to o.optString("label")
            }
            when (f.optString("type")) {
                "checkbox" -> Flag(title, value.toBoolean()) { set(it.toString()) }
                "select" -> Pick(title, value, options.keys.toList(), { options[it] ?: "Выберите значение" }, ::set)
                "multiselect" -> options.forEach { (v, label) ->
                    val selected = splitValues(value)
                    Flag(label, v in selected) { set((if (it) selected - v else selected + v).joinToString(",")) }
                }
                else -> Field(title, value, false, ::set)
            }
        }
    }
}

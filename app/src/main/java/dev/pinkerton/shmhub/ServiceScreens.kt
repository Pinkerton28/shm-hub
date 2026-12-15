package dev.pinkerton.shmhub

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ServiceLine(service: UserService, open: Open) {
    val children = demo.ledger.childrenOf(service.id)
    val part = if (children.isEmpty()) "" else {
        val active = children.count { it.status == ServiceStatus.ACTIVE }
        " · $active из ${children.size}"
    }
    Item(
        name = service.name,
        note = "ID ${service.id} · Пользователь #${service.userId}$part",
        value = service.status.title,
        error = service.status == ServiceStatus.NOT_PAID
    ) { open("service:${service.id}") }
}

@Composable
fun WithdrawalLine(charge: Withdrawal, open: Open) {
    val service = demo.ledger.service(charge.serviceId)
    val pending = charge.charged == null
    Item(
        name = "ID ${charge.id} · ${charge.tariffName ?: service.name}",
        note = "UID ${service.userId} · US ID ${service.id}\n" +
            (charge.charged ?: "Не списано"),
        value = charge.total.rubles(),
        error = pending
    ) { open("withdrawal:${charge.id}") }
}

@Composable
fun UserWithdrawals(userId: Int, open: Open) {
    val charges = demo.ledger.withdrawalsOf(userId)
    Label("Списания пользователя")
    Group {
        if (charges.isEmpty()) Item("Нет данных")
        charges.forEach { WithdrawalLine(it, open) }
    }
}

@Composable
fun ServiceDetails(service: UserService, open: Open) {
    val ledger = demo.ledger
    val children = ledger.childrenOf(service.id)
    val charges = ledger.chargesFor(service.id)
    val tasks = demo.tasks.filter { it.serviceId == service.id }
    Group {
        Item(service.name, "ID услуги ${service.tariffId}", service.status.title) {
            open("tariff:${service.tariffId}")
        }
        Item("Пользователь #${service.userId}", demo.user(service.userId).name) {
            open("user:${service.userId}")
        }
        service.parentId?.let { parent ->
            Item("Родитель", "${ledger.service(parent).name} · #$parent") { open("service:$parent") }
        }
        Item("Биллинг", value = if (service.autoBill) "Включен" else "Выключен")
        if (service.parentId == null) Item("След. услуга", value = nextName(service.next))
        charges.firstOrNull()?.let { Item("Стоимость", value = it.price.rubles()) }
        charges.firstOrNull()?.expires?.let { Item("Действует до", value = it) }
    }
    ServiceActions(service)
    if (children.isNotEmpty()) {
        val active = children.count { it.status == ServiceStatus.ACTIVE }
        Label("Дочерние услуги · $active из ${children.size}")
        Group {
            children.forEach { child ->
                val failed = demo.tasks.any { it.serviceId == child.id && it.error }
                Item(
                    name = child.name, note = "ID ${child.id} · ${child.status.title}",
                    value = if (failed) "Ошибка" else "", error = failed
                ) { open("service:${child.id}") }
            }
        }
    }
    if (tasks.isNotEmpty()) {
        Label("Задачи")
        Group {
            tasks.forEach { task ->
                Item("${task.event} · #${task.id}", task.failure ?: task.time,
                    if (task.error) "Ошибка" else "Успешно", error = task.error
                ) { open("job:${task.id}") }
            }
        }
    }
    if (charges.isNotEmpty() || service.parentId == null) {
        Label("Списания")
        Group {
            if (charges.isEmpty()) Item("Нет данных")
            charges.forEach { WithdrawalLine(it, open) }
        }
    }
}

@Composable
fun WithdrawalDetails(charge: Withdrawal, open: Open) {
    val service = demo.ledger.service(charge.serviceId)
    Group {
        Column(Modifier.padding(16.dp)) {
            Caption("Итого")
            Text(charge.total.rubles(), fontSize = 30.sp, fontWeight = FontWeight.Bold)
            if (charge.charged == null) {
                Text("Не списано", color = MaterialTheme.colorScheme.error)
            } else {
                Caption("С баланса ${charge.debit.rubles()} · Бонусы ${charge.bonuses.rubles()}")
            }
        }
        Item("Пользователь #${service.userId}", demo.user(service.userId).name,
            demo.balance(service.userId).rubles()) { open("user:${service.userId}") }
        val tariffId = charge.tariffId ?: service.tariffId
        Item("Услуга", "${charge.tariffName ?: service.name} · ID услуги $tariffId") {
            open("tariff:$tariffId")
        }
        Item(service.name, "US ID ${service.id}") {
            open("service:${service.id}")
        }
    }
    EditWithdrawal(charge)
    Label("Списание")
    Group {
        Item("Цена", value = charge.price.rubles())
        Item("Количество", value = charge.count.toString())
        if (charge.days > 0) Item("Период (дн.)", value = charge.days.toString())
        else Item("Период (мес.)", value = charge.months.toString())
        Item("Скидка", value = "${charge.discount} %")
        Item("Бонусы", value = charge.bonuses.rubles())
        Item("Дата создания", value = charge.created)
        Item("Дата списания", value = charge.charged ?: "Нет")
        charge.expires?.let { Item("Дата окончания", value = it) }
    }
}

@Composable
fun TariffLine(tariff: Tariff, open: Open) {
    Item(tariff.title, "ID услуги ${tariff.id}", tariff.cost.rubles()) { open("tariff:${tariff.id}") }
}

@Composable
fun TariffDetails(tariff: Tariff, open: Open) {
    Group {
        Item("Название", tariff.title)
        Item("Стоимость", value = tariff.cost.rubles())
        Item("Период (мес.)", value = "1")
        Item("Доступно к заказу", value = if (tariff in tariffs) "Да" else "Нет")
        Item("Разрешить частичное продление", value = if (tariff.partial) "Да" else "Нет")
    }
    if (tariff.id == 110) {
        Label("Дочерние услуги")
        Group { catalog.filter { it.id in 111..113 }.forEach { TariffLine(it, open) } }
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
}

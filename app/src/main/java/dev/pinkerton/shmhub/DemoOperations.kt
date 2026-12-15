package dev.pinkerton.shmhub

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class Tariff(val id: Int, val title: String, val cost: Int, val partial: Boolean = false)

val tariffs = listOf(
    Tariff(101, "Базовый", 300),
    Tariff(110, "Семейный", 300),
    Tariff(114, "Доп. устройство", 100),
    Tariff(115, "Расширенный", 450, partial = true)
)

val catalog = tariffs + listOf(
    Tariff(111, "Основной доступ", 0),
    Tariff(112, "Доп. устройство", 0),
    Tariff(113, "Резервный доступ", 0)
)

enum class ChangeMode(val title: String) {
    LATER("После окончания текущей услуги"),
    NOW("Сменить немедленно без перерасчёта следующего периода"),
    PARTIAL("Сменить немедленно с перерасчётом следующего периода")
}

private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)
    .withResolverStyle(java.time.format.ResolverStyle.STRICT)
private const val demoTime = "16.12.2026 14:32"

fun endDate(start: String, months: Int, days: Int = 0): String =
    LocalDate.parse(start.take(10), dateFormat).plusMonths(months.toLong())
        .plusDays(days.toLong()).format(dateFormat)

fun ServiceLedger.editable(charge: Withdrawal): Boolean =
    service(charge.serviceId).status != ServiceStatus.REMOVED &&
        chargesFor(charge.serviceId).firstOrNull()?.id == charge.id && charge.days == 0

fun ServiceLedger.revise(charge: Withdrawal): ServiceLedger {
    val old = withdrawal(charge.id)
    require(editable(old) && old.serviceId == charge.serviceId)
    require(charge.charged == old.charged && charge.created == old.created)
    if (charge.expires != old.expires) {
        require(service(charge.serviceId).status == ServiceStatus.ACTIVE)
        val start = LocalDate.parse(requireNotNull(charge.charged).take(10), dateFormat)
        require(LocalDate.parse(requireNotNull(charge.expires), dateFormat) > start)
    }
    return ServiceLedger(services, withdrawals.map { if (it.id == charge.id) charge else it })
}

fun ServiceLedger.configure(id: Int, autoBill: Boolean, next: Int?, settings: String): ServiceLedger {
    val item = service(id)
    require(item.status != ServiceStatus.REMOVED)
    require(next == null || next == 0 || tariffs.any { it.id == next })
    return ServiceLedger(services.map {
        if (it.id == id) it.copy(autoBill = autoBill, next = next, settings = settings) else it
    }, withdrawals)
}

fun ServiceLedger.changeStatus(id: Int, target: ServiceStatus): ServiceLedger {
    val current = service(id).status
    require(when (target) {
        ServiceStatus.ACTIVE -> current == ServiceStatus.BLOCK
        ServiceStatus.BLOCK -> current == ServiceStatus.ACTIVE
        ServiceStatus.REMOVED -> current == ServiceStatus.BLOCK || current == ServiceStatus.NOT_PAID
        else -> false
    })
    val changed = services.map { item ->
        when {
            item.id == id -> item.copy(status = target)
            item.parentId != id || item.status == ServiceStatus.REMOVED -> item
            target == ServiceStatus.REMOVED || item.status == current -> item.copy(status = target)
            else -> item
        }
    }
    return ServiceLedger(changed, withdrawals)
}

fun ServiceLedger.nextId() = (services.maxOfOrNull { it.id } ?: 0) + 1

// Моделируем заказ без вызовов SHM. История уже проведенных списаний сохраняется.
fun Billing.order(
    owner: Int, tariff: Tariff, price: Int = tariff.cost, months: Int = 1,
    settings: String = "{}", replace: Int? = null, mode: ChangeMode = ChangeMode.NOW
): ServiceLedger {
    user(owner)
    require(tariff in tariffs && months in 1..120 && price in 0..1_000_000)
    val old = replace?.let { ledger.service(it) }
    if (old != null) {
        require(old.userId == owner && old.parentId == null && old.tariffId != tariff.id)
        require(old.status in listOf(ServiceStatus.ACTIVE, ServiceStatus.NOT_PAID, ServiceStatus.BLOCK))
        if (mode == ChangeMode.LATER) {
            require(old.status == ServiceStatus.ACTIVE)
            return ledger.configure(old.id, old.autoBill, tariff.id, old.settings)
        }
    }
    require(mode != ChangeMode.PARTIAL || (old != null && tariff.partial && months == 1))
    val id = replace ?: ledger.nextId()
    val available = balance(owner)
    val partial = mode == ChangeMode.PARTIAL && available in 1 until price
    val days = if (partial) 31 * available / price else 0
    require(!partial || days > 0) { "Недостаточно средств на один день" }
    val paid = partial || price * months <= available
    val status = if (paid) ServiceStatus.ACTIVE else ServiceStatus.NOT_PAID
    val updated = UserService(id, owner, tariff.id, tariff.title, status,
        autoBill = old?.autoBill ?: true, settings = old?.settings ?: settings)
    val newItems = mutableListOf(updated)
    if (tariff.id == 110) {
        val first = maxOf(ledger.nextId(), id + 1)
        catalog.filter { it.id in 111..113 }.forEachIndexed { index, child ->
            newItems += UserService(first + index, owner, child.id, child.title, status, id)
        }
    }
    val remaining = ledger.services.filterNot { it.id == id }.map {
        if (it.parentId == id) it.copy(status = ServiceStatus.REMOVED) else it
    }
    val pending = ledger.chargesFor(id).firstOrNull()?.takeIf { it.charged == null }
    val charge = Withdrawal(
        pending?.id ?: ((ledger.withdrawals.maxOfOrNull { it.id } ?: 0) + 1),
        id, price, pending?.created ?: demoTime, if (paid) demoTime else null,
        if (paid) endDate(demoTime, if (partial) 0 else months, days) else null,
        months = if (partial) 0 else months, tariffName = tariff.title, tariffId = tariff.id,
        days = days, partialAmount = if (partial) available else null
    )
    val history = ledger.withdrawals.filterNot { it.id == pending?.id }.map {
        if (it.serviceId == id && it.tariffName == null) it.copy(tariffName = old?.name, tariffId = old?.tariffId) else it
    }
    return ServiceLedger(newItems + remaining, listOf(charge) + history)
}

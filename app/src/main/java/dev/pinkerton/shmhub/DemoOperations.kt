package dev.pinkerton.shmhub

import java.math.BigDecimal

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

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
        chargesFor(charge.serviceId).firstOrNull()?.id == charge.id && charge.days == 0 && charge.customPeriod == null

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
    require(next == null || next >= 0)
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
    val dependents = descendants(id)
    val changed = services.map { item ->
        when {
            item.id == id -> item.copy(status = target)
            item.id !in dependents || item.status == ServiceStatus.REMOVED -> item
            target == ServiceStatus.REMOVED || item.status == current -> item.copy(status = target)
            else -> item
        }
    }
    return ServiceLedger(changed, withdrawals)
}

fun ServiceLedger.nextId() = (services.maxOfOrNull { it.id } ?: 0) + 1

// Моделируем заказ без вызовов SHM. История уже проведенных списаний сохраняется.
fun Billing.order(
    owner: Int, tariff: Tariff, price: BigDecimal = tariff.cost, months: Int = 1,
    settings: String = "{}", replace: Int? = null, mode: ChangeMode = ChangeMode.NOW
): ServiceLedger {
    user(owner)
    require(tariff in directory.active && months in 1..120 && price.signum() >= 0 && price <= 1_000_000.toBigDecimal())
    require(!tariff.once || ledger.services.none { it.userId == owner && it.tariffId == tariff.id }) {
        "Можно заказать только один раз"
    }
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
    val partial = mode == ChangeMode.PARTIAL && available.signum() > 0 && available < price
    val days = if (partial) available.multiply(31.toBigDecimal()).divideToIntegralValue(price).toInt() else 0
    require(!partial || days > 0) { "Недостаточно средств на один день" }
    val paid = tariff.credit || partial || price * months.toBigDecimal() <= available
    val status = if (paid) ServiceStatus.ACTIVE else ServiceStatus.NOT_PAID
    val updated = UserService(id, owner, tariff.id, tariff.title, status,
        autoBill = old?.autoBill ?: !tariff.noAutoRenew, next = tariff.next, settings = old?.settings ?: settings)
    val newItems = mutableListOf(updated)
    var sequence = maxOf(ledger.nextId(), id + 1)
    fun attach(parent: Int, plan: Tariff) {
        if (!plan.composite) return
        for (childId in plan.children) {
            val child = directory.tariff(childId)
            if (child.archived) continue
            val instance = sequence++
            newItems += UserService(instance, owner, child.id, child.title, status, parent,
                autoBill = !child.noAutoRenew, next = child.next)
            attach(instance, child)
        }
    }
    attach(id, tariff)
    val replaced = ledger.descendants(id)
    val remaining = ledger.services.filterNot { it.id == id }.map {
        if (it.id in replaced) it.copy(status = ServiceStatus.REMOVED) else it
    }
    val pending = ledger.chargesFor(id).firstOrNull()?.takeIf { it.charged == null }
    val custom = tariff.period.takeIf { !partial && it != "1" }
    val charge = Withdrawal(
        pending?.id ?: ((ledger.withdrawals.maxOfOrNull { it.id } ?: 0) + 1),
        id, price, pending?.created ?: demoTime, if (paid) demoTime else null,
        when {
            !paid || tariff.instant -> null
            custom != null -> periodEnd(custom, months)
            else -> endDate(demoTime, if (partial) 0 else months, days)
        },
        months = if (partial) 0 else months, tariffName = tariff.title, tariffId = tariff.id,
        days = days, partialAmount = if (partial) available else null, customPeriod = custom
    )
    val history = ledger.withdrawals.filterNot { it.id == pending?.id }.map {
        if (it.serviceId == id && it.tariffName == null) it.copy(tariffName = old?.name, tariffId = old?.tariffId) else it
    }
    return ServiceLedger(newItems + remaining, listOf(charge) + history)
}

private fun periodEnd(period: String, units: Int): String {
    val fraction = period.substringAfter('.', "").padEnd(4, '0')
    val months = period.substringBefore('.').toLong() * units
    val days = fraction.take(2).toLong() * units
    val hours = fraction.takeLast(2).toLong() * units
    val start = java.time.LocalDateTime.parse(demoTime, DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm"))
    val end = start.plusMonths(months).plusDays(days).plusHours(hours)
    return if (hours == 0L) end.format(dateFormat) else end.format(DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm"))
}

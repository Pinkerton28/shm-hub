package dev.pinkerton.shmhub

import java.math.BigDecimal

const val catalogPage = "Услуги/Каталог"
const val servicesPage = "Пользователи/Услуги пользователей"
const val withdrawalsPage = "Пользователи/Списания"

enum class ServiceStatus(val title: String) {
    ACTIVE("Активна"), PROGRESS("В обработке"), NOT_PAID("Не оплачена"),
    BLOCK("Заблокирована"), REMOVED("Удалена")
}

data class UserService(
    val id: Int,
    val userId: Int,
    val tariffId: Int,
    val name: String,
    val status: ServiceStatus,
    val parentId: Int? = null,
    val autoBill: Boolean = true,
    val next: Int? = null,
    val settings: String = "{}"
)

data class Withdrawal(
    val id: Int,
    val serviceId: Int,
    val price: BigDecimal,
    val created: String,
    val charged: String?,
    val expires: String?,
    val months: Int = 1,
    val count: Int = 1,
    val discount: Int = 0,
    val bonuses: Int = 0,
    val tariffName: String? = null,
    val tariffId: Int? = null,
    val days: Int = 0,
    val partialAmount: BigDecimal? = null,
    val customPeriod: String? = null
) {
    init {
        require(price.signum() >= 0 && price <= 1_000_000.toBigDecimal() && price.scale() <= 2 && count in 1..100 && months in 0..120)
        require(discount in 0..100 && bonuses >= 0)
        require((months > 0 && days == 0 && partialAmount == null) ||
            (months == 0 && days in 1..31 && partialAmount != null && partialAmount.signum() > 0))
        require(gross >= bonuses.toBigDecimal())
    }

    private val gross: BigDecimal get() = partialAmount ?: price
        .multiply((count * months * (100 - discount)).toBigDecimal())
        .movePointLeft(2).setScale(2, java.math.RoundingMode.HALF_UP)
    val total: BigDecimal get() = (gross - bonuses.toBigDecimal()).let {
        if (it.remainder(BigDecimal.ONE).signum() == 0) it.setScale(0) else it.setScale(2)
    }
    val debit: BigDecimal get() = if (charged == null) BigDecimal.ZERO else total
}

class ServiceLedger(
    val services: List<UserService> = emptyList(),
    val withdrawals: List<Withdrawal> = emptyList()
) {
    private val byId = services.associateBy { it.id }
    private val byWithdrawal = withdrawals.associateBy { it.id }
    private val children = services.filter { it.status != ServiceStatus.REMOVED }.groupBy { it.parentId }
    private val charges = withdrawals.groupBy { it.serviceId }
    val roots = children[null].orEmpty()

    init {
        require(byId.size == services.size && byWithdrawal.size == withdrawals.size)
        services.forEach { service ->
            val seen = mutableSetOf(service.id)
            var parentId = service.parentId
            while (parentId != null) {
                val parent = requireNotNull(byId[parentId])
                require(seen.add(parent.id) && parent.userId == service.userId)
                parentId = parent.parentId
            }
        }
        require(withdrawals.all { it.serviceId in byId })
    }

    fun service(id: Int) = byId.getValue(id)
    fun withdrawal(id: Int) = byWithdrawal.getValue(id)
    fun childrenOf(id: Int) = children[id].orEmpty()
    fun descendants(id: Int): Set<Int> = buildSet {
        fun visit(parent: Int) {
            childrenOf(parent).forEach { child ->
                add(child.id)
                visit(child.id)
            }
        }
        visit(id)
    }
    fun chargesFor(id: Int) = charges[id].orEmpty()
    fun withdrawalsOf(userId: Int) = withdrawals.filter { service(it.serviceId).userId == userId }
    fun servicesOf(userId: Int) = roots.filter { it.userId == userId }

    fun findServices(query: String, filter: IdFilter): List<UserService> {
        if (query.isBlank()) return roots
        val id = query.trim().toIntOrNull() ?: return emptyList()
        return when (filter) {
            IdFilter.USER -> servicesOf(id)
            IdFilter.ID -> listOfNotNull(byId[id]?.takeUnless { it.status == ServiceStatus.REMOVED })
            IdFilter.SERVICE -> services.filter { it.tariffId == id && it.status != ServiceStatus.REMOVED }
        }
    }

    fun findWithdrawals(query: String, filter: IdFilter): List<Withdrawal> {
        if (query.isBlank()) return withdrawals
        val id = query.trim().toIntOrNull() ?: return emptyList()
        return when (filter) {
            IdFilter.USER -> withdrawalsOf(id)
            IdFilter.ID -> listOfNotNull(byWithdrawal[id])
            IdFilter.SERVICE -> chargesFor(id)
        }
    }
}

private fun family(id: Int, userId: Int, pending: Boolean): List<UserService> {
    val status = if (pending) ServiceStatus.PROGRESS else ServiceStatus.ACTIVE
    return listOf(
        UserService(id, userId, 110, "Семейный", status),
        UserService(id + 1, userId, 111, "Основной доступ", ServiceStatus.ACTIVE, id),
        UserService(id + 2, userId, 112, "Доп. устройство", ServiceStatus.ACTIVE, id),
        UserService(id + 3, userId, 113, "Резервный доступ", status, id)
    )
}

fun demoLedger() = ServiceLedger(
    services = family(2953, 40096, true) + family(2960, 40099, false) + listOf(
        UserService(2964, 40097, 101, "Базовый", ServiceStatus.ACTIVE),
        UserService(2965, 40097, 114, "Доп. устройство", ServiceStatus.ACTIVE),
        UserService(2966, 40098, 101, "Базовый", ServiceStatus.ACTIVE),
        UserService(2967, 40100, 101, "Базовый", ServiceStatus.ACTIVE),
        UserService(2968, 40101, 101, "Базовый", ServiceStatus.ACTIVE),
        UserService(2969, 40102, 115, "Расширенный", ServiceStatus.NOT_PAID)
    ),
    withdrawals = listOf(
        Withdrawal(3692, 2953, 300.toBigDecimal(), "16.12.2026 14:25", "16.12.2026 14:28", "16.01.2027"),
        Withdrawal(3691, 2964, 300.toBigDecimal(), "16.12.2026 14:16", "16.12.2026 14:16", "16.03.2027", months = 3),
        Withdrawal(3690, 2966, 300.toBigDecimal(), "16.12.2026 13:52", "16.12.2026 13:52", "16.01.2027"),
        Withdrawal(3689, 2960, 300.toBigDecimal(), "15.12.2026 13:22", "15.12.2026 13:22", "15.02.2027", months = 2),
        Withdrawal(3688, 2967, 300.toBigDecimal(), "14.12.2026 12:57", "14.12.2026 12:57", "14.01.2027"),
        Withdrawal(3687, 2968, 300.toBigDecimal(), "13.12.2026 11:23", "13.12.2026 11:23", "13.01.2027", discount = 10, bonuses = 20),
        Withdrawal(3686, 2969, 450.toBigDecimal(), "12.12.2026 10:12", null, null),
        Withdrawal(3685, 2965, 100.toBigDecimal(), "11.12.2026 17:45", "11.12.2026 17:45", "11.01.2027")
    )
)

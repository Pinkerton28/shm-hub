package dev.pinkerton.shmhub

import java.math.BigDecimal

const val eventsPage = "Услуги/События"

data class Tariff(
    val id: Int,
    val title: String,
    val cost: BigDecimal,
    val partial: Boolean = false,
    val category: String = "Доступ",
    val period: String = "1",
    val next: Int? = null,
    val available: Boolean = true,
    val once: Boolean = false,
    val composite: Boolean = false,
    val children: List<Int> = emptyList(),
    val credit: Boolean = false,
    val noDiscount: Boolean = false,
    val noRefund: Boolean = false,
    val fullRefund: Boolean = false,
    val alwaysPaid: Boolean = false,
    val noAutoRenew: Boolean = false,
    val bonusLimit: Int? = null,
    val description: String = "",
    val config: String = "{}",
    val archived: Boolean = false
) {
    val instant get() = period == "0" && next == 0

    fun duplicate(newId: Int) = copy(
        id = newId, title = "$title (копия)", cost = BigDecimal.ZERO, available = false,
        children = emptyList(), archived = false
    )
}

val initialTariffs = listOf(
    Tariff(101, "Базовый", 300.toBigDecimal()),
    Tariff(110, "Семейный", 300.toBigDecimal(), composite = true, children = listOf(111, 112, 113)),
    Tariff(111, "Основной доступ", 0.toBigDecimal(), available = false),
    Tariff(112, "Доп. устройство", 0.toBigDecimal(), available = false),
    Tariff(113, "Резервный доступ", 0.toBigDecimal(), available = false),
    Tariff(114, "Доп. устройство", 100.toBigDecimal()),
    Tariff(115, "Расширенный", 450.toBigDecimal(), partial = true)
)

fun validPeriod(text: String): Boolean {
    if (!Regex("""[0-9]{1,3}(\.[0-9]{1,4})?""").matches(text)) return false
    val part = text.substringAfter('.', "").padEnd(4, '0')
    return text.toDouble() > 0 && text.toDouble() <= 120 && part.take(2).toInt() <= 31 && part.takeLast(2).toInt() <= 23
}

enum class Trigger(val label: String) {
    CREATE("Создание новой услуги"),
    NOT_ENOUGH_MONEY("Не хватает денег для создания новой услуги"),
    PROLONGATE("Продление существующей услуги"),
    BLOCK("Блокировка услуги"),
    ACTIVATE("Активация услуги после блокировки"),
    REMOVE("Удаление услуги"),
    CHANGED("Статус услуги изменен"),
    CHANGED_TARIFF("Тариф изменен"),
    FORECAST("Прогноз оплаты"),
    PAYMENT("Поступил платеж"),
    BONUS("Начислены бонусы"),
    USER_REGISTERED("Новый пользователь создан"),
    USER_PASSWORD_RESET("Смена пароля пользователя");

    val title get() = if (this == CHANGED_TARIFF) "CHANGED TARIFF" else name
    val allowsAuto get() = this != CREATE && this != NOT_ENOUGH_MONEY
}

enum class ActionMode(val label: String) {
    SERVER("Настройки сервера"), TEMPLATE("Шаблон"), COMMAND("Команду")
}

data class ServerGroup(val id: Int, val title: String, val transport: String, val strategy: String = "Случайно") {
    val display get() = if (id == 0) "<AUTO>" else "$title · $transport"
}

data class EventRule(
    val id: Int,
    val title: String,
    val trigger: Trigger,
    val category: String = "%",
    val group: Int = 0,
    val priority: Int = 10,
    val mode: ActionMode = ActionMode.SERVER,
    val template: String = "",
    val command: String = "",
    val subject: String = "",
    val settings: String = "{}"
)

data class CatalogState(
    val items: List<Tariff> = initialTariffs,
    val groups: List<ServerGroup> = listOf(
        ServerGroup(0, "<AUTO>", ""), ServerGroup(1, "Доступ", "http"),
        ServerGroup(2, "Почта", "mail"), ServerGroup(3, "Обслуживание", "ssh"),
        ServerGroup(4, "Уведомления", "telegram")
    ),
    val metadata: Map<String, TemplateMeta> = emptyMap(),
    val links: Map<String, Link> = emptyMap(),
    val favorites: Set<String> = emptySet(),
    val drafts: Map<String, Document> = emptyMap(),
    val syntax: Map<String, String> = emptyMap(),
    val templates: Map<String, String> = mapOf(
        "welcome" to "Добро пожаловать, {{ user.full_name }}!",
        "payment" to "Платеж получен. Баланс {{ user.balance }} ₽",
        "renew" to "Услуга продлена. Пользователь #{{ user.id }}"
    ),
    val events: List<EventRule> = listOf(
        EventRule(1, "Создание услуги", Trigger.CREATE, "Доступ", 1),
        EventRule(2, "Поступил платеж", Trigger.PAYMENT, group = 2,
            mode = ActionMode.TEMPLATE, template = "payment", subject = "Платеж получен"),
        EventRule(3, "Продление", Trigger.PROLONGATE, "Доступ", 4,
            mode = ActionMode.TEMPLATE, template = "renew"),
        EventRule(4, "Обновление доступа", Trigger.ACTIVATE, "Доступ", 3,
            mode = ActionMode.COMMAND, command = "echo demo")
    ),
    val nextEventId: Int = 5
) {
    val active get() = items.filterNot { it.archived }
    val nextId get() = (items.maxOfOrNull { it.id } ?: 0) + 1
    fun tariff(id: Int) = items.first { it.id == id }
    fun group(id: Int) = groups.first { it.id == id }

    fun save(t: Tariff): CatalogState {
        require(t.title.isNotBlank()) { "Введите название услуги" }
        require(t.cost.signum() >= 0 && t.cost <= 1_000_000.toBigDecimal() && t.cost.scale() <= 2) { "Проверьте стоимость услуги" }
        require(t.instant || validPeriod(t.period)) { "Проверьте период M.DDHH" }
        require(!t.noRefund || !t.fullRefund) { "Выберите один режим возврата" }
        require(t.bonusLimit == null || t.bonusLimit in 0..100) { "Укажите процент от 0 до 100" }
        require(t.next == null || t.next == 0 || items.any { it.id == t.next }) { "Выберите следующую услугу" }
        require(t.children.distinct().size == t.children.size)
        val newItems = items.filterNot { it.id == t.id } + t
        val index = newItems.associateBy { it.id }
        val checked = mutableSetOf<Int>()
        fun walk(id: Int, parents: Set<Int>) {
            require(id !in parents) { "Услуга не может входить в собственный состав" }
            if (!checked.add(id)) return
            val node = requireNotNull(index[id]) { "Дочерняя услуга не найдена" }
            node.children.forEach { walk(it, parents + id) }
        }
        walk(t.id, emptySet())
        return copy(items = newItems.sortedBy { it.id })
    }

    fun save(rule: EventRule): CatalogState {
        require(rule.title.isNotBlank()) { "Введите название" }
        require(rule.category.isNotBlank()) { "Введите категорию" }
        require(rule.priority in 1..100) { "Приоритет должен быть от 1 до 100" }
        val transport = group(rule.group).transport
        require(rule.group != 0 || rule.trigger.allowsAuto) {
            "Недопустимо использовать группу <AUTO> для события ${rule.trigger.title}"
        }
        if (rule.mode == ActionMode.COMMAND) {
            require(transport == "ssh") { "Выберите группу SSH" }
            require(rule.command.isNotBlank()) { "Введите команду" }
        }
        if (rule.mode == ActionMode.TEMPLATE) require(rule.template in templates) { "Выберите шаблон" }
        val clean = rule.copy(
            command = if (rule.mode == ActionMode.COMMAND) rule.command else "",
            template = if (rule.mode == ActionMode.TEMPLATE) rule.template else "",
            subject = if (transport == "mail") rule.subject else ""
        )
        return copy(events = (events.filterNot { it.id == rule.id } + clean).sortedBy { it.id },
            nextEventId = maxOf(nextEventId, rule.id + 1))
    }

    fun related(category: String) = events.filter { rule ->
        val pattern = rule.category.split('%').joinToString(".*") { part ->
            part.split('_').joinToString(".") { Regex.escape(it) }
        }
        Regex(pattern, RegexOption.IGNORE_CASE).matches(category)
    }.sortedBy { it.priority }
}

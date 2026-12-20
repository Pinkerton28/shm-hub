package dev.pinkerton.shmhub

import java.math.BigDecimal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.NumberFormat
import java.util.Locale

data class User(val id: Int, val name: String)
data class Account(val userId: Int, val type: String, val value: String, val primary: Boolean = false)
data class Payment(
    val id: Int,
    val userId: Int,
    val amount: Int,
    val day: Int,
    val time: String,
    val system: String
) {
    fun signedAmount() = if (amount > 0) "+${amount.rubles()}" else amount.rubles()
}

enum class IdFilter(val label: String) {
    USER("Пользователь"), ID("ID"), SERVICE("US ID")
}

data class Task(
    val id: Int, val userId: Int, val event: String, val time: String, val error: Boolean = false,
    val serviceId: Int? = null, val failure: String? = null
)

class Billing(
    val users: List<User>,
    val accounts: List<Account>,
    val payments: List<Payment>,
    val tasks: List<Task>,
    ledger: ServiceLedger = ServiceLedger()
) {
    var cloud by mutableStateOf(demoCloud())
    var directory: CatalogState
        get() = cloud.local
        set(value) { cloud = cloud.withLocal(value) }
    private val initialLedger = ledger
    private var ledgers by mutableStateOf(emptyMap<String, ServiceLedger>())
    val ledger: ServiceLedger get() = ledgers[cloud.user] ?: initialLedger

    fun applyDemo(change: ServiceLedger) {
        require(change.services.all { it.userId in byId })
        ledgers = ledgers + (cloud.user to change)
    }

    private val byId = users.associateBy { it.id }
    private val byPaymentId = payments.associateBy { it.id }
    init {
        require(ledger.services.all { it.userId in byId })
        require(tasks.all { it.serviceId == null || ledger.service(it.serviceId).userId == it.userId })
    }

    fun payment(id: Int) = byPaymentId.getValue(id)
    fun findPayments(query: String, filter: IdFilter = IdFilter.USER): List<Payment> {
        if (query.isBlank()) return payments
        val id = query.trim().toIntOrNull() ?: return emptyList()
        return when (filter) {
            IdFilter.USER -> payments.filter { it.userId == id }
            IdFilter.ID -> listOfNotNull(byPaymentId[id])
            IdFilter.SERVICE -> emptyList()
        }
    }

    fun user(id: Int) = byId.getValue(id)
    fun accountsOf(id: Int) = accounts.filter { it.userId == id }
    fun login(id: Int) = accountsOf(id).firstOrNull { it.primary }?.value.orEmpty()
    fun balance(id: Int) = payments.filter { it.userId == id }.sumOf { it.amount.toBigDecimal() } -
        ledger.withdrawalsOf(id).sumOf { it.debit }
    fun find(query: String): List<User> {
        val text = query.trim().removePrefix("#").removePrefix("@")
        return users.filter { u ->
            u.id.toString().contains(text) || u.name.contains(text, true) ||
                accountsOf(u.id).any { it.value.contains(text, true) }
        }
    }
    fun totals(days: IntRange) = days.map { day -> payments.filter { it.day == day }.sumOf { it.amount } }
}

fun Int.rubles() = NumberFormat.getIntegerInstance(Locale.forLanguageTag("ru-RU")).format(this) + " ₽"

fun BigDecimal.rubles(): String = NumberFormat.getNumberInstance(Locale.forLanguageTag("ru-RU")).apply {
    minimumFractionDigits = if (stripTrailingZeros().scale() > 0) 2 else 0
    maximumFractionDigits = 2
}.format(this) + " ₽"

fun parseCost(input: String): BigDecimal {
    val value = input.trim().replace(',', '.')
    require(Regex("[0-9]{1,7}([.][0-9]{1,2})?").matches(value)) { "Введите стоимость с точностью до копеек" }
    return value.toBigDecimal().also { require(it <= 1_000_000.toBigDecimal()) { "Проверьте стоимость" } }
}

val demo = Billing(
    users = listOf(
        User(40096, "Анна Власова"),
        User(40097, "Илья Миронов"),
        User(40098, "София Орлова"),
        User(40099, "Максим Котов"),
        User(40100, "Денис Ким"),
        User(40101, "Вера Белова"),
        User(40102, "Тимур Алиев")
    ),
    accounts = listOf(
        "vlasova", "miron", "sofia", "maxkot", "dkim", "belova", "timur"
    ).flatMapIndexed { i, login ->
        val id = 40096 + i
        listOf(
            Account(id, "Логин", login, true),
            Account(id, "E-Mail", "$login@example.test"),
            Account(id, "Telegram", (810042701 + i).toString()),
            Account(id, "Телефон", "+7 000 000 00 00")
        ).take(listOf(4, 2, 3, 1, 2, 3, 2)[i])
    },
    payments = listOf(
        Payment(9309, 40096, 500, 16, "14:28", "ЮKassa"),
        Payment(9308, 40097, 900, 16, "14:16", "СБП"),
        Payment(9307, 40098, 300, 16, "13:52", "ЮKassa"),
        Payment(9306, 40099, 600, 15, "13:22", "СБП"),
        Payment(9305, 40100, 300, 14, "12:57", "ЮKassa"),
        Payment(9304, 40101, 450, 13, "11:23", "ЮKassa"),
        Payment(9303, 40102, 300, 12, "10:14", "СБП"),
        Payment(9302, 40097, 850, 11, "17:45", "ЮKassa"),
        Payment(9301, 40099, 400, 10, "09:12", "СБП")
    ),
    tasks = listOf(
        Task(8124, 40096, "CREATE", "14:28", true, 2956, "Сервер не ответил за 15 с"),
        Task(8123, 40096, "PAYMENT", "14:28"),
        Task(8122, 40097, "PROLONGATE", "14:16", serviceId = 2964),
        Task(8121, 40098, "PAYMENT", "13:52")
    ),
    ledger = demoLedger()
)

data class Section(val title: String, val children: List<String> = emptyList())

val sections = listOf(
    Section("Главная"), Section("Аналитика"),
    Section("Пользователи", listOf("Профили", "Аккаунты", "Группы", "Персональные данные",
        "Услуги пользователей", "Списания", "Платежи", "Бонусы", "Хранилище", "Промокоды")),
    Section("Услуги", listOf("Каталог", "События")),
    Section("Сервера", listOf("Список", "Группы", "Ключи")),
    Section("Задачи", listOf("Очереди", "Текущие задачи", "Архив задач")),
    Section("Настройки", listOf("Шаблоны", "Конфигурация", "Логи API")),
    Section("Топология"), Section("SHM Cloud")
)

val cloudPages = listOf("Подписка", "Платежные системы", "Конвертер валют")

val destinations = sections.flatMap { group ->
    listOf(group.title) + group.children.map { "${group.title}/$it" }
}
const val usersPage = "Пользователи"
const val payPage = "Пользователи/Платежи"
const val accountsPage = "Пользователи/Аккаунты"
const val tasksPage = "Задачи"
const val homePage = "Главная"
const val menuPage = "Меню"
const val panelPage = "Настроить панель"
val defaultPanel = listOf(homePage, usersPage, payPage, tasksPage)
fun List<String>.panelOrDefault() = takeIf { size == 4 && distinct().size == 4 && all { it in destinations } } ?: defaultPanel
fun List<String>.replaceSlot(index: Int, target: String): List<String> {
    val result = toMutableList()
    val other = indexOf(target)
    if (other >= 0) result[other] = this[index]
    result[index] = target
    return result.panelOrDefault()
}

const val profilesPage = "Пользователи/Профили"

fun panelSelection(page: String, panel: List<String>): String {
    val target = when {
        page.startsWith("user-group:") -> ReadSection.GROUPS.route
        page.startsWith("queue:") -> ReadSection.QUEUES.route
        page.startsWith("task:") -> ReadSection.JOBS.route
        page.startsWith("archive:") -> ReadSection.ARCHIVE.route
        page.startsWith("server:") -> "Сервера/Список"
        page.startsWith("server-group:") -> "Сервера/Группы"
        page.startsWith("identity:") -> "Сервера/Ключи"
        page.startsWith("user:") -> profilesPage
        page.startsWith("owned:") || page.startsWith("account:") -> accountsPage
        page.startsWith("payment:") -> payPage
        page.startsWith("local:") || page.startsWith("published:") -> libraryPage
        page.startsWith("event:") -> eventsPage
        page.startsWith("tariff:") -> catalogPage
        page.startsWith("service:") -> servicesPage
        page.startsWith("withdrawal:") -> withdrawalsPage
        page.startsWith("job:") -> "Задачи/Текущие задачи"
        else -> page
    }
    return when {
        target in panel -> target
        target.substringBefore('/') in panel -> target.substringBefore('/')
        target == usersPage && profilesPage in panel -> profilesPage
        else -> menuPage
    }
}

fun panelLabel(route: String): String =
    if (route.endsWith("/Группы")) route.replace("/", "\n") else route.substringAfterLast('/')

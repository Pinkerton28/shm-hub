package dev.pinkerton.shmhub

import org.json.JSONObject

internal enum class ReadSection(
    val route: String,
    val endpoint: Endpoint,
    val filters: Map<String, String> = emptyMap(),
    val paged: Boolean = true
) {
    ANALYTICS("Аналитика", Endpoint.ANALYTICS, paged = false),
    ACCOUNTS(accountsPage, Endpoint.ACCOUNTS, mapOf("user_id" to "Пользователь", "login" to "Аккаунт", "type" to "Тип", "gid" to "Группа")),
    GROUPS("Пользователи/Группы", Endpoint.GROUPS, mapOf("gid" to "ID", "name" to "Название",
        "default_policy" to "Политика по умолчанию")),
    PERSONAL("Пользователи/Персональные данные", Endpoint.PROFILES, userIdFields() + ("created" to "Дата создания")),
    SERVICES(servicesPage, Endpoint.SERVICES, mapOf("user_id" to "Пользователь",
        "user_service_id" to "ID", "service_id" to "ID услуги", "parent" to "Родитель")),
    WITHDRAWALS(withdrawalsPage, Endpoint.WITHDRAWALS, mapOf("user_id" to "Пользователь",
        "withdraw_id" to "ID", "user_service_id" to "US ID")),
    BONUSES("Пользователи/Бонусы", Endpoint.BONUSES, userIdFields()),
    STORAGE("Пользователи/Хранилище", Endpoint.STORAGE, mapOf("user_id" to "Пользователь", "name" to "Название")),
    PROMO("Пользователи/Промокоды", Endpoint.PROMO, mapOf("id" to "ID", "user_id" to "Создатель")),
    CATALOG(catalogPage, Endpoint.CATALOG, mapOf("service_id" to "ID", "name" to "Название", "category" to "Категория")),
    EVENTS(eventsPage, Endpoint.EVENTS, mapOf("id" to "ID", "title" to "Название", "name" to "Событие",
        "category" to "Категория", "template_id" to "Шаблон", "server_gid" to "Группа серверов", "kind" to "Тип")),
    SERVERS("Сервера/Список", Endpoint.SERVERS, mapOf("server_id" to "ID", "server_gid" to "Группа",
        "name" to "Имя", "host" to "Хост", "transport" to "Транспорт", "ip" to "IP",
        "weight" to "Вес", "services_count" to "Услуг", "fail_count" to "Количество сбоев",
        "max_services" to "Макс. кол. услуг", "key_id" to "Ключ")),
    SERVER_GROUPS("Сервера/Группы", Endpoint.SERVER_GROUPS, mapOf("group_id" to "ID", "name" to "Название", "transport" to "Транспорт")),
    KEYS("Сервера/Ключи", Endpoint.IDENTITIES, mapOf("id" to "ID", "name" to "Название")),
    QUEUES("Задачи/Очереди", Endpoint.QUEUES, mapOf("id" to "ID", "name" to "Название",
        "rate_limit" to "Rate limit", "created_at" to "Создано", "finished_at" to "Завершено")),
    JOBS("Задачи/Текущие задачи", Endpoint.JOBS, taskFields()),
    ARCHIVE("Задачи/Архив задач", Endpoint.ARCHIVE, taskFields() + ("spool_id" to "spool_id")),
    TEMPLATES(libraryPage, Endpoint.TEMPLATES, mapOf("id" to "Название шаблона"), paged = false),
    CONFIG("Настройки/Конфигурация", Endpoint.CONFIG, mapOf("key" to "Ключ")),
    LOGS("Настройки/Логи API", Endpoint.LOGS, mapOf("user_id" to "Пользователь", "response_code" to "Код",
        "method" to "Метод", "url" to "URL", "date" to "Дата", "ip" to "IP", "descr" to "Описание",
        "duration" to "Время (мс)", "response_error" to "Ошибка")),
    TOPOLOGY("Топология", Endpoint.TOPOLOGY, paged = false),
    CLOUD(cloudPage, Endpoint.CLOUD, paged = false),
    SUBSCRIPTION("SHM Cloud/Подписка", Endpoint.SUBSCRIPTION, paged = false),
    PROVIDERS("SHM Cloud/Платежные системы", Endpoint.PROVIDERS, paged = false),
    CURRENCIES("SHM Cloud/Конвертер валют", Endpoint.CURRENCIES, paged = false),
    SHARED("Доступные мне", Endpoint.SHARED, paged = false),
    MARKET("Маркетплейс", Endpoint.MARKET, paged = false),
    OWN("Сохранённые в Cloud", Endpoint.OWN, paged = false),
    VERSIONS("Версии", Endpoint.VERSIONS, paged = false);

    val title get() = route.substringAfterLast('/')

    val fullList get() = this == CATALOG || this == EVENTS
    val statuses: List<String> get() = when (this) {
        SERVERS, GROUPS -> listOf("1", "0")
        SERVER_GROUPS -> listOf("random", "by-one", "evenly")
        SERVICES -> listOf("ACTIVE", "BLOCK", "NOT PAID", "INIT", "PROGRESS", "ERROR", "REMOVED")
        JOBS -> currentStatusNames.keys.toList()
        ARCHIVE -> listOf("NEW", "SUCCESS", "FAIL", "DELAYED", "STUCK", "PAUSED", "SKIPPED", "DELETED")
        else -> emptyList()
    }

    fun numeric(field: String) = !(this == PROMO && field == "id") && field !in setOf("login", "type", "default_policy", "name", "category", "method", "key", "title", "template_id", "kind", "host", "ip", "transport", "created", "executed", "delayed", "created_at", "finished_at", "url", "date", "descr", "response_error") &&
        !(this == TEMPLATES && field == "id")
}

private fun userIdFields() = mapOf("user_id" to "Пользователь", "id" to "ID")
private fun taskFields() = userIdFields() + mapOf("user_service_id" to "US ID", "queue_id" to "Очередь",
    "name" to "Событие", "title" to "Название", "prio" to "Приоритет", "created" to "Создано",
    "executed" to "Выполнено", "delayed" to "Задержка")

internal fun remoteSection(route: String): ReadSection? = when (route) {
    tasksPage -> ReadSection.JOBS
    "Сервера" -> ReadSection.SERVERS
    "Услуги" -> ReadSection.CATALOG
    "Настройки" -> ReadSection.CONFIG
    else -> ReadSection.entries.find { it.route == route }
}

internal data class ReadQuery(
    val section: ReadSection,
    val field: String = section.filters.keys.firstOrNull().orEmpty(),
    val value: String = "",
    val offset: Int = 0,
    val months: Int = -1,
    val path: String = "",
    val cursor: String = "",
    val owner: Long? = null,
    val archived: Boolean = false,
    val subject: Long? = null,
    val status: String = "",
    val catalogOrigin: ReadSection? = null, val author: String = "", val localTemplate: String = ""
) {
    fun parameters(): Map<String, String> = buildMap {
        require(offset >= 0 && (status.isEmpty() || status in section.statuses))
        if (section.paged) {
            put("offset", offset.toString())
            put("limit", if (section.fullList) "0" else pageSize.toString())
            val filter = JSONObject()
            if (value.isNotEmpty()) {
                require(field in section.filters && value.length <= 128)
                if (section.numeric(field)) require(value.toLongOrNull() != null)
                if (field == "parent") put("parent", value)
                else if (section == ReadSection.EVENTS && field in setOf("category", "template_id"))
                    filter.put("settings", JSONObject().put(field, containsFilter(value)))
                else if (section in listOf(ReadSection.JOBS, ReadSection.ARCHIVE) && field in setOf("name", "title"))
                    filter.put("event", JSONObject().put(field,
                        containsFilter(if (field == "name") value.uppercase() else value)))
                else if ((section == ReadSection.SERVERS && field in setOf("max_services", "key_id")) ||
                    (section == ReadSection.ACCOUNTS && field == "gid"))
                    filter.put("settings", JSONObject().put(field, value.toLong()))
                else filter.put(field, if (section.numeric(field)) value else containsFilter(value))
            }
            if (subject != null) {
                require(subject > 0 && "user_id" in section.filters)
                filter.put("user_id", subject)
            }
            if (status.isNotEmpty()) {
                val key = when (section) {
                    ReadSection.GROUPS -> "is_admin"
                    ReadSection.SERVERS -> "enabled"
                    ReadSection.SERVER_GROUPS -> "type"
                    else -> "status"
                }
                filter.put(key, status)
            }
            if (section == ReadSection.CATALOG && archived) filter.put("deleted", 1)
            if (filter.length() > 0) put("filter", filter.toString())
        }
        when (section) {
            ReadSection.LOGS -> {
                put("sort_field", "date")
                put("sort_direction", "desc")
            }
            ReadSection.TEMPLATES -> {
                require(field == "id" && offset == 0)
                put("limit", "0")
            }
            ReadSection.ANALYTICS -> {
                require(months in listOf(-1, 1, 3, 6, 12))
                put("months", months.toString())
            }
            ReadSection.MARKET -> {
                put("limit", pageSize.toString())
                if (path.isNotBlank()) {
                    require(validTemplatePath(path))
                    put("path", path)
                }
                if (cursor.isNotBlank()) {
                    require(cursor.matches(Regex("[a-zA-Z0-9_-]{1,2048}")))
                    put("cursor", cursor)
                }
            }
            ReadSection.VERSIONS -> {
                require(value.matches(Regex("[a-fA-F0-9-]{36}")))
                put("template_id", value)
                if (owner != null && owner > 0) put("owner_id", owner.toString())
            }
            else -> Unit
        }
    }
}

internal data class ReadRow(
    val title: String, val note: String = "", val value: String = "",
    val fields: List<Pair<String, String>> = emptyList(),
    val links: List<Pair<String, ReadQuery>> = emptyList(),
    val source: SourceRef? = null,
    val filter: String = "", val userId: Long? = null, val problem: Boolean = false,
    val billing: BillingTarget? = null, val record: ClientRecord? = null, val hasChildren: Boolean = false,
    val server: ServerTarget? = null, val task: TaskTarget? = null, val groupId: Long? = null, val tags: List<String> = emptyList()
)

internal data class ReadResult(
    val rows: List<ReadRow>, val total: Int = rows.size,
    val cursor: String = "", val hint: String = "", val counts: Map<String, Long> = emptyMap(),
    val statistics: List<Pair<String,String>> = emptyList(), val favorites: Set<String>? = null, val analytics:Analytics? = null, val savedAt:Long? = null
)

internal fun searchPattern(text: String): String = buildString {
    append('%')
    for (ch in text) {
        if (ch == '%' || ch == '_' || ch == '\\') append('\\')
        append(ch)
    }
    append('%')
}

internal fun containsFilter(text: String) = JSONObject().put("-like", searchPattern(text))

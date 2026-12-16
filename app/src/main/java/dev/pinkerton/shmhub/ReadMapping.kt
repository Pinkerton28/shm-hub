package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.field(key: String): String {
    val v = opt(key)
    return when (v) {
        is Number, is Boolean, is String -> v.toString().take(500)
        else -> ""
    }
}

internal fun JSONObject.child(name: String): JSONObject = optJSONObject(name)
    ?: field(name).takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
    ?: JSONObject()

internal fun JSONObject.objects(name: String): List<JSONObject> = optJSONArray(name)?.objects().orEmpty()
internal fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
internal fun String.asMoney(): String = toBigDecimalOrNull()?.rubles().orEmpty()
internal fun String.yesNo() = when (this) {
    "1", "true" -> "Да"
    "0", "false" -> "Нет"
    else -> ""
}
internal fun String.statusTitle() = when (this) {
    "ACTIVE" -> "Активна"
    "BLOCK" -> "Заблокирована"
    "NOT PAID" -> "Не оплачена"
    "PROGRESS" -> "В обработке"
    "INIT" -> "Инициализация"
    "ERROR", "FAIL" -> "Ошибка"
    "REMOVED" -> "Удалена"
    "SUCCESS" -> "Успешно"
    "NEW" -> "Новая"
    "STUCK" -> "Застряла"
    "PAUSED" -> "Приостановлена"
    "SKIPPED" -> "Пропущена"
    "DELAYED" -> "Отложена"
    "DELETED" -> "Удалена"
    else -> this
}

internal fun joinInfo(vararg values: String) = values.filter { it.isNotBlank() }.joinToString(" · ")

internal fun readResponse(query: ReadQuery, reply: JSONObject, groups: Map<String, JSONObject> = emptyMap()): ReadResult {
    val section = query.section
    val array = reply.optJSONArray("data")
    val obj = reply.optJSONObject("data") ?: array?.optJSONObject(0) ?: reply
    if (section == ReadSection.ANALYTICS) return analyticsRows(obj)
    if (section == ReadSection.TOPOLOGY) return topologyRows(obj)
    if (!section.paged && section != ReadSection.TEMPLATES) return cloudRows(query, obj, array)
    val raw = array ?: throw ConnectionIssue.Failure("SHM не вернул список")
    val rows = raw.objects().map { sectionRow(section, it, groups) }
    if (query.field == "user_id" && query.value.isNotEmpty() &&
        rows.any { it.userId != query.value.toLongOrNull() }) {
        throw ConnectionIssue.Failure("SHM вернул записи другого пользователя")
    }
    if (query.subject != null && rows.any { it.userId != query.subject })
        throw ConnectionIssue.Failure("Пользователь не совпадает")
    if (query.field == "parent" && query.value.isNotBlank() &&
        raw.objects().any { it.field("parent") != query.value })
        throw ConnectionIssue.Failure("Не удалось проверить родительскую услугу")
    if (query.field == "user_service_id" && query.value.isNotBlank() &&
        raw.objects().any { it.field("user_service_id").ifBlank { it.child("settings").field("user_service_id") } != query.value })
        throw ConnectionIssue.Failure("Услуга пользователя не совпадает")
    return ReadResult(rows, reply.optInt("items", query.offset + rows.size))
}

private fun sectionRow(section: ReadSection, row: JSONObject, groups: Map<String, JSONObject>): ReadRow {
    fun v(k: String) = row.field(k)
    val fields = mutableListOf<Pair<String, String>>()
    val links = mutableListOf<Pair<String, ReadQuery>>()
    fun add(label: String, value: String) { if (value.isNotBlank()) fields += label to value }
    fun show(vararg names: Pair<String, String>) = names.forEach { (key, label) -> add(label, v(key)) }
    fun link(target: ReadSection, field: String, id: String, label: String = target.title) {
        if (id.isBlank() || id.length > 128 || target.numeric(field) && (id.toLongOrNull() ?: 0) <= 0) return
        links += label to ReadQuery(target, field, id)
    }
    val owner = v("user_id").toLongOrNull()
    val who = owner?.let { "Пользователь #$it" }.orEmpty()
    val settings = row.child("settings")
    var title = v("name")
    var note = ""
    var value = ""
    var filter = ""
    var source: SourceRef? = null
    var task: TaskTarget? = null
    var server: ServerTarget? = null
    var billing: BillingTarget? = null
    var record: ClientRecord? = null
    var error = false
    val id = v("id")
    add("ID", id)
    add("Пользователь", v("user_id"))
    when (section) {
        ReadSection.ACCOUNTS -> {
            val type = v("type")
            title = if (type.equals("token", true)) "API-токен" else v("login")
            note = joinInfo(who, type, if (v("primary").yesNo() == "Да") "Основной" else "")
            add("Тип", type)
            add("Основной", v("primary").yesNo())
            add("Группа", settings.field("gid"))
            add("Верифицирован", settings.field("verified").yesNo())
            add("Действителен до", settings.field("expire"))
            link(ReadSection.GROUPS, "gid", settings.field("gid"))
        }
        ReadSection.GROUPS -> {
            note = joinInfo("#" + v("gid"), if (v("is_admin").yesNo() == "Да") "Администратор" else "Пользователь")
            value = v("default_policy")
            show("gid" to "ID", "default_policy" to "Политика по умолчанию")
            row.objects("rules").forEach { rule ->
                val methods = rule.optJSONArray("methods")
                val verbs = methods?.let { (0 until it.length()).joinToString(", ") { k -> it.optString(k) } }.orEmpty()
                add(rule.field("action"), joinInfo(rule.field("uri"), verbs))
            }
        }
        ReadSection.PERSONAL -> {
            title = who
            note = joinInfo("ID $id", v("created"))
            val data = row.child("data")
            mapOf("name" to "Имя", "full_name" to "Полное имя", "email" to "Email", "phone" to "Телефон",
                "city" to "Город", "country" to "Страна", "company" to "Компания").forEach { (k, label) ->
                add(label, data.field(k))
            }
            add("Дата создания", v("created"))
            add("Полей в профиле", data.length().toString())
        }
        ReadSection.SERVICES -> {
            val us = v("user_service_id")
            if (owner != null) us.toLongOrNull()?.let { billing = BillingTarget(CardKind.SERVICE, it, owner) }
            title = title.ifBlank { row.child("services").field("name") }
            note = joinInfo("ID $us", who, v("expire"))
            value = v("status").statusTitle()
            filter = value
            error = v("status") in listOf("ERROR", "NOT PAID", "BLOCK")
            show("user_service_id" to "ID", "service_id" to "ID услуги", "category" to "Категория",
                "parent" to "Родитель", "created" to "Создано", "expire" to "Действует до", "next" to "След. услуга")
            add("Автобиллинг", v("auto_bill").yesNo())
            add("Стоимость", row.child("withdraws").field("total").asMoney())
            link(ReadSection.CATALOG, "service_id", v("service_id"), "Услуга")
            link(section, "user_service_id", v("parent"), "Родитель")
            if (v("is_composite").yesNo() == "Да" || v("children").length > 2 || row.optJSONArray("children") != null)
                link(section, "parent", us, "Дочерние услуги")
            link(ReadSection.WITHDRAWALS, "user_service_id", us)
            link(ReadSection.JOBS, "user_service_id", us)
            link(ReadSection.ARCHIVE, "user_service_id", us)
        }
        ReadSection.WITHDRAWALS -> {
            val paid = v("withdraw_date").isNotBlank() && !v("withdraw_date").startsWith("0000-")
            if (owner != null) v("withdraw_id").toLongOrNull()?.let { billing = BillingTarget(CardKind.WITHDRAWAL, it, owner) }
            title = joinInfo("ID " + v("withdraw_id"), title)
            note = joinInfo(who, "US ID " + v("user_service_id"), if (paid) v("withdraw_date") else "Не списано")
            value = v("total").asMoney()
            error = !paid
            show("withdraw_id" to "ID", "user_service_id" to "US ID", "service_id" to "ID услуги",
                "qnt" to "Количество", "months" to "Период", "discount" to "Скидка (%)", "bonus" to "Бонусы",
                "create_date" to "Дата создания", "withdraw_date" to "Дата списания", "end_date" to "Дата окончания")
            add("Цена", v("cost").asMoney())
            link(ReadSection.SERVICES, "user_service_id", v("user_service_id"), "Услуга пользователя")
            link(ReadSection.CATALOG, "service_id", v("service_id"), "Услуга")
        }
        ReadSection.BONUSES -> {
            val bonus = row.bonusRecord()
            record = bonus
            title = who
            value = bonus.amount
            note = joinInfo("ID $id", bonus.date)
            error = bonus.amount.toBigDecimalOrNull()?.signum() == -1
        }
        ReadSection.STORAGE -> {
            val file = row.storageRecord()
            record = file
            note = joinInfo(who, file.created)
            value = if (file.json) "JSON" else "Текст"
        }
        ReadSection.PROMO -> {
            val promo = row.promoRecord()
            record = promo
            title = "Промокод #$id"
            note = joinInfo(promo.template, if (promo.redeemed) promo.used else promo.expire)
            value = promo.state
        }
        ReadSection.CATALOG -> {
            val service = v("service_id")
            billing = service.toLongOrNull()?.let { BillingTarget(CardKind.TARIFF, it, 0) }
            note = joinInfo("#$service", v("category"), if (v("deleted").yesNo() == "Да") "Удалена" else "",
                if (v("allow_to_order").yesNo() == "Да") "Доступно к заказу" else "")
            value = v("cost").asMoney()
            filter = v("category")
        }
        ReadSection.EVENTS -> {
            billing = id.toLongOrNull()?.let { BillingTarget(CardKind.EVENT, it, 0) }
            val options = row.parsedSettings()
            title = v("title").ifBlank { v("name") }
            val group = v("server_gid")
            filter = v("name").uppercase()
            note = joinInfo(eventLabel(v("name")), options?.field("category").orEmpty()) + "\n" +
                joinInfo(groupLabel(group, groups[group]), options?.field("template_id").orEmpty())
            value = options?.field("prio").orEmpty().let { if (it.isBlank()) "" else "№ $it" }
        }
        ReadSection.SERVERS -> {
            server = v("server_id").toLongOrNull()?.takeIf { it > 0 }?.let { ServerTarget(ServerKind.SERVER, it) }
            val group = v("server_gid")
            val host = if (v("transport") == "local") "" else visibleHost(v("host"))
            val groupName = groups[group]?.field("name").orEmpty().ifBlank { "Группа #$group" }
            note = joinInfo("#" + v("server_id"), v("transport"), groupName) + if (host.isBlank()) "" else "\n$host"
            value = serverState(v("enabled"))
            error = v("enabled").yesNo() == "Нет"
        }
        ReadSection.SERVER_GROUPS -> {
            server = v("group_id").toLongOrNull()?.takeIf { it > 0 }?.let { ServerTarget(ServerKind.GROUP, it) }
            note = joinInfo("#" + v("group_id"), distributionName(v("type")))
            value = v("transport")
        }
        ReadSection.KEYS -> {
            server = id.toLongOrNull()?.takeIf { it > 0 }?.let { ServerTarget(ServerKind.KEY, it) }
            note = "ID $id"
        }
        ReadSection.QUEUES -> {
            task = row.taskId("id")?.let { TaskTarget(TaskKind.QUEUE, it) }
            title = title.ifBlank { "Очередь #$id" }
            note = joinInfo("ID $id", row.queueState(), v("created_at"))
            value = row.queueProgress().label
            link(ReadSection.JOBS, "queue_id", id)
            link(ReadSection.ARCHIVE, "queue_id", id)
        }
        ReadSection.JOBS, ReadSection.ARCHIVE -> {
            val archive = section == ReadSection.ARCHIVE
            val original = if (archive) row.taskId("spool_id") else null
            task = row.taskId("id")?.let { TaskTarget(if (archive) TaskKind.ARCHIVE else TaskKind.CURRENT, it, original) }
            val event = row.parsedSettings("event")
            val us = v("user_service_id").ifBlank { row.parsedSettings()?.field("user_service_id").orEmpty() }
            title = joinInfo(event?.field("name").orEmpty().ifBlank { v("event_name") },
                event?.field("title").orEmpty().ifBlank { v("event_title") }).ifBlank { "Задача #${original ?: id}" }
            note = joinInfo("#${original ?: id}", who, row.taskId("queue_id")?.let { "Очередь #$it" }.orEmpty(),
                v("executed").ifBlank { v("created") })
            value = v("status").statusTitle()
            filter = value
            error = v("status") in setOf("FAIL", "STUCK", "ERROR")
            add("US ID", us)
            show("queue_id" to "Очередь", "prio" to "Приоритет", "created" to "Создана",
                "executed" to "Выполнена", "delayed" to "Отложена")
            link(ReadSection.SERVICES, "user_service_id", us)
            link(ReadSection.QUEUES, "id", v("queue_id"))
        }
        ReadSection.TEMPLATES -> {
            title = id
            val meta = row.child("meta")
            val version = meta.field("version")
            note = meta.field("description").ifEmpty { "Локальный" }
            value = if (version.isBlank()) "" else "v$version"
            add("Публичный (allow_public)", settings.field("allow_public").yesNo())
            add("Формат ответа", settings.field("format"))
            add("Версия", version)
            val ref = meta.field("cloud_template_id")
            if (ref.matches(Regex("[a-fA-F0-9-]{36}"))) {
                links += "Версии" to ReadQuery(ReadSection.VERSIONS, value = ref)
            }
            if (id.isNotBlank()) source = SourceRef.Local(id)
        }
        ReadSection.CONFIG -> {
            title = v("key")
            val data = row.child("value")
            val allowed = when (title) {
                "company" -> mapOf("name" to "Название компании")
                "billing" -> mapOf("currency" to "Валюта", "type" to "Тип расчета", "payment_mode" to "Режим списания")
                "api" -> mapOf("allow_user_register" to "Регистрация", "allow_user_auth" to "Вход через API")
                else -> emptyMap()
            }
            allowed.forEach { (key, label) -> add(label, data.field(key)) }
            note = if (fields.isEmpty()) "Значение скрыто" else fields.joinToString(" · ") { it.second }
            if (title == "pay_systems") linkProviders(links)
        }
        ReadSection.LOGS -> {
            val route = v("url").substringBefore('?').substringBefore('#')
            val safe = Endpoint.entries.firstOrNull { route == "/shm/v1/" + it.path || route == "/" + it.path }
            title = joinInfo(v("method"), safe?.path ?: "Запрос API")
            value = v("response_code")
            note = joinInfo(v("date"), who)
            error = (value.toIntOrNull() ?: 0) >= 400
            show("method" to "Метод", "response_code" to "Код", "duration" to "Время (мс)", "date" to "Дата")
        }
        else -> error("Раздел требует специальной обработки")
    }
    if (owner != null && owner > 0) {
        if (section != ReadSection.ACCOUNTS) link(ReadSection.ACCOUNTS, "user_id", owner.toString(), "Аккаунты")
        if (section != ReadSection.SERVICES) link(ReadSection.SERVICES, "user_id", owner.toString())
    }
    return ReadRow(title.ifBlank { "Запись #$id" }, note, value, fields, links, source, filter, owner, error, billing, record,
        section == ReadSection.CATALOG && row.childTariffs().isNotEmpty(), server, task)
}

private fun linkProviders(links: MutableList<Pair<String, ReadQuery>>) {
    links += "Платежные системы" to ReadQuery(ReadSection.PROVIDERS)
}

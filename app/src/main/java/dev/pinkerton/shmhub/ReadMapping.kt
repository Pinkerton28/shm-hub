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

internal fun readResponse(query: ReadQuery, reply: JSONObject): ReadResult {
    val section = query.section
    val array = reply.optJSONArray("data")
    val obj = reply.optJSONObject("data") ?: array?.optJSONObject(0) ?: reply
    if (section == ReadSection.ANALYTICS) return analyticsRows(obj)
    if (section == ReadSection.TOPOLOGY) return topologyRows(obj)
    if (!section.paged && section != ReadSection.TEMPLATES) return cloudRows(query, obj, array)
    val raw = array ?: throw ConnectionIssue.Failure("SHM не вернул список")
    val rows = raw.objects().map { sectionRow(section, it) }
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

private fun sectionRow(section: ReadSection, row: JSONObject): ReadRow {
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
    var billing: BillingTarget? = null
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
            title = who
            value = v("bonus")
            note = joinInfo("ID $id", v("date"))
            add("Дата", v("date"))
            add("От пользователя", row.child("comment").field("from_user_id"))
        }
        ReadSection.STORAGE -> {
            note = joinInfo(who, v("created"))
            show("created" to "Создано", "user_service_id" to "US ID")
            link(ReadSection.SERVICES, "user_service_id", v("user_service_id"))
        }
        ReadSection.PROMO -> {
            title = "Промокод #$id"
            note = joinInfo(v("template_id"), v("expire"))
            value = v("used").yesNo().let { if (it == "Да") "Использован" else "" }
            show("created" to "Создан", "expire" to "Истекает", "used" to "Использован",
                "used_by" to "Кем использован", "template_id" to "Шаблон")
            link(ReadSection.TEMPLATES, "id", v("template_id"))
        }
        ReadSection.CATALOG -> {
            val service = v("service_id")
            val cfg = row.child("config")
            note = joinInfo("#$service", v("category"), if (v("deleted").yesNo() == "Да") "Удалена" else "")
            value = v("cost").asMoney()
            filter = v("category")
            show("service_id" to "ID", "category" to "Категория", "period" to "Период услуги", "next" to "Следующая услуга")
            mapOf("allow_to_order" to "Доступно к заказу", "is_composite" to "Составная услуга",
                "no_discount" to "Не применять скидки", "pay_in_credit" to "Списывать всегда (даже в минус)",
                "pay_always" to "Всегда платная услуга").forEach { (k, label) -> add(label, v(k).yesNo()) }
            mapOf("no_auto_renew" to "Не продлять автоматически", "order_only_once" to "Можно заказать только один раз",
                "allow_partial_period" to "Разрешить частичное продление", "no_money_back" to "Не возвращать средства",
                "allow_return_full_wd" to "Возвращать полную сумму при удалении").forEach { (k, label) ->
                add(label, cfg.field(k).yesNo())
            }
            add("Процент оплаты бонусами", cfg.field("limit_bonus_percent"))
            row.objects("children").forEach {
                val child = it.field("service_id")
                link(section, "service_id", child, "Дочерняя услуга #$child")
            }
            link(ReadSection.SERVICES, "service_id", service)
        }
        ReadSection.EVENTS -> {
            title = v("title").ifBlank { v("name") }
            val group = v("server_gid")
            val template = settings.field("template_id")
            filter = v("name").uppercase()
            note = joinInfo(filter, settings.field("category"), template)
            value = settings.field("prio").let { if (it.isBlank()) "" else "№ $it" }
            add("Тип", v("kind"))
            add("Группа серверов", if (group == "0") "<AUTO>" else group)
            add("Приоритет", settings.field("prio"))
            add("Использовать", when {
                template.isNotBlank() -> "Шаблон"
                settings.has("cmd") -> "Команду"
                else -> "Настройки сервера"
            })
            link(ReadSection.SERVER_GROUPS, "group_id", group)
            link(ReadSection.TEMPLATES, "id", template)
        }
        ReadSection.SERVERS -> {
            note = joinInfo("#" + v("server_id"), v("transport"), "Группа " + v("server_gid"))
            value = if (v("enabled").yesNo() == "Да") "Включен" else "Выключен"
            show("server_id" to "ID", "server_gid" to "Группа", "transport" to "Транспорт",
                "services_count" to "Услуг", "max_services" to "Макс. кол. услуг", "fail_count" to "Количество сбоев")
            link(ReadSection.SERVER_GROUPS, "group_id", v("server_gid"))
        }
        ReadSection.SERVER_GROUPS -> {
            val group = v("group_id")
            note = joinInfo("#$group", v("transport"), v("type"))
            show("group_id" to "ID", "transport" to "Транспорт", "type" to "Тип")
            link(ReadSection.SERVERS, "server_gid", group, "Сервера")
            link(ReadSection.EVENTS, "server_gid", group)
        }
        ReadSection.KEYS -> {
            note = "ID $id"
            add("Публичный ключ", if (v("public_key").isBlank()) "Нет" else "Задан")
        }
        ReadSection.QUEUES -> {
            title = title.ifBlank { "Очередь #$id" }
            note = joinInfo("ID $id", v("created_at"))
            value = v("status").statusTitle()
            show("progress" to "Прогресс", "total_added" to "Добавлено", "cnt_success" to "Успешно",
                "cnt_pending" to "Ожидают", "cnt_fail" to "Ошибок", "cnt_stuck" to "Застряло",
                "cnt_paused" to "Пауза", "rate_limit" to "Rate limit", "finished_at" to "Завершено")
            link(ReadSection.JOBS, "queue_id", id)
            link(ReadSection.ARCHIVE, "queue_id", id)
        }
        ReadSection.JOBS, ReadSection.ARCHIVE -> {
            val event = row.child("event")
            val us = v("user_service_id").ifBlank { settings.field("user_service_id") }
            title = joinInfo(event.field("name").ifBlank { v("event_name") }, event.field("title").ifBlank { v("event_title") })
                .ifBlank { "Задача #$id" }
            note = joinInfo("#$id", who, v("executed").ifBlank { v("created") })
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
    return ReadRow(title.ifBlank { "Запись #$id" }, note, value, fields, links, source, filter, owner, error, billing)
}

private fun linkProviders(links: MutableList<Pair<String, ReadQuery>>) {
    links += "Платежные системы" to ReadQuery(ReadSection.PROVIDERS)
}

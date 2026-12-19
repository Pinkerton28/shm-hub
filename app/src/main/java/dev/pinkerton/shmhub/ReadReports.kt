package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.valuesFor(vararg names: Pair<String, String>): List<Pair<String, String>> =
    names.mapNotNull { (key, label) -> field(key).takeIf { it.isNotBlank() }?.let { label to it } }

internal fun analyticsRows(report: JSONObject): ReadResult {
    val result = mutableListOf<ReadRow>()
    fun metrics(section: String, title: String, vararg fields: Pair<String, String>) {
        val values = report.child(section).valuesFor(*fields)
        if (values.isNotEmpty()) result += ReadRow(title, values.first().first, values.first().second, values, filter = "Сводка")
    }
    metrics("revenue", "Выручка", "total_revenue" to "Общая выручка за период",
        "payments_count" to "Платежей", "avg_payment" to "Средний чек")
    metrics("overview", "Пользователи", "total_users" to "Всего пользователей",
        "active_users" to "Активных", "active_paying_users" to "Платящих клиентов",
        "blocked_users" to "Заблокировано", "total_services" to "Всего услуг",
        "active_services" to "Активных услуг", "total_balance" to "Баланс клиентов", "total_bonus" to "Бонусы")
    metrics("churn", "Клиенты", "new_users" to "Новых", "paying_users" to "Платящих",
        "inactive_users" to "Неактивных", "churned_users" to "Ушедших")
    metrics("renewal", "Продления", "renewed_services" to "Продлено услуг",
        "total_services" to "Всего услуг", "renewal_rate" to "Продления, %", "avg_service_lifetime_days" to "Ср. срок услуги, дн.")
    metrics("ltv", "Средние показатели", "avg_ltv" to "Средний LTV",
        "avg_payment_amount" to "Ср. платеж", "avg_payments_per_user" to "Платежей на клиента",
        "avg_customer_lifetime_months" to "Ср. время жизни клиента, мес.")
    metrics("billing_efficiency", "Биллинг", "pending_amount" to "Ожидает оплаты",
        "pending_withdraws" to "Ожидающих списаний", "services_waiting_for_pay" to "Услуги без оплаты",
        "services_blocked" to "Заблокировано", "avg_payment_delay_hours" to "Ср. время оплаты, ч.")
    metrics("receivables", "Дебиторская задолженность", "total_debt" to "Общий долг", "debtors_count" to "Должников")
    metrics("bonus_metrics", "Бонусы", "total_bonuses" to "Всего начислено", "used_bonuses" to "Использовано",
        "partner_bonuses" to "Партнерские бонусы", "partner_percent" to "Партнерских, %",
        "bonus_debt" to "Бонусный долг", "debt_share_percent" to "Доля долга, %",
        "bonus_load_percent" to "Бонусная нагрузка, %","total_revenue" to "Оборот")
    report.child("receivables").objects("debt_aging").forEach { row ->
        result += ReadRow(row.field("age_bucket").replace("days","дн."),"Должников: "+row.field("users_count"),
            row.field("total_debt"),filter="Срок с последнего входа")
    }
    val payments = report.child("payment_metrics")
    val days = weekdays
    for (name in listOf("by_weekday", "by_paysystem")) {
        payments.objects(name).forEach { row ->
            val title = if (name == "by_weekday") days.getOrNull(row.optInt("weekday")).orEmpty()
                else row.field("pay_system")
            result += ReadRow(title, "Платежей: " + row.field("count"), row.field("total"),
                row.valuesFor("avg_amount" to "Средний чек"),
                filter = if (name == "by_weekday") "По дням недели" else "По системам")
        }
    }
    for (key in listOf("revenue_timeline", "revenue_by_month", "charges_timeline")) {
        val series = if (key=="charges_timeline") report.timeline(false) else report.objects(key)
        series.forEach { row ->
            val period = row.reportDate().ifBlank { null }
            val group = when (key) {
                "revenue_by_month" -> "По месяцам"
                "charges_timeline" -> "Списания"
                else -> "Динамика выручки"
            }
            result += ReadRow(period ?: group, group, row.field("revenue").ifBlank { row.field("net_charged") },
                row.valuesFor("count" to "Количество", "total_charged" to "Стоимость услуг",
                    "bonuses_used" to "Бонусами", "net_charged" to "С баланса"), filter = group)
        }
    }
    report.child("charges").objects("revenue_vs_charges").forEach { row ->
        result += ReadRow(row.field("month"), "Пополнение и списания", row.field("revenue"),
            row.valuesFor("revenue" to "Пополнение", "total_charged" to "Стоимость услуг",
                "bonuses_used" to "Бонусами", "charges" to "С баланса", "difference" to "Разница"), filter = "Пополнение и списания")
    }
    for ((key, label) in listOf("top_clients" to "Топ клиентов", "top_partners" to "Топ партнеров",
        "popular_services" to "Активные услуги", "service_profitability" to "Прибыльность услуг")) {
        report.objects(key).forEach { row ->
            val uid = row.field("user_id").toLongOrNull()
            val primary = listOf("total_payments", "total_earned_bonuses", "active_subscriptions", "net_revenue", "total_revenue")
                .map { row.field(it) }.firstOrNull { it.isNotBlank() }.orEmpty()
            val links = row.field("service_id").toLongOrNull()?.let {
                listOf("Услуга" to ReadQuery(ReadSection.CATALOG, "service_id", it.toString()))
            }.orEmpty()
            result += ReadRow(row.field("service_name").ifBlank { uid?.let { "Пользователь #$it" } ?: label },
                label, primary, row.valuesFor("category" to "Категория", "total_payments" to "Сумма платежей",
                    "total_revenue" to "Выручка", "net_revenue" to "Нетто", "unique_users" to "Клиентов",
                    "balance" to "Баланс", "total_spent" to "Потрачено", "payments_count" to "Платежей",
                    "referrals_count" to "Рефералов","referrals_revenue" to "Оборот рефералов",
                    "sales_count" to "Продаж","unique_buyers" to "Покупателей","active_services" to "Активных услуг",
                    "paying_referrals" to "Платящих рефералов", "total_earned_bonuses" to "Бонусы"),
                links = links, filter = label, userId = uid)
        }
    }
    if (!report.has("overview")) throw ConnectionIssue.Failure("SHM не вернул отчет аналитики")
    return ReadResult(result, hint = report.field("generated_at"),analytics=Analytics(report))
}

internal fun topologyRows(obj: JSONObject): ReadResult {
    val nodes = obj.objects("nodes")
    val edges = obj.objects("edges")
    val kinds = mapOf("server" to "Сервера", "group" to "Группы", "category" to "Категории",
        "event" to "События", "bot" to "Боты", "template" to "Шаблоны", "public" to "Публичные входы")
    val titles = nodes.associate { it.field("uid") to it.field("title").ifBlank { it.field("type") } }
    val edgesByNode = mutableMapOf<String, MutableList<Pair<String, String>>>()
    for (edge in edges) {
        val from = edge.field("source")
        val to = edge.field("target")
        val label = edge.field("label").ifBlank { edge.field("kind") }
        edgesByNode.getOrPut(from) { mutableListOf() } += "→ $label" to titles[to].orEmpty()
        edgesByNode.getOrPut(to) { mutableListOf() } += "← $label" to titles[from].orEmpty()
    }
    val rows = nodes.map {
        val uid = it.field("uid")
        val kind = kinds[it.field("type")] ?: it.field("type")
        val fields = edgesByNode[uid].orEmpty()
        ReadRow(titles.getValue(uid), kind, fields.size.toString(), fields, filter = kind)
    }
    return ReadResult(rows, hint = "Узлов: ${rows.size} · Связей: ${edges.size}")
}

internal fun cloudRows(query: ReadQuery, obj: JSONObject, array: JSONArray?): ReadResult {
    val rows = mutableListOf<ReadRow>()
    val section = query.section
    when (section) {
        ReadSection.CLOUD -> {
            val fields = obj.valuesFor("login" to "Логин", "balance" to "Баланс", "sub" to "Подписка")
            if (fields.isEmpty()) throw ConnectionIssue.Failure("Вход в SHM Cloud не подтвержден")
            rows += ReadRow("SHM Cloud", obj.field("login"), obj.field("balance").asMoney(), fields)
        }
        ReadSection.SUBSCRIPTION -> {
            rows += ReadRow("Подписка", obj.field("expire"), obj.field("status").statusTitle(),
                obj.valuesFor("status" to "Статус", "expire" to "Подписка оплачена до",
                    "period" to "Период", "renewal" to "Продление"))
        }
        ReadSection.PROVIDERS -> {
            val providers = array?.objects() ?: obj.objects("paysystems")
            providers.forEach {
                rows += ReadRow(it.field("title").ifBlank { it.field("name") }, it.field("description"), it.field("price"),
                    it.valuesFor("version" to "Версия", "paid" to "Оплачено", "configured" to "Настроено"))
            }
        }
        ReadSection.CURRENCIES -> {
            val rates = array?.objects() ?: obj.keys().asSequence().mapNotNull { obj.optJSONObject(it) }.toList()
            rates.forEach {
                rows += ReadRow(it.field("currency").ifBlank { it.field("code") }, it.field("name"),
                    it.field("value").ifBlank { it.field("original") },
                    it.valuesFor("nominal" to "Номинал", "original" to "Базовый курс",
                        "addition_type" to "Модификатор", "addition_value" to "Значение", "updated" to "Обновлено"))
            }
        }
        ReadSection.OWN, ReadSection.SHARED, ReadSection.MARKET -> {
            val folders = obj.optJSONArray("folders")
            if (folders != null) for (i in 0 until folders.length()) {
                val path = folders.optJSONObject(i)?.field("path") ?: folders.optString(i)
                if (validTemplatePath(path)) rows += ReadRow(path, "Каталог",
                    links = listOf("Открыть каталог" to ReadQuery(section, path = path)))
            }
            obj.objects("templates").forEach {
                val id = it.field("template_id")
                val owner = it.taskId("owner_id")
                val meta = it.child("meta")
                val price = if (it.isNull("price")) 0.0 else it.optDouble("price", Double.NaN)
                val purchased = it.field("purchased") in setOf("true", "1")
                val accessible = section != ReadSection.MARKET || price == 0.0 ||
                    (price.isFinite() && price > 0 && purchased && owner != null)
                val history = if (accessible && id.matches(Regex("[a-fA-F0-9-]{36}"))) {
                    ReadQuery(ReadSection.VERSIONS, value = id, owner = owner,
                        catalogOrigin = if (owner != null && owner == obj.taskId("viewer_id")) ReadSection.OWN else section,
                        author = it.field("owner_login"))
                } else null
                rows += ReadRow(it.field("path"), joinInfo(it.field("owner_login"), meta.field("description")),
                    meta.field("version"), it.valuesFor("downloads" to "Скачиваний", "rating" to "Рейтинг",
                        "price" to "Стоимость", "owner_login" to "Автор"),
                    links = listOfNotNull(history?.let { target -> "Версии" to target }),
                    source = history?.let { target -> SourceRef.Cloud(target) },tags = meta.optJSONArray("tags")?.strings().orEmpty())
            }
        }
        ReadSection.VERSIONS -> obj.objects("versions").forEach {
            rows += ReadRow("v" + it.field("version"), it.field("description"), fields =
                it.valuesFor("date" to "Дата", "author_login" to "Автор", "modified" to "Изменено"),
                source = SourceRef.Cloud(query, it.revision()))
        }
        else -> error("Неизвестный раздел SHM Cloud")
    }
    return ReadResult(rows, cursor = obj.field("next_cursor"), hint = obj.field("path"))
}

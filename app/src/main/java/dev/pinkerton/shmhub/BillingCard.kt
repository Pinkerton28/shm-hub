package dev.pinkerton.shmhub

import org.json.JSONObject

internal enum class CardKind(val prefix: String, val endpoint: Endpoint, val field: String) {
    SERVICE("service", Endpoint.SERVICES, "user_service_id"),
    WITHDRAWAL("withdrawal", Endpoint.WITHDRAWALS, "withdraw_id"),
    PAYMENT("payment", Endpoint.PAYMENTS, "id"),
    TARIFF("tariff", Endpoint.CATALOG, "service_id")
}

internal data class BillingTarget(val kind: CardKind, val id: Long, val owner: Long) {
    val route get() = "${kind.prefix}:$id:$owner"
    val title get() = when (kind) {
        CardKind.SERVICE -> "Услуга #$id"
        CardKind.WITHDRAWAL -> "Списание #$id"
        CardKind.PAYMENT -> "Просмотр платежа"
        CardKind.TARIFF -> "Услуга #$id"
    }

    companion object {
        fun parse(route: String): BillingTarget? {
            val parts = route.split(':')
            if (parts.size != 3) return null
            val kind = CardKind.entries.find { it.prefix == parts[0] } ?: return null
            val id = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val owner = parts[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            return BillingTarget(kind, id, owner)
        }
    }
}

internal class CardLine(val label: String, val text: String, val route: String? = null)
internal class BillingCard(
    val heading: String, val amount: String, val fields: List<CardLine>,
    val links: List<CardLine>, val json: String? = null
)

private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONObject.number(key: String) = text(key).toLongOrNull()?.takeIf { it > 0 }
private fun JSONObject.date(key: String) = text(key).takeUnless { it.startsWith("0000-") }.orEmpty()
private fun JSONObject.sum(key: String) = text(key).asMoney().ifBlank { "Нет данных" }

internal fun loadBillingCard(
    target: BillingTarget, get: (Endpoint, Map<String, String>) -> JSONObject
): BillingCard {
    val (kind, id, owner) = target
    require(id > 0 && owner >= 0)
    val filter = JSONObject().put(kind.field, id)
    fun fetch() = get(kind.endpoint, mapOf("filter" to filter.toString(), "limit" to "2")).objects("data")
    var rows = fetch()
    if (kind == CardKind.TARIFF && rows.isEmpty()) {
        filter.put("deleted", 1)
        rows = fetch()
    }
    val row = rows.singleOrNull()?.takeIf { it.number(kind.field) == id }
        ?: throw ConnectionIssue.Failure("Запись не найдена")
    if (kind != CardKind.TARIFF && row.text("user_id").toLongOrNull() != owner)
        throw ConnectionIssue.Failure("Пользователь не совпадает")

    val fields = mutableListOf<CardLine>()
    val links = mutableListOf<CardLine>()
    fun field(label: String, value: String) { fields += CardLine(label, value.ifBlank { "Нет" }) }
    fun link(label: String, detail: String, route: String) { links += CardLine(label, detail, route) }
    fun record(label: String, to: CardKind, key: Long?, name: String = "") {
        if (key != null) link(label, joinInfo("#$key", name), BillingTarget(to, key, owner).route)
    }
    fun account(label: String, route: String) = link(label, "", "user:$owner>$route")
    if (kind != CardKind.TARIFF) {
        if (owner > 0) link("Пользователь", "#$owner", "user:$owner") else field("Пользователь", owner.toString())
    }
    val plan = row.child("services")
    val name = row.text("name").ifBlank { plan.text("name") }
    val tariff = row.number("service_id")
    when (kind) {
        CardKind.PAYMENT -> {
            field("ID", id.toString())
            field("Дата", row.date("date"))
            field("Плат. система", row.text("pay_system_id"))
            field("Комментарий", row.text("comment"))
            field("Уникальный ключ", row.text("uniq_key"))
            if (owner > 0) account("Списания пользователя", withdrawalsPage)
            return BillingCard("Сумма", row.sum("money"), fields, links)
        }
        CardKind.WITHDRAWAL -> {
            field("ID", id.toString())
            field("Цена", row.sum("cost"))
            field("Количество", row.text("qnt"))
            field("Бонусы", row.text("bonus"))
            field("Скидка (%)", row.text("discount"))
            field("Период (мес.)", row.text("months"))
            field("Дата создания", row.date("create_date"))
            field("Дата списания", row.date("withdraw_date").ifBlank { "Не списано" })
            field("Дата окончания", row.date("end_date"))
            record("Услуга", CardKind.TARIFF, tariff, name)
            record("Услуга пользователя", CardKind.SERVICE, row.number("user_service_id"))
            if (owner > 0) account("Платежи", payPage)
            return BillingCard("Итого", row.sum("total"), fields, links)
        }
        CardKind.TARIFF -> {
            field("ID услуги", id.toString())
            field("Категория", row.text("category"))
            field("Период услуги", row.text("period"))
            field("Описание", row.text("descr"))
            field("Доступна к заказу", row.text("allow_to_order").yesNo())
            field("Удалена", row.text("deleted").yesNo())
            return BillingCard(name.ifBlank { "Услуга #$id" }, row.sum("cost"), fields, links)
        }
        CardKind.SERVICE -> {
            val status = row.text("status")
            val charge = row.child("withdraws")
            field("ID", id.toString())
            field("Статус", status.statusTitle())
            field("Статус до", row.text("status_before").statusTitle())
            field("Биллинг", when (row.text("auto_bill").yesNo()) {
                "Да" -> "Включен"
                "Нет" -> "Выключен"
                else -> "Нет данных"
            })
            field("Создано", row.date("created"))
            field("Действует до", row.date("expire"))
            field("Категория", row.text("category").ifBlank { plan.text("category") })
            field("Стоимость", charge.sum("total"))
            record("Услуга", CardKind.TARIFF, tariff, name)
            record("Родитель", CardKind.SERVICE, row.number("parent"))
            val next = row.number("next")
            if (next != null) record("След. услуга", CardKind.TARIFF, next)
            else field("След. услуга", if (row.text("next") == "-1") "Удалить по истечению" else "Не изменять")
            record("Списание", CardKind.WITHDRAWAL, row.number("withdraw_id") ?: charge.number("withdraw_id"))
            link("Дочерние услуги", "", "${target.route}>$servicesPage")
            link("Списания", "", "${target.route}>$withdrawalsPage")
            link("Текущие задачи", "", "${target.route}>${ReadSection.JOBS.route}")
            link("Архив задач", "", "${target.route}>${ReadSection.ARCHIVE.route}")
            if (status == "PROGRESS") {
                val tasks = try {
                    get(Endpoint.SERVICE_TASKS, mapOf("user_id" to owner.toString(), "user_service_id" to id.toString()))
                        .objects("data").filter { task ->
                            task.number("user_id") == owner &&
                                (task.number("user_service_id") ?: task.child("settings").number("user_service_id")) == id
                        }
                } catch (_: ConnectionIssue.Failure) { null }
                field("Задачи спула", when {
                    tasks == null -> "Ошибка загрузки задачи"
                    tasks.isEmpty() -> "Задачи спула не найдены"
                    else -> tasks.joinToString("\n") { joinInfo("#" + it.text("id"), it.text("status").statusTitle(), it.date("created")) }
                })
            }
            return BillingCard(name.ifBlank { "Услуга #$id" }, status.statusTitle(), fields, links, row.maskedSettings())
        }
    }
}

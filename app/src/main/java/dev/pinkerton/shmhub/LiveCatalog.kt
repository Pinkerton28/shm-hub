package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject

internal class CatalogDetails(
    val flags: List<CardLine> = emptyList(),
    val children: List<ReadRow>? = emptyList(),
    val template: String = "",
    val command: String = "",
    val source: CatalogSource? = null
)

private fun JSONObject.rawField(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONObject.checked(key: String) = rawField(key).yesNo().ifBlank { "Нет" }
private fun JSONObject.planId() = rawField("service_id").toLongOrNull()?.takeIf { it > 0 }

internal fun JSONObject.childTariffs(): List<Pair<Long, String>> {
    val items = optJSONArray("children") ?: rawField("children").takeIf { it.startsWith("[") }?.let {
        runCatching { JSONArray(it) }.getOrNull()
    } ?: return emptyList()
    return (0 until items.length()).mapNotNull { i ->
        val row = items.optJSONObject(i)
        val id = row?.planId() ?: items.optString(i).toLongOrNull()?.takeIf { it > 0 }
        id?.let { it to (row?.field("qnt")?.takeIf(String::isNotBlank) ?: "1") }
    }
}

internal fun catalogChildren(id: Long, reply: JSONObject): List<ReadRow> {
    val data = reply.optJSONArray("data") ?: throw ConnectionIssue.Failure("Нет списка дочерних услуг")
    val children = data.optJSONArray(0) ?: data
    return children.objects().mapNotNull { child ->
        val childId = child.planId()?.takeUnless { it == id } ?: return@mapNotNull null
        val quantity = child.field("qnt").ifBlank { "1" }
        ReadRow(child.field("name").ifBlank { "Услуга #$childId" },
            joinInfo("#$childId", child.field("category"), "Кол-во: $quantity"), child.field("cost").asMoney(),
            billing = BillingTarget(CardKind.TARIFF, childId, 0), hasChildren = child.childTariffs().isNotEmpty())
    }
}

internal fun tariffCard(row: JSONObject, get: (Endpoint, Map<String, String>) -> JSONObject): BillingCard {
    val id = requireNotNull(row.planId())
    val config = row.parsedSettings("config")
    val next = row.field("next").toLongOrNull()
    val instant = row.field("period").toBigDecimalOrNull()?.signum() == 0 && next == -1L
    val flags = buildList {
        fun flag(label: String, key: String, source: JSONObject? = row) {
            add(CardLine(label, source?.checked(key) ?: "Нет данных"))
        }
        flag("Доступно к заказу", "allow_to_order")
        flag("Можно заказать только один раз", "order_only_once", config)
        flag("Составная услуга", "is_composite")
        flag("Списывать всегда (даже в минус)", "pay_in_credit")
        flag("Не применять скидки", "no_discount")
        flag("Не возвращать средства", "no_money_back", config)
        flag("Возвращать полную сумму при удалении", "allow_return_full_wd", config)
        flag("Всегда платная услуга", "pay_always")
        add(CardLine("Мгновенная услуга", if (instant) "Да" else "Нет"))
        flag("Не продлять автоматически", "no_auto_renew", config)
        flag("Разрешить частичное продление", "allow_partial_period", config)
        val limited = config?.has("limit_bonus_percent")
        add(CardLine("Ограничение оплаты бонусами", when (limited) {
            true -> "Да"
            false -> "Нет"
            null -> "Нет данных"
        }))
        if (limited == true) add(CardLine("Процент оплаты бонусами", config.field("limit_bonus_percent")))
    }
    val fields = mutableListOf(CardLine("ID", id.toString()), CardLine("Категория", row.field("category")),
        CardLine("Период услуги", row.field("period")), CardLine("Удалена", row.checked("deleted")))
    val links = mutableListOf<CardLine>()
    if (next != null && next > 0) {
        val plan = try {
            get(Endpoint.CATALOG, ReadQuery(ReadSection.CATALOG, "service_id", next.toString()).parameters())
                .objects("data").singleOrNull()?.takeIf { it.planId() == next }
        } catch (_: ConnectionIssue.Failure) { null }
        links += CardLine("Следующая услуга", joinInfo("#$next", plan?.field("name").orEmpty(),
            plan?.field("cost")?.asMoney().orEmpty()), BillingTarget(CardKind.TARIFF, next, 0).route)
    } else fields += CardLine("Следующая услуга", if (next == -1L) "Не продлевать (удалить текущую)"
        else "Не изменять (продлить текущую)")
    fields += CardLine("Описание", row.rawField("descr").ifBlank { "Нет" })
    links += CardLine("Услуги пользователей", "ID услуги $id", "plan:$id>$servicesPage")
    val children = try {
        catalogChildren(id, get(Endpoint.CATALOG_CHILDREN, mapOf("service_id" to id.toString())))
    } catch (_: ConnectionIssue.Failure) { null }
    return BillingCard(row.field("name").ifBlank { "Услуга #$id" }, row.field("cost").asMoney().ifBlank { "Нет данных" },
        fields, links, row.maskedSettings("config"), CatalogDetails(flags, children,source = CatalogSource(CardKind.TARIFF,row)))
}

internal fun eventLabel(code: String): String {
    val key = if (code.equals("registered", true)) "USER_REGISTERED" else code.uppercase()
    val trigger = Trigger.entries.find { it.name == key } ?: return code
    return "${trigger.title} (${trigger.label})"
}

internal fun groupLabel(id: String, group: JSONObject?) = when {
    id == "0" -> "<AUTO>"
    id.isBlank() -> "Нет"
    else -> joinInfo("#$id", group?.field("name").orEmpty(), group?.field("transport").orEmpty())
}

internal fun eventCard(row: JSONObject, get: (Endpoint, Map<String, String>) -> JSONObject): BillingCard {
    val settings = row.parsedSettings() ?: throw ConnectionIssue.Failure("Не удалось прочитать настройки события")
    val code = row.field("name")
    val groupId = row.field("server_gid")
    val group = if ((groupId.toLongOrNull() ?: 0L) > 0) try {
        get(Endpoint.SERVER_GROUPS, ReadQuery(ReadSection.SERVER_GROUPS, "group_id", groupId).parameters())
            .objects("data").singleOrNull()?.takeIf { it.field("group_id") == groupId }
    } catch (_: ConnectionIssue.Failure) { null } else null
    val template = settings.rawField("template_id")
    val command = settings.rawField("cmd")
    val mode = when {
        template.isNotBlank() -> ActionMode.TEMPLATE
        command.isNotBlank() -> ActionMode.COMMAND
        else -> ActionMode.SERVER
    }
    val fields = mutableListOf(CardLine("ID", row.field("id")), CardLine("Категория", settings.field("category")),
        CardLine("Событие", eventLabel(code)), CardLine("Тип", row.field("kind")),
        CardLine("Приоритет", settings.field("prio").ifBlank { "Не задан" }),
        CardLine("Использовать", mode.label))
    val links = mutableListOf<CardLine>()
    val label = groupLabel(groupId, group)
    if ((groupId.toLongOrNull() ?: 0L) > 0) {
        links += CardLine("Группа серверов", label, "server-group:$groupId")
    } else fields += CardLine("Группа серверов", label)
    if (settings.has("subject") || group?.field("transport").equals("mail", true))
        fields += CardLine("Тема письма", settings.rawField("subject").ifBlank { "Нет" })
    return BillingCard("Название", row.field("title").ifBlank { code }, fields, links, row.maskedSettings(),
        CatalogDetails(source = CatalogSource(CardKind.EVENT,row), template = template, command = if (mode == ActionMode.COMMAND) command else ""))
}

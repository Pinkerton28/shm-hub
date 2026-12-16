package dev.pinkerton.shmhub

import org.json.JSONObject

internal enum class ServerKind(
    val prefix: String, val section: ReadSection, val key: String, val title: String
) {
    SERVER("server", ReadSection.SERVERS, "server_id", "Сервер"),
    GROUP("server-group", ReadSection.SERVER_GROUPS, "group_id", "Группа серверов"),
    KEY("identity", ReadSection.KEYS, "id", "Ключ")
}

internal data class ServerTarget(val kind: ServerKind, val id: Long) {
    init { require(id > 0) }
    val route get() = "${kind.prefix}:$id"
    val title get() = "${kind.title} #$id"

    companion object {
        fun parse(route: String): ServerTarget? {
            val kind = ServerKind.entries.find { it.prefix == route.substringBefore(':') } ?: return null
            return route.substringAfter(':', "").toLongOrNull()?.takeIf { it > 0 }?.let { ServerTarget(kind, it) }
        }
    }
}

internal fun distributionName(type: String) = when (type) {
    "random" -> "Случайно"
    "by-one" -> "По одному (где больше услуг)"
    "evenly" -> "Равномерно (где меньше услуг)"
    else -> type
}

internal fun serverState(enabled: String) = when (enabled) {
    "1", "true" -> "Включен"
    "0", "false" -> "Выключен"
    else -> "Нет данных"
}

internal class ServerDetails(
    val name: String, val fields: List<CardLine>, val links: List<CardLine>,
    val settings: String? = null, val template: String = "", val command: String = "",
    val publicKey: String = "", val fingerprint: String = "", val source: ServerSource? = null
)

private fun JSONObject.stringValue(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONObject.positiveId(key: String) = stringValue(key).toLongOrNull()?.takeIf { it > 0 }

// Не показываем встроенные в URL учетные данные и параметры запроса.
internal fun visibleHost(raw: String): String {
    val host = raw.substringBefore('?').substringBefore('#')
    val prefix = host.substringBefore("://", "")
    val address = host.substringAfter("://").substringBefore('/').substringAfterLast('@')
    return if (prefix.isEmpty()) address else "$prefix://$address"
}

internal fun loadServerDetails(
    target: ServerTarget, get: (Endpoint, Map<String, String>) -> JSONObject
): ServerDetails {
    fun find(kind: ServerKind, id: Long): JSONObject? {
        val params = ReadQuery(kind.section, kind.key, id.toString()).parameters()
        return get(kind.section.endpoint, params).objects("data").singleOrNull()
            ?.takeIf { it.positiveId(kind.key) == id }
    }
    fun relatedName(kind: ServerKind, id: Long): String = try {
        find(kind, id)?.field("name").orEmpty()
    } catch (_: ConnectionIssue.Failure) { "" }

    val (kind, id) = target
    val row = find(kind, id) ?: throw ConnectionIssue.Failure("Запись не найдена")
    val source = ServerSource(target,row)
    val name = row.stringValue("name").ifBlank { target.title }
    val fields = mutableListOf<CardLine>()
    val links = mutableListOf<CardLine>()
    fun field(label: String, text: String) { fields += CardLine(label, text.ifBlank { "Нет" }) }
    fun link(label: String, text: String, route: String) { links += CardLine(label, text, route) }
    val transport = row.field("transport").ifBlank { row.child("server").field("transport") }
    field(if (kind == ServerKind.SERVER) "ID сервера" else "ID", id.toString())
    when (kind) {
        ServerKind.GROUP -> {
            val type = row.field("type")
            field("Тип", joinInfo(type, distributionName(type).takeUnless { it == type }.orEmpty()))
            field("Транспорт", transport)
            link("Сервера", "", "group:$id>${ReadSection.SERVERS.route}")
            link("События услуг", "", "group:$id>$eventsPage")
            return ServerDetails(name, fields, links, source = source)
        }
        ServerKind.KEY -> {
            val publicKey = row.stringValue("public_key").takeUnless { it.contains("PRIVATE KEY", true) }.orEmpty()
            link("Сервера", "", "identity:$id>${ReadSection.SERVERS.route}")
            return ServerDetails(name, fields, links, source = source, publicKey = publicKey, fingerprint = row.stringValue("fingerprint"))
        }
        ServerKind.SERVER -> {
            val settings = row.parsedSettings()
            val group = row.positiveId("server_gid")
            val key = settings?.positiveId("key_id")
            field("Статус", serverState(row.field("enabled")))
            field("Кол-во услуг", row.field("services_count").ifBlank { "0" })
            field("Огр. кол-ва услуг", settings?.field("max_services")?.ifBlank { "0" } ?: "Нет данных")
            field("Транспорт", transport)
            if (transport != "local") field("Хост", visibleHost(row.stringValue("host")))
            field("IP", row.field("ip"))
            field("Вес", row.field("weight"))
            field("Количество сбоев", row.field("fail_count"))
            if (group != null) {
                link("Группа", joinInfo("#$group", relatedName(ServerKind.GROUP, group)), ServerTarget(ServerKind.GROUP, group).route)
            } else field("Группа", row.field("server_gid"))
            if (transport == "mail") {
                field("Пользователь", settings?.stringValue("user").orEmpty())
                field("Пароль", if (settings?.stringValue("password").isNullOrEmpty()) "Нет данных" else "Задан")
                field("Отправитель (FROM)", settings?.stringValue("from").orEmpty())
                field("Скрытая Копия (Bcc)", settings?.stringValue("bcc").orEmpty())
            }
            if (transport == "ssh") {
                if (key == null) field("Ключ", "Нет")
                else link("Ключ", joinInfo("#$key", relatedName(ServerKind.KEY, key)), ServerTarget(ServerKind.KEY, key).route)
            }
            val command = settings?.stringValue("cmd").orEmpty()
            val template = settings?.stringValue("template_id").orEmpty().takeIf { command.isBlank() }.orEmpty()
            field("Использовать", when {
                template.isNotBlank() -> ActionMode.TEMPLATE.label
                command.isNotBlank() -> ActionMode.COMMAND.label
                else -> "Нет данных"
            })
            return ServerDetails(name, fields, links, row.maskedSettings(), template, command, source = source)
        }
    }
}

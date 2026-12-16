package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

internal class ProfileAccount(
    override val owner: Long?, val type: String, val typeName: String, val login: String,
    val primary: Boolean, val verified: String?, val group: Long?, val expires: String,
    val ips: List<String>, val settings: String?, val version: String = ""
) : ClientRecord {
    val label get() = typeName + if (primary) " · основной" else ""
    val identifier get() = when (type) {
        "email" -> "Email"
        "phone" -> "Телефон"
        "login" -> "Login"
        else -> "Аккаунт"
    }
}

internal fun account(row: JSONObject, now: LocalDateTime = LocalDateTime.now(ZoneId.of("Europe/Moscow"))): ProfileAccount {
    val type = row.field("type").lowercase()
    val name = when (type) {
        "email" -> "E-Mail"
        "phone" -> "Телефон"
        "login" -> "Логин"
        "telegram" -> "Telegram"
        "max" -> "Max"
        "token" -> "Token"
        else -> type.ifBlank { "Аккаунт" }
    }
    val login = if (type in setOf("email", "phone", "login", "telegram", "max") || type.endsWith("_oauth2"))
        row.field("login") else "Скрыто"
    val cfg = row.parsedSettings()
    val nested = when (type) {
        "phone" -> "phone"
        "email" -> "email"
        else -> null
    }
    val verified = nested?.let { cfg?.child(it)?.field("verified") }.orEmpty()
        .ifBlank { cfg?.field("verified").orEmpty() }.yesNo().ifBlank {
            if (nested == null) null else if (cfg == null) "Нет данных" else "Нет"
        }
    val expiry = cfg?.field("expire_at").orEmpty().ifBlank { cfg?.field("expire").orEmpty() }
    val date = runCatching { LocalDateTime.parse(expiry.replace(' ', 'T')) }.getOrNull()
    val expires = when {
        cfg == null -> "Нет данных"
        expiry.isBlank() -> "Без ограничения"
        date == null -> expiry
        date <= now -> "Истёк $expiry"
        else -> "Действителен до $expiry"
    }
    val ips = cfg?.optJSONArray("allowed_ips")?.let { list ->
        (0 until list.length()).mapNotNull { (list.opt(it) as? String)?.takeIf(String::isNotBlank) }
    }.orEmpty()
    val displaySettings = if (type == "token" && cfg != null) {
        val safe = JSONObject()
        for (key in cfg.keys()) {
            safe.put(key, if (key in setOf("gid", "allowed_ips", "expire_at", "expire", "verified")) cfg.opt(key) else "Скрыто")
        }
        safe.toString(2)
    } else row.maskedSettings()
    return ProfileAccount(row.field("user_id").toLongOrNull()?.takeIf { it > 0 }, type, name, login,
        row.field("primary").yesNo() == "Да", verified, cfg?.field("gid")?.toLongOrNull()?.takeIf { it > 0 },
        expires, ips, displaySettings,configVersion(row))
}

internal class PersonalRecord(
    override val owner: Long?, val id: String, val created: String,
    val fields: List<Pair<String, String>>, val document: String?, val syntax: String, val version: String = ""
) : ClientRecord

internal fun personalRecord(row: JSONObject): PersonalRecord {
    val value = row.opt("data")
    val parsed = when {
        row.isNull("data") -> null
        value is String && value.trimStart().startsWith("{") -> runCatching { JSONObject(value) }.getOrNull() ?: value
        value is String && value.trimStart().startsWith("[") -> runCatching { JSONArray(value) }.getOrNull() ?: value
        else -> value
    }
    val clean = parsed?.let { protect(it) }
    val labels = mapOf("name" to "Имя", "full_name" to "Полное имя", "email" to "Email", "phone" to "Телефон",
        "city" to "Город", "country" to "Страна", "company" to "Компания")
    val fields = if (clean is JSONObject) clean.keys().asSequence().mapNotNull { key ->
        val v = clean.opt(key)
        if (v == null || v is JSONObject || v is JSONArray || clean.isNull(key)) null
        else (labels[key] ?: key) to v.toString()
    }.toList() else emptyList()
    val doc = when (clean) {
        is JSONObject -> clean.toString(2)
        is JSONArray -> clean.toString(2)
        else -> clean?.toString()
    }
    return PersonalRecord(row.field("user_id").toLongOrNull()?.takeIf { it > 0 }, row.field("id"), row.field("created"),
        fields, doc, if (clean is JSONObject || clean is JSONArray) "JSON" else "Текст",configVersion(row))
}

internal class AccessRule(val uri: String, val methods: List<String>, val action: String) {
    fun matches(path: String, method: String): Boolean {
        val route = if (uri.endsWith('*')) path.startsWith(uri.dropLast(1)) else uri == path
        return route && uri.isNotEmpty() && methods.any { it == "*" || it.equals(method, true) }
    }
}

internal class UserGroup(
    val id: Long, val name: String, val admin: Boolean, val policy: String, val rules: List<AccessRule>?, val version: String = ""
) {
    fun decision(path: String, method: String): String {
        val known = rules ?: return "unknown"
        if (known.any { it.action == "deny" && it.matches(path, method) }) return "deny"
        if (known.any { it.action == "allow" && it.matches(path, method) }) return "allow"
        return policy
    }
}

internal fun userGroup(row: JSONObject): UserGroup {
    val id = row.field("gid").toLongOrNull()?.takeIf { it > 0 } ?: throw ConnectionIssue.Failure("Группа не найдена")
    val list = when (val value = row.opt("rules")) {
        is JSONArray -> value
        is String -> runCatching { JSONArray(value) }.getOrNull()
        else -> if (row.isNull("rules")) JSONArray() else null
    }
    val rules = list?.objects()?.map { item ->
        val methods = item.optJSONArray("methods")
        AccessRule(item.field("uri"), if (methods == null) emptyList() else
            (0 until methods.length()).map { methods.optString(it) }, item.field("action"))
    }
    return UserGroup(id, row.field("name"), row.field("is_admin").yesNo() == "Да",
        row.field("default_policy").ifBlank { "allow" }, rules,configVersion(row))
}

internal class Permission(val path: String, val method: String, val summary: String, val action: String)

private val sectionTitles = mapOf("user" to "Пользователи", "service" to "Услуги", "server" to "Серверы",
    "spool" to "Очереди", "template" to "Шаблоны", "storage" to "Хранилище", "config" to "Конфигурация",
    "console" to "Консоль", "transport" to "Транспорт", "promo" to "Промокоды", "logs" to "Логи",
    "analytics" to "Аналитика", "cloud" to "Cloud", "system" to "Система", "telegram" to "Telegram",
    "max" to "MAX", "oauth2" to "OAuth2")

internal fun groupPermissions(group: UserGroup, reply: JSONObject): Map<String, List<Permission>> {
    val locations = reply.optJSONArray("data") ?: throw ConnectionIssue.Failure("SHM не вернул список методов")
    val result = linkedMapOf<String, MutableList<Permission>>()
    for (location in locations.objects()) {
        val path = location.field("location")
        if (path.isBlank() || (!group.admin && path.startsWith("/admin/"))) continue
        val key = path.removePrefix("/admin/").trimStart('/').substringBefore('/')
        val label = sectionTitles[key] ?: key.replaceFirstChar { it.uppercase() }.ifBlank { "Прочее" }
        for (row in location.objects("methods")) {
            val method = row.field("method")
            if (method.isBlank()) continue
            result.getOrPut(label) { mutableListOf() } +=
                Permission(path, method, row.field("summary"), group.decision(path, method))
        }
    }
    return result
}

internal class AccessGroup(val group: UserGroup, val permissions: Map<String,List<Permission>>?)

internal fun loadAccessGroup(id: Long, get: (Endpoint, Map<String, String>) -> JSONObject): AccessGroup {
    require(id > 0)
    val query = ReadQuery(ReadSection.GROUPS, "gid", id.toString())
    val row = get(Endpoint.GROUPS, query.parameters()).objects("data").singleOrNull()
        ?.takeIf { it.field("gid").toLongOrNull() == id } ?: throw ConnectionIssue.Failure("Группа не найдена")
    val group = userGroup(row)
    val scope = if (group.admin) Endpoint.ADMIN_LOCATIONS else Endpoint.USER_LOCATIONS
    val permissions = try {
        groupPermissions(group, get(scope, mapOf("limit" to "0")))
    } catch (_: ConnectionIssue.Failure) { null }
    return AccessGroup(group, permissions)
}

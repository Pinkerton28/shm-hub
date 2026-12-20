package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject

internal class UserProfile(
    val id: Long, val name: String, val login: String, val phone: String,
    val agent: Long?, val percent: String, val comment: String,
    val groupId: Long?, val group: String, val blocked: String,
    val balance: String, val bonus: String, val discount: String,
    val credit: String, val unlimited: String, val automatic: String, val limit: String,
    val accounts: List<ProfileAccount>?, val dates: List<Pair<String, String>>,
    val settings: String?, val edit: ProfileEdit, val additional:List<Pair<String,String>> = emptyList()
)

private val secretField = Regex(
    "password|passwd|passphrase|secret|token|cookie|authorization|credential|private.?key|api.?key|client.?key|session|bearer|otp|recovery|access.?key|signature|payment.?method|card.?number|cvv|webhook|auth.?key|hash|(^|_)(key|pass|pwd|pin|auth|salt|jwt)($|_)",
    RegexOption.IGNORE_CASE
)

private val secretValue = Regex(
    """(?i)(?:bearer|basic)\s+|-----BEGIN|eyJ[\w-]{8,}\.|\d{5,}:[\w-]{20,}|ssh-(?:rsa|ed25519|ecdsa)\s+\S+|(?:pass(?:word|wd)?|secret|token|session|cookie|api.?key|auth)\S{0,16}\s*[:=]"""
)

internal fun protect(value: Any?, depth: Int = 0): Any {
    if (depth > 40) return "Скрыто"
    return when (value) {
        is JSONObject -> JSONObject().apply {
            for (key in value.keys()) {
                put(key, if (secretField.containsMatchIn(key)) "Скрыто" else protect(value.opt(key), depth + 1))
            }
        }
        is JSONArray -> JSONArray().apply {
            for (index in 0 until value.length()) put(protect(value.opt(index), depth + 1))
        }
        is String -> if (secretValue.containsMatchIn(value) || value.contains("://") ||
            value.trimStart().startsWith("{") || value.trimStart().startsWith("[")) "Скрыто" else value
        else -> value ?: JSONObject.NULL
    }
}

internal fun JSONObject.parsedSettings(key: String = "settings"): JSONObject? = when (val value = opt(key)) {
    is JSONObject -> value
    is String -> runCatching { JSONObject(value) }.getOrNull()
    else -> if (isNull(key)) JSONObject() else null
}

internal fun JSONObject.maskedSettings(key: String = "settings"): String? = parsedSettings(key)?.let { (protect(it) as JSONObject).toString(2) }

private fun JSONObject.detail(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONObject.money(key: String) = detail(key).asMoney().ifBlank { "Не указано" }
private fun JSONObject.flag(key: String) = detail(key).yesNo().ifBlank { "Не указано" }

internal fun userRow(id: Long, get: (Endpoint, Map<String, String>) -> JSONObject): JSONObject {
    require(id > 0)
    val owner = JSONObject().put("user_id", id).toString()
    return get(Endpoint.USERS, mapOf("filter" to owner, "limit" to "2"))
        .objects("data").singleOrNull()?.takeIf { it.detail("user_id").toLongOrNull() == id }
        ?: throw ConnectionIssue.Failure("Пользователь не найден")
}

internal fun loadUserProfile(id: Long, get: (Endpoint, Map<String, String>) -> JSONObject): UserProfile {
    val row = userRow(id,get)
    val owner = JSONObject().put("user_id", id).toString()
    val gid = row.detail("gid").toLongOrNull()
    val group = gid?.let {
        try {
            get(Endpoint.GROUPS, mapOf("filter" to JSONObject().put("gid", it).toString(), "limit" to "1"))
                .objects("data").firstOrNull { g -> g.detail("gid").toLongOrNull() == gid }?.detail("name")
        } catch (_: ConnectionIssue.Failure) { null }
    }.orEmpty()
    val accounts = try {
        get(Endpoint.ACCOUNTS, mapOf("filter" to owner, "limit" to "0")).optJSONArray("data")
            ?.objects()?.filter { it.detail("user_id").toLongOrNull() == id }?.map { account(it) }
    } catch (_: ConnectionIssue.Failure) { null }
    val settings = row.parsedSettings()
    val auto = settings?.child("auto_payments")
    val enabled = auto?.opt("enabled")
    val limit = auto?.child("withdraw")?.detail("max_amount").orEmpty()
    return UserProfile(
        id, row.detail("full_name"), row.detail("login"), row.detail("phone"),
        row.detail("partner_id").toLongOrNull()?.takeIf { it > 0 },
        settings?.child("partner")?.detail("income_percent").orEmpty(), row.detail("comment"),
        gid, group, row.flag("block"), row.money("balance"), row.money("bonus"), row.detail("discount"),
        row.money("credit"), row.flag("can_overdraft"),
        when {
            settings == null -> "Нет данных"
            enabled == false || enabled?.toString() in setOf("0", "false") -> "Отключены"
            else -> "Включены"
        },
        if (settings == null) "Нет данных" else if (limit.isBlank()) "Без ограничения" else limit.asMoney().ifBlank { limit },
        accounts,
        listOf("Создан" to row.detail("created"), "Последний вход" to row.detail("last_login"),
            "Прогноз оплаты" to settings?.child("forecast")?.detail("last_check_date").orEmpty(),
            "Дата автоплатежа" to auto?.child("last_payment")?.detail("date").orEmpty()),
        settings?.let { (protect(it) as JSONObject).toString(2) }, profileEdit(row),
        listOf("dogovor" to "Договор","perm_credit" to "Постоянный кредит","create_act" to "Создание акта",
            "type" to "Тип","verified" to "Верифицирован").map { (key,title) ->
            val value=row.detail(key)
            title to if (key in setOf("create_act","verified")) value.yesNo().ifBlank { value } else value
        }
    )
}

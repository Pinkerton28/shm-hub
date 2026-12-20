package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject

// В SHM 3.10.0 user/search игнорирует offset. Для длинной выдачи используем
// те же условия по имени, настройкам и привязанным логинам через списки SHM.
internal fun profilePage(
    search: String, offset: Int,
    fetch: (Endpoint, Map<String, String>) -> Batch<ShmUser>
): Batch<ShmUser> {
    require(offset >= 0 && search.length <= 128)
    val page = mapOf("limit" to pageSize.toString(), "offset" to offset.toString())
    if (search.isBlank()) return fetch(Endpoint.USERS, page)
    if (search.toLongOrNull() != null) {
        return fetch(Endpoint.USERS, page + ("filter" to JSONObject().put("user_id", search).toString()))
    }

    if (offset == 0 && search.none { it in "%_\\" }) {
        val first = fetch(Endpoint.SEARCH, mapOf("text" to search))
        if (first.total <= first.rows.size) return first
    }

    val accounts = sortedSetOf<Long>(reverseOrder())
    val byLogin = JSONObject().put("login", containsFilter(search)).toString()
    var start = 0
    do {
        val matches = fetch(Endpoint.ACCOUNTS, mapOf("filter" to byLogin, "limit" to "200",
            "offset" to start.toString(), "sort_field" to "login", "sort_direction" to "asc"))
        matches.rows.forEach { accounts.add(it.id) }
        start += matches.rows.size
        if (matches.rows.isEmpty() && start < matches.total) throw ConnectionIssue.Failure("Обновите список аккаунтов.")
    } while (start < matches.total)

    // Разбиваем длинные списки ID на непересекающиеся диапазоны, чтобы
    // запросы оставались короткими и совпадения по имени не дублировались.
    val groups = accounts.chunked(150).ifEmpty { listOf(emptyList()) }
    val rows = mutableListOf<ShmUser>()
    var total = 0
    groups.forEachIndexed { index, ids ->
        val any = JSONArray().put(JSONObject().put("full_name", containsFilter(search)))
            .put(JSONObject().put("settings", searchPattern(search)))
        if (ids.isNotEmpty()) any.put(JSONObject().put("user_id", JSONObject().put("-in", JSONArray(ids))))
        val filter = JSONObject().put("-or", any)
        if (groups.size > 1) {
            val range = JSONObject()
            if (index > 0) range.put("<", groups[index - 1].last())
            if (index < groups.lastIndex) range.put(">=", ids.last())
            filter.put("-and", JSONArray().put(JSONObject().put("user_id", range)))
        }
        val result = fetch(Endpoint.USERS, mapOf("filter" to filter.toString(),
            "limit" to (pageSize - rows.size).coerceAtLeast(1).toString(),
            "offset" to (offset - total).coerceAtLeast(0).toString(),
            "sort_field" to "user_id", "sort_direction" to "desc"))
        total += result.total
        rows.addAll(result.rows.take(pageSize - rows.size))
    }
    return Batch(rows, total)
}

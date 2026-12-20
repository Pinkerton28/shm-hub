package dev.pinkerton.shmhub

import org.json.JSONObject

internal sealed interface SourceRef {
    data class Local(val id: String) : SourceRef
    data class Cloud(val history: ReadQuery, val revision: CloudRevision? = null) : SourceRef
}

internal data class CloudRevision(val version: String, val hash: String)

internal fun JSONObject.revision() = CloudRevision(field("version"), field("content_hash"))

private fun JSONObject.payload(): JSONObject =
    optJSONObject("data") ?: optJSONArray("data")?.takeIf { it.length() == 1 }?.optJSONObject(0) ?: this

internal fun fetchSource(ref: SourceRef, get: (Endpoint, Map<String, String>) -> JSONObject): String {
    when (ref) {
        is SourceRef.Local -> {
            require(ref.id.isNotBlank())
            val item = get(Endpoint.TEMPLATES, mapOf("id" to ref.id)).payload()
            if (item.opt("id") != ref.id || !item.has("data")) {
                throw ConnectionIssue.Failure("SHM не вернул код выбранного шаблона")
            }
            if (item.isNull("data")) return ""
            return item.opt("data") as? String ?: throw ConnectionIssue.Failure("Некорректный формат кода")
        }
        is SourceRef.Cloud -> {
            val query = ref.history
            require(query.section == ReadSection.VERSIONS)
            val params = query.parameters()
            val revision = ref.revision ?: run {
                val info = get(Endpoint.VERSIONS, params).payload()
                if (info.opt("template_id") != query.value) throw ConnectionIssue.Failure("Шаблон не совпадает")
                info.optJSONArray("versions")?.optJSONObject(0)?.revision()
                    ?: throw ConnectionIssue.Failure("У шаблона нет облачных версий")
            }
            if (!revision.version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+""")) ||
                !revision.hash.matches(Regex("[a-f0-9]{64}"))) {
                throw ConnectionIssue.Failure("Не удалось проверить версию шаблона")
            }
            // В SHM этот GET возвращает текст. Для записи в локальную библиотеку нужен отдельный запрос.
            val result = get(Endpoint.VERSION_SOURCE, params + ("version" to revision.version)).payload()
            val item = if (result.has("template")) result else result.payload()
            if (item.opt("template_id") != query.value || item.revision() != revision) {
                throw ConnectionIssue.Failure("Версия изменилась. Обновите список версий.")
            }
            return item.opt("template") as? String ?: throw ConnectionIssue.Failure("Облако не вернуло код")
        }
    }
}

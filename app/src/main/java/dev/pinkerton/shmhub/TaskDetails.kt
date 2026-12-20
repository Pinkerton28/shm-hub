package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal enum class TaskKind(val prefix: String, val section: ReadSection) {
    QUEUE("queue", ReadSection.QUEUES),
    CURRENT("task", ReadSection.JOBS),
    ARCHIVE("archive", ReadSection.ARCHIVE)
}

internal data class TaskTarget(val kind: TaskKind, val id: Long, val original: Long? = null) {
    val route get() = "${kind.prefix}:$id" + (original?.let { ":$it" } ?: "")
    val title get() = if (kind == TaskKind.QUEUE) "Очередь #$id" else "Задача #${original ?: id}"

    companion object {
        fun parse(route: String): TaskTarget? {
            val parts = route.split(':')
            val kind = TaskKind.entries.find { it.prefix == parts.first() } ?: return null
            val id = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            if (parts.size == 2) return TaskTarget(kind, id)
            if (kind != TaskKind.ARCHIVE || parts.size != 3) return null
            return parts[2].toLongOrNull()?.takeIf { it > 0 }?.let { TaskTarget(kind, id, it) }
        }
    }
}

internal fun JSONObject.taskId(key: String) = field(key).toLongOrNull()?.takeIf { it > 0 }
private fun JSONObject.timeField(key: String) = field(key).takeUnless { it.startsWith("0000-") || it == "0" }.orEmpty()
internal fun JSONObject.queueState() = when {
    timeField("finished_at").isNotBlank() -> "Завершено"
    field("status") == "paused" -> "Пауза"
    else -> "Выполняется"
}

internal class QueueProgress(val added: Long, val completed: Long) {
    val fraction = if (added > 0) (completed.toDouble() / added).coerceIn(0.0, 1.0) else null
    val label = fraction?.let { "${(it * 100).roundToInt()}%" } ?: "Нет задач"
}

internal fun JSONObject.queueProgress() = QueueProgress(optLong("total_added", 0),
    optLong("cnt_success", 0) + optLong("cnt_skipped", 0))

internal val currentStatusNames = linkedMapOf(
    "DELAYED" to "Отложено", "NEW" to "Новый", "PAUSED" to "Приостановлено",
    "STUCK" to "Застряло", "FAIL" to "Ошибка", "SUCCESS" to "Успешно"
)

internal fun statusCounts(reply: JSONObject): Map<String, Long> {
    val rows = reply.optJSONArray("data") ?: return emptyMap()
    val result = currentStatusNames.keys.associateWith { 0L }.toMutableMap()
    for (row in rows.objects()) {
        val status = row.field("status")
        if (status in currentStatusNames) result[status] = row.optLong("cnt", 0)
    }
    return result
}

internal class TaskDetails(
    val title: String, val status: String, val fields: List<CardLine>, val links: List<CardLine>,
    val progress: QueueProgress? = null, val counters: List<CardLine> = emptyList(),
    val documents: Map<String, String> = emptyMap(), val pipeline: Long? = null, val source: TaskSource? = null
)

private fun queueDetails(target: TaskTarget, row: JSONObject): TaskDetails {
    val counters = listOf("Ожидают" to "cnt_pending", "Добавлено" to "total_added",
        "Успешно" to "cnt_success", "Ошибок" to "cnt_fail", "Застряло" to "cnt_stuck",
        "Отложено" to "cnt_delayed", "Пауза" to "cnt_paused", "Пропущено" to "cnt_skipped")
        .map { (label, key) -> CardLine(label, row.field(key).ifBlank { "0" }) }
    val rate = row.field("rate_limit").takeIf { it.isNotBlank() && it != "0" }
    val fields = listOf(CardLine("ID", target.id.toString()),
        CardLine("Rate limit", rate?.let { "$it задач/сек" } ?: "Без ограничений"),
        CardLine("Создана", row.timeField("created_at")), CardLine("Завершена", row.timeField("finished_at")),
        CardLine("Посл. выполнение", row.timeField("last_executed_at")))
    val links = listOf(ReadSection.JOBS, ReadSection.ARCHIVE).map {
        CardLine(it.title, "", "${target.route}>${it.route}")
    }
    return TaskDetails(row.field("name").ifBlank { target.title }, row.queueState(), fields, links,
        row.queueProgress(), counters, source = TaskSource(target,row))
}

private fun JSONObject.taskDocument(key: String): String? {
    if (isNull(key)) return null
    val value = opt(key)
    val raw = if (value is String) value.trim() else ""
    val parsed = when {
        value is JSONObject || value is JSONArray -> value
        raw.startsWith("{") -> runCatching { JSONObject(raw) }.getOrNull()
        raw.startsWith("[") -> runCatching { JSONArray(raw) }.getOrNull()
        else -> null
    }
    return when (val clean = protect(parsed ?: value)) {
        is JSONObject -> clean.toString(2)
        is JSONArray -> clean.toString(2)
        else -> clean.toString().takeIf { it.isNotBlank() }
    }
}

internal fun taskDetails(target: TaskTarget, reply: JSONObject): TaskDetails {
    val row = reply.objects("data").singleOrNull()?.takeIf { it.taskId("id") == target.id }
        ?: throw ConnectionIssue.Failure("Запись не найдена")
    if (target.kind == TaskKind.QUEUE) return queueDetails(target, row)
    val original = row.taskId("spool_id")
    if (target.original != null && target.original != original) throw ConnectionIssue.Failure("ID задачи не совпадает")
    val event = row.parsedSettings("event")
    val settings = row.parsedSettings()
    val owner = row.taskId("user_id")
    val service = row.taskId("user_service_id") ?: settings?.taskId("user_service_id")
    val queue = row.taskId("queue_id")
    val fields = buildList {
        add(CardLine("ID", target.id.toString()))
        if (target.kind == TaskKind.ARCHIVE) add(CardLine("spool_id", original?.toString().orEmpty()))
        add(CardLine("Событие", event?.field("name").orEmpty().ifBlank { row.field("event_name") }))
        add(CardLine("Приоритет", row.field("prio")))
        event?.field("period")?.takeIf { it.isNotBlank() }?.let { add(CardLine("Периодичность (сек)", it)) }
        add(CardLine("Создана", row.timeField("created")))
        add(CardLine("Выполнена", row.timeField("executed")))
        add(CardLine("Отложена", row.timeField("delayed")))
        if (owner == null && service != null) add(CardLine("Услуга", "#$service"))
    }
    val links = buildList {
        if (owner != null) add(CardLine("Пользователь", "#$owner", "user:$owner"))
        if (owner != null && service != null) add(CardLine("Услуга", "#$service",
            BillingTarget(CardKind.SERVICE, service, owner).route))
        if (queue != null) add(CardLine("Очередь", "#$queue", TaskTarget(TaskKind.QUEUE, queue).route))
    }
    val documents = buildMap {
        for (key in listOf("response", "event", "settings")) {
            row.taskDocument(key)?.let { put(key.replaceFirstChar { c -> c.uppercase() }, it) }
        }
    }
    return TaskDetails(event?.field("title").orEmpty().ifBlank { row.field("event_title") }
        .ifBlank { event?.field("name").orEmpty() }.ifBlank { target.title },
        row.field("status"), fields, links, documents = documents,
        source = if (target.kind == TaskKind.CURRENT) TaskSource(target,row) else null,
        pipeline = row.parsedSettings("response")?.taskId("pipeline_id"))
}

internal class LogChunk(val bytes: ByteArray, val finished: Boolean)

// Консоль SHM хранит журнал в BLOB. Смещение начинается с единицы и считается в байтах.
internal class TaskLog {
    private val raw = java.io.ByteArrayOutputStream()
    val offset get() = raw.size() + 1
    var finished = false
        private set

    fun append(chunk: LogChunk): Boolean {
        if (finished || raw.size() + chunk.bytes.size > 4_194_304) return false
        raw.write(chunk.bytes)
        finished = chunk.finished
        return true
    }

    fun lines(): List<String> {
        if (raw.size() == 0) return listOf(if (finished) "Нет данных" else "Ожидание данных")
        return raw.toString("UTF-8").lineSequence().map { line ->
            if (sensitiveLog.containsMatchIn(line)) "Скрыто" else line
        }.toList()
    }

    private val sensitiveLog = Regex(
        """password|passwd|authorization|bearer\s|basic\s|cookie|secret|token|private key|-----BEGIN|api[_-]?key|x-api-key|session[_-]?id|://[^\s]+@|eyJ[\w-]{8,}\.|\d{5,}:[\w-]{20,}|ssh-(?:rsa|ed25519|ecdsa)\s+""",
        RegexOption.IGNORE_CASE
    )
}

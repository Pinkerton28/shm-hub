package dev.pinkerton.shmhub

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

internal enum class TaskAction(val title: String, val endpoint: Endpoint, val method: String = "POST") {
    CREATE("Создание задачи",Endpoint.JOBS,"PUT"), EDIT("Изменить",Endpoint.JOBS),
    PAUSE("Пауза",Endpoint.JOB_PAUSE), RESUME("Запустить",Endpoint.JOB_RESUME),
    RETRY("Повторить",Endpoint.JOB_RETRY), SUCCESS("Считать успешным",Endpoint.JOB_SUCCESS),
    DELETE("Удалить",Endpoint.JOBS,"DELETE"), RATE("Rate limit",Endpoint.QUEUES),
    STOP_QUEUE("Пауза",Endpoint.QUEUE_PAUSE), START_QUEUE("Возобновить",Endpoint.QUEUE_RESUME),
    DELETE_QUEUE("Удалить",Endpoint.QUEUE_DELETE);

    val removing get() = this == DELETE || this == DELETE_QUEUE
}

internal class TaskSource(val target: TaskTarget, row: JSONObject) {
    val title = if (target.kind == TaskKind.QUEUE) row.field("name") else row.child("event").field("title")
    val ownerId = row.taskId("user_id")
    private val directService = row.taskId("user_service_id")
    private val linkedService = row.parsedSettings()?.taskId("user_service_id")
    val serviceId = directService ?: linkedService
    val conflictingService = directService != null && linkedService != null && directService != linkedService
    val successWarning = if (serviceId == null) "Задача будет отмечена успешной без выполнения."
        else "Команда не выполнится. Услуга может остаться в обработке даже после закрытия задачи."
    val rate = row.field("rate_limit")
    val delayed = row.field("delayed")
    val status = row.field("status")
    val version = if (target.kind == TaskKind.QUEUE)
        listOf("id","name","created_at","status","rate_limit","finished_at").map { row.field(it) }.toString()
        else configVersion(row)
    val documents = buildMap {
        for (key in listOf("event","response","settings")) {
            if (row.opt(key) is JSONObject || key == "settings" && row.isNull(key))
                row.maskedSettings(key)?.let { put(key,it) }
        }
    }
    val actions = buildList {
        when (target.kind) {
            TaskKind.ARCHIVE -> Unit
            TaskKind.QUEUE -> {
                if (row.queueState() != "Завершено") {
                    if (status == "paused") add(TaskAction.START_QUEUE)
                    if (status == "active") add(TaskAction.STOP_QUEUE)
                }
                add(TaskAction.RATE)
                if (status == "paused") add(TaskAction.DELETE_QUEUE)
            }
            TaskKind.CURRENT -> {
                if (status in setOf("PAUSED","STUCK")) add(TaskAction.EDIT)
                if (status in setOf("FAIL","NEW","DELAYED")) add(TaskAction.PAUSE)
                if (status == "PAUSED") add(TaskAction.RESUME)
                if (status in setOf("FAIL","STUCK")) add(TaskAction.RETRY)
                if (status in setOf("FAIL","STUCK","PAUSED")) add(TaskAction.SUCCESS)
                val event = row.child("event")
                if (event.field("name") == "TASK" && event.optLong("period") > 0) add(TaskAction.DELETE)
            }
        }
    }
}

internal fun taskRate(text: String) = if (text.isBlank()) null else
    requireNotNull(text.trim().replace(',','.').toBigDecimalOrNull()?.takeIf {
        it >= "0.001".toBigDecimal() && it.toFloat().isFinite()
    }) { "Укажите скорость от 0,001 задачи в секунду" }

internal class TaskChange(
    val action: TaskAction, val source: TaskSource? = null,
    title: String = "", val owner: Long? = null, val everyone: Boolean = false,
    val group: Long = 0, template: String = "", priority: String = "1000", period: String = "0",
    rate: String = "", extra: String = "{}", delayed: String = "", documents: Map<String,String> = emptyMap()
) : ReviewedChange {
    val query = if (action == TaskAction.DELETE) mapOf("id" to requireNotNull(source).target.id.toString()) else emptyMap()
    private val sent = AtomicBoolean()
    private val payload = JSONObject()
    private val patches = mutableMapOf<String,JSONObject>()
    override val summary = linkedMapOf<String,String>()
    var closed = false
        private set
    fun finish() { closed = true }
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    init {
        require(if (source == null) action == TaskAction.CREATE else action in source.actions) { "Действие недоступно" }
        summary["Действие"] = action.title
        if (source != null) {
            summary[source.target.title] = source.title
            summary["Статус"] = source.status
            payload.put("id",source.target.id)
        }
        when (action) {
            TaskAction.CREATE -> {
                require(title.isNotBlank()) { "Введите название задачи" }
                require(group > 0) { "Выберите группу серверов" }
                require(if (everyone) owner == null else owner != null && owner > 0) { "Укажите пользователя" }
                val prio = requireNotNull(priority.toIntOrNull()?.takeIf { it in 0..10000 }) { "Приоритет от 0 до 10000" }
                val seconds = requireNotNull(period.toIntOrNull()?.takeIf { it >= 0 }) { "Проверьте периодичность" }
                val settings = recordJson(extra) as? JSONObject ?: throw IllegalArgumentException("Settings должны быть объектом JSON")
                require(listOf("user_id","template_id","rate_limit").none { settings.has(it) }) {
                    "Пользователь, шаблон и скорость задаются в форме"
                }
                if (everyone) {
                    taskRate(rate)?.let { settings.put("rate_limit",it) }
                    summary["Rate limit"] = rate.ifBlank { "Без ограничений" }
                } else settings.put("user_id",requireNotNull(owner))
                settings.put("template_id",template)
                val event = JSONObject().put("name","TASK").put("kind","Jobs").put("method","job_users")
                    .put("title",title.trim()).put("period",seconds).put("server_gid",group)
                payload.put("event",event).put("prio",prio).put("settings",settings)
                summary["Название"] = title.trim()
                summary["Выполнить для"] = if (everyone) "Всех пользователей" else "Пользователь #$owner"
                summary["Группа серверов"] = "#$group"
                summary["Шаблон"] = template.ifBlank { "Не указан" }
                summary["Приоритет"] = "$prio"
                summary["Периодичность (сек)"] = "$seconds"
            }
            TaskAction.RATE -> {
                payload.put("rate_limit",taskRate(rate) ?: JSONObject.NULL)
                summary["Rate limit"] = rate.ifBlank { "Без ограничений" }
            }
            TaskAction.EDIT -> {
                val original = requireNotNull(source)
                if (delayed != original.delayed) {
                    val delay = requireNotNull(delayed.toLongOrNull()?.takeIf { it >= 0 }) { "Проверьте поле «Отложена»" }
                    payload.put("delayed",delay)
                    summary["Отложена"] = "$delay"
                }
                for ((key,text) in documents) {
                    val old = JSONObject(requireNotNull(original.documents[key]))
                    val next = recordJson(text) as? JSONObject ?: throw IllegalArgumentException("Проверьте JSON в $key")
                    val labels = mutableListOf<String>()
                    val patch = jsonChanges(old,next,labels,removals = mutableSetOf())
                    if (key == "settings" && patch.has("user_id")) {
                        require(next.taskId("user_id") != null) { "Нельзя снять ограничение по пользователю" }
                        summary["Пользователь"] = "#${next.taskId("user_id")}"
                    }
                    if (patch.length() > 0) {
                        patches[key] = patch
                        summary[key] = labels.joinToString()
                    }
                }
                require(patches.isNotEmpty() || payload.has("delayed")) { "Нет изменений" }
            }
            TaskAction.SUCCESS -> summary["Результат"] = requireNotNull(source).successWarning
            TaskAction.DELETE_QUEUE -> summary["Результат"] = "Все текущие задачи очереди перейдут в архив со статусом DELETED."
            else -> Unit
        }
    }
    fun body(current: JSONObject?): JSONObject? {
        if (action == TaskAction.DELETE) return null
        if (source == null || source.target.kind == TaskKind.QUEUE) return payload
        val row = JSONObject(requireNotNull(current).toString())
        if (payload.has("delayed")) row.put("delayed",payload.getLong("delayed"))
        for ((key,patch) in patches) {
            val value = requireNotNull(row.parsedSettings(key))
            mergeUserSettings(value,patch)
            row.put(key,value)
        }
        return row
    }
}

internal class TaskGateway(
    private val fetch: (Endpoint,Map<String,String>) -> JSONObject,
    private val send: (TaskChange,JSONObject?) -> JSONObject
) {
    private fun find(target: TaskTarget): JSONObject? {
        val section = target.kind.section
        val data = fetch(section.endpoint,ReadQuery(section,"id",target.id.toString()).parameters()).getJSONArray("data")
        if (data.length() == 0) return null
        return data.objects().singleOrNull()?.takeIf { it.taskId("id") == target.id }
            ?: throw ConnectionIssue.Failure("Не удалось определить запись")
    }

    private fun serviceResult(source: TaskSource): String {
        val id = source.serviceId ?: return ""
        val unknown = "\nНе удалось проверить статус услуги #$id."
        if (source.conflictingService) return "\nСтатус услуги не проверен. В задаче указаны разные ID услуг."
        val owner = source.ownerId ?: return unknown
        val filter = JSONObject().put("user_service_id",id).put("user_id",owner)
        // Результат задачи уже подтвержден. Ошибка чтения услуги не требует повтора команды.
        return try {
            val reply = fetch(Endpoint.SERVICES,mapOf("filter" to filter.toString(),"limit" to "2"))
            val item = reply.objects("data").singleOrNull() ?: return unknown
            if (!reply.isNull("error") || item.taskId("user_id") != owner || item.taskId("user_service_id") != id)
                return unknown
            val status = item.field("status").takeIf { it.isNotBlank() } ?: return unknown
            "\nУслуга #$id · ${status.statusTitle()}"
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            unknown
        }
    }

    fun apply(change: TaskChange): String {
        change.claim()
        val action = change.action
        val old = change.source
        val current = old?.let {
            val row = find(it.target) ?: throw ConnectionIssue.Failure("Запись больше недоступна")
            val fresh = TaskSource(it.target,row)
            if (it.version != fresh.version || action !in fresh.actions)
                throw ConnectionIssue.Failure("Запись изменилась. Откройте ее заново.")
            row
        }
        if (action == TaskAction.CREATE) {
            change.owner?.let { userRow(it,fetch) }
            val group = fetch(Endpoint.SERVER_GROUPS,ReadQuery(ReadSection.SERVER_GROUPS,"group_id",change.group.toString()).parameters())
            if (group.objects("data").singleOrNull()?.taskId("group_id") != change.group)
                throw ConnectionIssue.Failure("Группа не найдена")
        }
        val body = change.body(current)
        try {
            val reply = send(change,body)
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error"))
            if (action.removing) {
                check(find(requireNotNull(old).target) == null)
                change.finish()
                return if (action == TaskAction.DELETE_QUEUE) "Очередь удалена, задачи перенесены в архив" else "Задача удалена"
            }
            val saved = requireNotNull(reply.optJSONArray("data")?.optJSONObject(0) ?: reply.optJSONObject("data"))
            val id = requireNotNull(saved.taskId("id"))
            if (old != null) check(id == old.target.id)
            val state = saved.field("status")
            when (action) {
                TaskAction.CREATE -> {
                    val settings = saved.getJSONObject("settings")
                    check(saved.child("event").field("name") == "TASK" &&
                        if (change.everyone) settings.isNull("user_id") else settings.taskId("user_id") == change.owner)
                    return "Задача #$id создана"
                }
                TaskAction.PAUSE -> check(state == "PAUSED")
                TaskAction.RESUME,TaskAction.RETRY -> check(state == "NEW")
                TaskAction.STOP_QUEUE -> check(state == "paused")
                TaskAction.START_QUEUE -> check(state == "active")
                TaskAction.SUCCESS -> {
                    check(state == "SUCCESS" || state == "DELAYED")
                    if (state == "SUCCESS") change.finish()
                    val task = requireNotNull(old)
                    return "${task.target.title} · ${state.statusTitle()}" + serviceResult(task)
                }
                TaskAction.RATE -> check(if (body!!.isNull("rate_limit")) saved.isNull("rate_limit") else
                    saved.field("rate_limit").toFloat() == body.getDouble("rate_limit").toFloat())
                TaskAction.EDIT -> {
                    for (key in listOf("settings","event","response")) if (body!!.optJSONObject(key) != null)
                        check(configVersion(body.getJSONObject(key)) == configVersion(saved.getJSONObject(key)))
                    check(body!!.field("delayed") == saved.field("delayed"))
                }
                else -> error("Недоступное действие")
            }
            return "${requireNotNull(old).target.title} · ${state.statusTitle()}"
        } catch (e: ConnectionIssue) { throw e }
        catch (_: Exception) { throw ConnectionIssue.Failure("Нет подтверждения от SHM. Проверьте список перед повтором.") }
    }
}

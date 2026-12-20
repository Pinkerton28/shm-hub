package dev.pinkerton.shmhub

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ServerAction(val title: String, val method: String, val special: Endpoint? = null) {
    CREATE("Создать","PUT"), EDIT("Изменить","POST"), COPY("Дублировать","PUT"),
    DELETE("Удалить","DELETE"), SSH("TEST SSH","PUT",Endpoint.SSH_TEST),
    INIT("INIT","PUT",Endpoint.SSH_INIT), MAIL("TEST MAIL","POST",Endpoint.MAIL_TEST)
}

internal val serverTransports = listOf("local","http","ssh","mail","telegram")
internal val distributions = listOf("random","by-one","evenly")
private val mailFields = listOf("user","password","from","bcc")
private val managedSettings = mailFields + listOf("cmd","template_id","key_id","max_services")

private fun JSONObject.sshTestIssue(): String? {
    val settings = parsedSettings() ?: return "Не удалось прочитать настройки сервера."
    // SHM объединяет параметры задачи с сохраненными настройками при выполнении.
    if (!settings.isNull("template_id") && settings.optString("template_id").isNotEmpty())
        return "TEST SSH недоступен. SHM может выполнить сохраненный шаблон вместо проверки."
    if (listOf("shell","stdin").any { !settings.isNull(it) && settings.optString(it).isNotEmpty() })
        return "TEST SSH недоступен. В настройках сервера задана оболочка или входной сценарий."
    return null
}

internal class ServerSource(val target: ServerTarget,row: JSONObject) {
    val version = configVersion(row)
    val sshTestIssue = row.sshTestIssue()
    val name = row.field("name")
    val values = buildMap {
        put("name",name)
        for (key in listOf("enabled","type","transport","server_gid","host"))
            if (!row.isNull(key)) put(key,row.optString(key))
    }
    private val settings = row.parsedSettings()
    val hasPassword = !settings?.optString("password","").isNullOrEmpty()
    val inputs = buildMap {
        putAll(this@ServerSource.values)
        for (key in managedSettings) if (key != "password" && settings != null && !settings.isNull(key))
            put(key,settings.optString(key))
    }
    val extra = row.maskedSettings()?.let { text ->
        JSONObject(text).apply { managedSettings.forEach { remove(it) } }.toString(2)
    }
}

internal class IdentityPair(val privateKey: String,val publicKey: String)
internal class ServerChange(
    val kind: ServerKind, val action: ServerAction, val source: ServerSource?,
    values: Map<String,String>, extra: String = "{}"
) : ReviewedChange {
    val endpoint = action.special ?: kind.section.endpoint
    val query = if (action == ServerAction.DELETE) mapOf(kind.key to requireNotNull(source).target.id.toString()) else emptyMap()
    private val sent = AtomicBoolean()
    private val fields = JSONObject()
    private val patch = JSONObject()
    override val summary = linkedMapOf<String,String>()
    var resultId: Long? = null
        private set
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    fun confirmed(id: Long) { resultId = id }
    init {
        require((source == null) == (action == ServerAction.CREATE))
        require(source == null || kind == source.target.kind)
        require(kind == ServerKind.SERVER || action.special == null && action != ServerAction.COPY)
        if (source != null) summary["ID"] = "#${source.target.id} · ${source.name}"
        summary["Действие"] = action.title
        if (action != ServerAction.DELETE) {
            val name = values["name"].orEmpty().trim()
            require(name.isNotEmpty()) { "Введите название" }
            fields.put("name",name)
            summary["Имя"] = name
            if (source != null && action != ServerAction.COPY) fields.put(kind.key,source.target.id)
            when (kind) {
                ServerKind.GROUP -> {
                    val type = values["type"].orEmpty()
                    val transport = values["transport"].orEmpty()
                    require(type in distributions && transport in serverTransports) { "Выберите тип и транспорт" }
                    fields.put("type",type).put("transport",transport)
                    if (source == null) fields.put("settings",JSONObject())
                    summary["Тип"] = distributionName(type)
                    summary["Транспорт"] = transport
                }
                ServerKind.KEY -> if (source == null) {
                    val public = values["public_key"].orEmpty()
                    val privatePart = values["private_key"].orEmpty()
                    require(!public.contains("PRIVATE KEY",true)) { "Проверьте публичную часть" }
                    fields.put("public_key",public).put("private_key",privatePart).put("fingerprint","")
                    summary["Приватный ключ"] = if (privatePart.isBlank()) "Нет" else "Задан"
                    summary["Публичный ключ"] = if (public.isBlank()) "Нет" else "Задан"
                }
                ServerKind.SERVER -> server(values,extra)
            }
        }
    }

    private fun server(v: Map<String,String>,extra: String) {
        val group = requireNotNull(v["server_gid"]?.toLongOrNull()?.takeIf { it > 0 }) { "Выберите группу" }
        val transport = v["transport"].orEmpty()
        require(transport in serverTransports) { "Проверьте транспорт группы" }
        val host = v["host"].orEmpty().trim()
        require(transport == "local" || host.isNotBlank()) { "Введите хост" }
        val enabled = if (v["enabled"] == "1") 1 else 0
        fields.put("server_gid",group).put("transport",transport).put("enabled",enabled).put("host",host)
        summary["Группа"] = "#$group · $transport"
        if (host.isNotEmpty()) summary["Хост"] = visibleHost(host)
        summary["Статус"] = serverState(enabled.toString())
        if (action == ServerAction.SSH) {
            require(transport == "ssh") { "Выберите группу SSH" }
            val issue = requireNotNull(source).sshTestIssue
            require(issue == null) { issue.orEmpty() }
            val key = requireNotNull(v["key_id"]?.toLongOrNull()?.takeIf { it > 0 }) { "Выберите ключ SSH" }
            fields.put("key_id",key)
            summary["Ключ"] = "#$key"
            summary["Проверить"] = "Подключение по SSH командой uname"
            return
        }
        val old = if (source == null) JSONObject() else JSONObject(requireNotNull(source.extra))
        val next = recordJson(extra) as? JSONObject ?: throw IllegalArgumentException("Настройки должны быть объектом JSON")
        require(managedSettings.none { next.has(it) }) { "Используйте поля формы для параметров подключения" }
        val labels = mutableListOf<String>()
        val changes = jsonChanges(old,next,labels,removals = mutableSetOf())
        for (key in changes.keys()) patch.put(key,changes.get(key))
        if (labels.isNotEmpty()) summary["Настройки"] = labels.joinToString()
        val limit = requireNotNull(v["max_services"].orEmpty().ifBlank { "0" }.toIntOrNull()?.takeIf { it >= 0 }) {
            "Проверьте ограничение количества услуг"
        }
        patch.put("max_services",limit)
        summary["Огр. кол-ва услуг"] = limit.toString()
        val command = v["mode"] == "cmd"
        require(!command || transport == "ssh") { "Команда доступна для SSH" }
        require(when (action) {
            ServerAction.INIT -> transport == "ssh" && !command
            ServerAction.MAIL -> transport == "mail"
            else -> true
        }) { "Проверьте транспорт и обработчик" }
        val handler = v[if (command) "cmd" else "template_id"].orEmpty()
        if (action.special == null || action == ServerAction.INIT)
            require(handler.isNotBlank()) { if (command) "Введите команду" else "Выберите шаблон" }
        patch.put("cmd",if (command) handler else JSONObject.NULL)
        patch.put("template_id",if (command) JSONObject.NULL else handler)
        summary["Использовать"] = if (command) "Команду" else handler
        if (transport == "ssh") {
            val key = v["key_id"]?.toLongOrNull()?.takeIf { it > 0 }
            patch.put("key_id",key ?: JSONObject.NULL)
            summary["Ключ"] = key?.let { "#$it" } ?: "Нет"
        } else if (source?.values?.get("transport") == "ssh") patch.put("key_id",JSONObject.NULL)
        if (transport == "mail") {
            for (key in mailFields - "password") if (key in v) patch.put(key,v[key])
            when {
                v["clear_password"] == "1" -> { patch.put("password",JSONObject.NULL); summary["Пароль"] = "Удалить" }
                !v["password"].isNullOrEmpty() -> { patch.put("password",v["password"]); summary["Пароль"] = "Заменить" }
                source?.hasPassword == true -> summary["Пароль"] = "Использовать сохраненный"
            }
        } else if (source?.values?.get("transport") == "mail") mailFields.forEach { patch.put(it,JSONObject.NULL) }
        if (action == ServerAction.COPY) summary["Копирование"] = "Включая сохраненные настройки подключения"
        when (action) {
            ServerAction.INIT -> summary["Выполнить"] = "Шаблон на сервере"
            ServerAction.MAIL -> summary["Отправить"] = "Тестовое письмо"
            else -> Unit
        }
    }

    fun body(current: JSONObject?): JSONObject? {
        if (action == ServerAction.DELETE) return null
        if (action == ServerAction.SSH) {
            val issue = requireNotNull(current).sshTestIssue()
            if (issue != null) throw ConnectionIssue.Failure(issue)
            return JSONObject().put("server_id",requireNotNull(source).target.id)
                .put("host",fields.getString("host")).put("key_id",fields.getLong("key_id")).put("cmd","uname")
        }
        val body = JSONObject(fields.toString())
        if (kind != ServerKind.SERVER) return body
        val settings = if (current == null) JSONObject() else JSONObject(requireNotNull(current.parsedSettings()).toString())
        mergeUserSettings(settings,patch)
        if (action == ServerAction.INIT) {
            settings.put("host",fields.getString("host"))
            settings.put("server_id",requireNotNull(source).target.id)
            return settings
        }
        return body.put("settings",settings)
    }
    val groupId get() = fields.optLong("server_gid")
    val transport get() = fields.optString("transport")
}

internal class ServerGateway(
    private val fetch: (Endpoint,Map<String,String>) -> JSONObject,
    private val send: (ServerChange,JSONObject?) -> JSONObject
) {
    private fun find(target: ServerTarget): JSONObject? {
        val (kind,id) = target
        val data = fetch(kind.section.endpoint,ReadQuery(kind.section,kind.key,id.toString()).parameters()).getJSONArray("data")
        if (data.length() == 0) return null
        return data.objects().singleOrNull()?.takeIf { it.optLong(kind.key) == id }
            ?: throw ConnectionIssue.Failure("Не удалось определить запись")
    }

    fun apply(change: ServerChange): String {
        change.claim()
        val source = change.source
        val current = source?.let { old ->
            find(old.target)?.takeIf { configVersion(it) == old.version }
                ?: throw ConnectionIssue.Failure("Запись изменилась. Откройте ее заново.")
        }
        val kind = change.kind
        val action = change.action
        if (change.groupId > 0 && find(ServerTarget(ServerKind.GROUP,change.groupId))?.field("transport") != change.transport)
            throw ConnectionIssue.Failure("Группа изменилась. Выберите ее заново.")
        val body = change.body(current)
        try {
            val reply = send(change,body)
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error"))
            if (action == ServerAction.MAIL) return "SHM принял запрос на отправку письма"
            val result = reply.optJSONArray("data")?.optJSONObject(0) ?: reply.optJSONObject("data")
            if (action.special != null) {
                val pipeline = requireNotNull(result).getLong("pipeline_id")
                check(pipeline > 0)
                change.confirmed(pipeline)
                return "Задача #$pipeline"
            }
            if (action == ServerAction.DELETE) {
                check(find(requireNotNull(source).target) == null)
                return "Запись удалена"
            }
            val id = if (action.method == "PUT") requireNotNull(result).getLong(kind.key) else requireNotNull(source).target.id
            val saved = requireNotNull(find(ServerTarget(kind,id)))
            checkNotNull(body)
            for (key in body.keys()) {
                when (key) {
                    "private_key","fingerprint" -> Unit
                    "settings" -> check(configVersion(body.getJSONObject(key)) == configVersion(requireNotNull(saved.parsedSettings())))
                    "public_key" -> check(body.optString(key).trim() == saved.optString(key,"").trim())
                    else -> check(saved.optString(key,"") == body.optString(key))
                }
            }
            change.confirmed(id)
            return "${kind.title} #$id · сохранено"
        } catch (e: ConnectionIssue) { throw e }
        catch (_: Exception) { throw ConnectionIssue.Failure("Нет подтверждения от SHM. Обновите список перед повтором.") }
    }
}

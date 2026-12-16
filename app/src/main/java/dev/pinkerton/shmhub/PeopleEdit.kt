package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal enum class PeopleKind(val title: String, val endpoint: Endpoint) {
    USER("Создание пользователя",Endpoint.USERS),
    ACCOUNT("Создание аккаунта",Endpoint.ACCOUNTS),
    GROUP("Создание группы",Endpoint.GROUPS),
    PERSONAL("Создание персональных данных",Endpoint.PROFILES)
}

internal val accountTypes = linkedMapOf("login" to "Логин","email" to "E-Mail","phone" to "Телефон",
    "telegram" to "Telegram","max" to "Max","token" to "Token")
internal val loginTypes = setOf("login","email","phone")
internal val tokenTimes = linkedMapOf("" to "Без ограничения","1H" to "1 час","24H" to "24 часа",
    "7d" to "7 дней","30d" to "30 дней","90d" to "90 дней","1y" to "1 год")
internal val accessMethods = listOf("GET","POST","PUT","DELETE")
internal fun validNetwork(value: String): Boolean {
    val host = value.substringBefore('/')
    val ipv6 = ':' in host
    if ('/' in value) {
        val bits = value.substringAfter('/')
        if (!bits.matches(Regex("[0-9]{1,3}")) || bits.toInt() > (if (ipv6) 128 else 32)) return false
    }
    if (ipv6) return host.matches(Regex("[0-9a-fA-F:]+")) &&
        runCatching { InetAddress.getByName(host) is Inet6Address }.getOrDefault(false)
    val parts = host.split('.')
    return parts.size == 4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 && n.toString() == it } == true }
}

internal fun rulesJson(rules: List<AccessRule>) = JSONArray().apply {
    for (r in rules) {
        require(r.uri.isNotBlank() && r.action in setOf("allow","deny") &&
            r.methods.isNotEmpty() && r.methods.all { it in accessMethods || it == "*" }) { "Проверьте правила доступа" }
        put(JSONObject().put("uri",r.uri).put("methods",JSONArray(r.methods)).put("action",r.action))
    }
}

internal fun setAccess(rules: List<AccessRule>,policy: String,path: String,method: String,enabled: Boolean): List<AccessRule> {
    val action = if (policy == "deny") "allow" else "deny"
    val result = rules.filterNot { it.action == action && it.uri == path && it.methods == listOf(method) }
    return if (enabled == (policy == "deny")) result + AccessRule(path,listOf(method),action) else result
}

internal fun accountExtra(item: ProfileAccount?): String {
    val data = JSONObject(item?.settings ?: "{}")
    for (key in listOf("gid","allowed_ips","ttl","expire_at","expire","verified","created","password")) data.remove(key)
    if (item?.type in setOf("email","phone")) data.optJSONObject(item?.type.orEmpty())?.remove("verified")
    return data.toString(2)
}

internal class PeopleChange(
    val kind: PeopleKind, val owner: Long? = null, val account: ProfileAccount? = null,
    val personal: PersonalRecord? = null, val group: UserGroup? = null, val delete: Boolean = false,
    values: Map<String,String> = emptyMap(), extra: String = "{}", rules: List<AccessRule> = emptyList()
) : ReviewedChange {
    val endpoint = kind.endpoint
    val method = when {
        delete -> "DELETE"
        account != null || personal != null || group != null -> "POST"
        else -> "PUT"
    }
    private val sent = AtomicBoolean()
    private val fields = JSONObject()
    private val patch = JSONObject()
    override val summary = linkedMapOf<String,String>()
    var resultId: Long? = null
        private set
    private var token: String? = null
    fun takeToken() = token.also { token = null }
    fun confirm(id:Long, secret:String? = null) { resultId = id; token = secret }
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    init {
        require(account == null || kind == PeopleKind.ACCOUNT)
        require(personal == null || kind == PeopleKind.PERSONAL)
        require(group == null || kind == PeopleKind.GROUP)
        require(!delete || account != null || personal != null || group != null)
        if (kind == PeopleKind.PERSONAL || kind == PeopleKind.ACCOUNT) {
            require(owner != null && owner > 0) { "Выберите пользователя" }
            fields.put("user_id",owner)
            summary["Пользователь"] = "#$owner"
        }
        when (kind) {
            PeopleKind.USER -> {
                for ((key,label) in mapOf("full_name" to "Полное имя","login" to "Логин")) {
                    val text = values[key].orEmpty().trim()
                    if (text.isNotBlank()) { fields.put(key,text); summary[label] = text }
                }
                values["gid"]?.toLongOrNull()?.let { fields.put("gid",it); summary["Группа"] = "#$it" }
                password(values)
            }
            PeopleKind.GROUP -> {
                if (group != null) {
                    require(group.id > 1 && (!delete || group.id > 2)) { "Системная группа защищена" }
                    summary["Группа"] = "#${group.id} · ${group.name}"
                    fields.put("gid",group.id)
                }
                if (!delete) {
                    val name = values["name"].orEmpty().trim()
                    require(name.isNotEmpty()) { "Введите название группы" }
                    val admin = values["admin"] == "1"
                    require(group?.id != 2L || admin == group.admin) { "Нельзя менять тип группы №2" }
                    val policy = values["policy"] ?: "allow"
                    require(policy in setOf("allow","deny"))
                    fields.put("name",name).put("is_admin",if (admin) 1 else 0)
                        .put("default_policy",policy).put("rules",rulesJson(rules))
                    summary["Название"] = name
                    summary["Тип группы"] = if (admin) "Администратор" else "Пользователь"
                    summary["Политика по умолчанию"] = if (policy == "deny") "Запретить" else "Разрешить"
                    summary["Правила"] = rules.size.toString()
                }
            }
            PeopleKind.ACCOUNT -> accountFields(values,extra)
            PeopleKind.PERSONAL -> {
                if (personal != null) {
                    require(personal.owner == owner && personal.id.toLong() > 0)
                    fields.put("id",personal.id.toLong())
                    summary["ID"] = personal.id
                }
                if (!delete) {
                    val data = recordJson(extra)
                    if (personal == null) fields.put("data",data)
                    else {
                        val before = personal.document?.let(::recordJson) ?: JSONObject()
                        if (before is JSONObject && data is JSONObject) patchData(before,data)
                        else {
                            require(!extra.contains("Скрыто") && !before.toString().contains("Скрыто")) { "Скрытые поля менять нельзя" }
                            fields.put("data",data)
                        }
                    }
                }
            }
        }
    }

    private fun password(v:Map<String,String>) {
        val pass = v["password"].orEmpty()
        if (pass.isEmpty()) return
        require(pass.length in 6..64) { "Пароль от 6 до 64 символов" }
        if (kind == PeopleKind.ACCOUNT) require(pass == v["repeat"]) { "Пароли не совпадают" }
        fields.put("password",pass)
        summary["Пароль"] = "Задан"
    }

    private fun patchData(before:JSONObject,after:JSONObject) {
        val keys = mutableListOf<String>()
        val delta = jsonChanges(before,after,keys,removals = mutableSetOf())
        for (key in delta.keys()) patch.put(key,delta.get(key))
        if (keys.isNotEmpty()) summary["Поля"] = keys.joinToString()
    }

    private fun accountFields(v:Map<String,String>,extra:String) {
        val type = account?.type ?: v["type"].orEmpty()
        require(type in accountTypes || account != null) { "Выберите тип аккаунта" }
        fields.put("type",type)
        summary["Тип"] = accountTypes[type] ?: type
        if (account != null) {
            require(account.owner != null && (!delete || owner == account.owner))
            summary["Аккаунт"] = account.login
            if (owner != account.owner) summary["Прежний владелец"] = "#${account.owner}"
            if (delete) {
                summary["Последствие"] = "SHM также очистит основной логин пользователя."
                return
            }
        } else if (type != "token") {
            val login = v["login"].orEmpty().trim()
            require(login.length in 1..128) { "Введите аккаунт" }
            fields.put("login",login)
            summary["Аккаунт"] = login
        }
        val json = recordJson(extra) as? JSONObject ?: throw IllegalArgumentException("Settings должны быть объектом JSON")
        require(listOf("gid","allowed_ips","ttl","expire_at","expire","verified","created","password").none { json.has(it) }) {
            "Используйте поля формы для параметров доступа"
        }
        patchData(JSONObject(accountExtra(account)),json)
        val ips = v["ips"].orEmpty().split(Regex("[,;\\s]+")).filter { it.isNotBlank() }.distinct()
        require(ips.all(::validNetwork)) { "Проверьте IP и длину подсети" }
        patch.put("allowed_ips",if (ips.isEmpty()) JSONObject.NULL else JSONArray(ips))
        summary["Разрешенные IP"] = ips.joinToString().ifBlank { "Без ограничений" }
        if (type in loginTypes || type == "token") {
            val gid = v["gid"]?.toLongOrNull()?.takeIf { it > 0 }
            patch.put("gid",gid ?: JSONObject.NULL)
            summary["Группа"] = gid?.let { "#$it" } ?: "По умолчанию"
        }
        if (type == "token" && account == null) {
            val ttl = v["ttl"].orEmpty()
            require(ttl in tokenTimes)
            if (ttl.isNotEmpty()) patch.put("ttl",ttl)
            summary["Срок действия"] = tokenTimes.getValue(ttl)
        }
        if (account != null && type in loginTypes) {
            if (v["primary"] == "1") {
                fields.put("primary",1)
                summary["Основной логин"] = account.login
            }
            if (type != "login" && "verified" in v) {
                val verified = v["verified"] == "1"
                val nested = patch.optJSONObject(type) ?: JSONObject()
                patch.put(type,nested.put("verified",verified))
                summary["Верифицирован"] = if (verified) "Да" else "Нет"
            }
            password(v)
        }
    }

    fun query(current:JSONObject?):Map<String,String> = if (!delete) emptyMap() else when (kind) {
        PeopleKind.ACCOUNT -> mapOf("login" to requireNotNull(current).getString("login"),
            "type" to requireNotNull(account).type,"user_id" to owner.toString())
        PeopleKind.GROUP -> mapOf("gid" to requireNotNull(group).id.toString())
        PeopleKind.PERSONAL -> mapOf("id" to requireNotNull(personal).id,"user_id" to owner.toString())
        else -> error("Неверный тип записи")
    }

    fun body(current:JSONObject?):JSONObject? {
        if (delete) return null
        val body = JSONObject(fields.toString())
        if (account != null) body.put("login",requireNotNull(current).getString("login"))
        if (kind == PeopleKind.ACCOUNT || kind == PeopleKind.PERSONAL && !body.has("data")) {
            val key = if (kind == PeopleKind.ACCOUNT) "settings" else "data"
            val full = if (current == null) JSONObject() else JSONObject(requireNotNull(current.parsedSettings(key)).toString())
            mergeUserSettings(full,patch)
            body.put(key,full)
        }
        return body
    }
}

internal class PeopleGateway(
    private val fetch:(Endpoint,Map<String,String>) -> JSONObject,
    private val send:(PeopleChange,Map<String,String>,JSONObject?) -> JSONObject
) {
    private fun rows(endpoint:Endpoint,key:String,id:Long):List<JSONObject> {
        val filter = JSONObject().put(key,id)
        val reply = fetch(endpoint,mapOf("filter" to filter.toString(),"limit" to "0"))
        val data = reply.getJSONArray("data").objects()
        check(data.all { it.optLong(key) == id } && reply.optInt("items",data.size) == data.size)
        return data
    }
    private fun before(c:PeopleChange):JSONObject? {
        val (key,id,version) = when {
            c.account != null -> Triple("user_id",requireNotNull(c.account.owner),c.account.version)
            c.group != null -> Triple("gid",c.group.id,c.group.version)
            c.personal != null -> Triple("id",c.personal.id.toLong(),c.personal.version)
            else -> return null
        }
        return rows(c.endpoint,key,id).singleOrNull { configVersion(it) == version }
            ?: throw ConnectionIssue.Failure("Запись изменилась. Откройте ее заново.")
    }

    fun apply(c:PeopleChange):String {
        c.claim()
        val current = before(c)
        if (!c.delete && c.owner != null) userRow(c.owner,fetch)
        val body = c.body(current)
        val query = c.query(current)
        try {
            val reply = send(c,query,body)
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error"))
            if (c.delete) {
                val remaining = when (c.kind) {
                    PeopleKind.GROUP -> rows(c.endpoint,"gid",requireNotNull(c.group).id)
                    PeopleKind.PERSONAL -> rows(c.endpoint,"id",requireNotNull(c.personal).id.toLong())
                    PeopleKind.ACCOUNT -> rows(c.endpoint,"user_id",requireNotNull(c.owner)).filter {
                        it.field("type") == query["type"] && it.optString("login") == query["login"]
                    }
                    else -> error("Неверный тип записи")
                }
                check(remaining.isEmpty())
                return "Запись удалена"
            }
            val result = reply.getJSONArray("data").getJSONObject(0)
            checkNotNull(body)
            return when (c.kind) {
                PeopleKind.USER -> {
                    val id = result.getLong("user_id")
                    check(id > 0)
                    val saved = userRow(id,fetch)
                    if (body.optLong("gid") > 0) check(saved.optLong("gid") == body.optLong("gid"))
                    c.confirm(id)
                    "Пользователь #$id создан"
                }
                PeopleKind.GROUP -> {
                    val id = result.getLong("gid")
                    check(c.group == null || id == c.group.id)
                    val saved = rows(c.endpoint,"gid",id).single()
                    for (key in listOf("name","default_policy","is_admin")) check(body.field(key) == saved.field(key))
                    fun rules(value:JSONObject) = configVersion(JSONObject().put("rules",value.getJSONArray("rules")))
                    check(rules(body) == rules(saved))
                    c.confirm(id)
                    "Группа #$id сохранена"
                }
                PeopleKind.PERSONAL -> {
                    val id = result.getLong("id")
                    check(c.personal == null || id.toString() == c.personal.id)
                    val saved = rows(c.endpoint,"id",id).single()
                    check(saved.getLong("user_id") == c.owner)
                    fun data(value:JSONObject) = configVersion(JSONObject().put("data",value.get("data")))
                    check(data(body) == data(saved))
                    "Персональные данные #$id сохранены"
                }
                PeopleKind.ACCOUNT -> {
                    val id = requireNotNull(c.owner)
                    check(result.getLong("user_id") == id)
                    val type = result.getString("type")
                    val login = result.getString("login")
                    val issued = type == "token" && c.method == "PUT"
                    val lookup = if (issued) MessageDigest.getInstance("SHA-256").digest(login.toByteArray())
                        .joinToString("") { "%02x".format(it) } else login
                    val saved = rows(c.endpoint,"user_id",id).single { it.field("type") == type && it.optString("login") == lookup }
                    if (body.optInt("primary") == 1) check(saved.field("primary").yesNo() == "Да")
                    val settings = saved.getJSONObject("settings")
                    val expected = body.getJSONObject("settings")
                    for (key in listOf("gid","allowed_ips")) check(settings.optString(key,"") == expected.optString(key,""))
                    if (expected.child(type).has("verified")) check(settings.child(type).field("verified").yesNo() ==
                        expected.child(type).field("verified").yesNo())
                    if (issued) {
                        check(login.isNotBlank())
                        c.confirm(id,login)
                        "Токен создан"
                    } else "Аккаунт сохранен"
                }
            }
        } catch (e:ConnectionIssue) { throw e }
        catch (_:Exception) { throw ConnectionIssue.Failure("Нет подтверждения от SHM. Проверьте запись перед повтором.") }
    }
}

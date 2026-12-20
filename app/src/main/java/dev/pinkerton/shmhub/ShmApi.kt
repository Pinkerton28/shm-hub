package dev.pinkerton.shmhub

import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import okhttp3.HttpUrl
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection

internal const val pageSize = 25

internal enum class Endpoint(val path: String) {
    CHECK("system/admin/auth"),
    PANEL_CONFIG("config.js"),
    PANEL_VERSION("version.json"),
    SYSTEM_VERSION("admin/system/version"),
    CLIENT_DOCS("swagger.json"),
    ADMIN_DOCS("swagger_admin.json"),
    COMPANY("company"),
    LOGIN("user/auth"),
    LOGOUT("user/logout.cgi"),
    CURRENT_USER("user"),
    PASSKEY("user/auth/passkey"),
    USERS("admin/user"),
    MANUAL_PAYMENT("admin/user/payment"),
    USER_PASSWORD("admin/user/passwd"),
    USER_SESSION("admin/user/session"),
    CLIENT_CONFIG("admin/config/cli"),
    SEARCH("admin/user/search"),
    PAYMENTS("admin/user/pay"),
    STATUSES("admin/user/service/statuses"),
    ACCOUNTS("admin/user/accounts"),
    GROUPS("admin/user/group"),
    USER_LOCATIONS("system/locations"),
    ADMIN_LOCATIONS("admin/system/locations"),
    PROFILES("admin/user/profile"),
    SERVICES("admin/user/service"),
    ORDER("admin/service/order"),
    STOP("admin/user/service/stop"),
    ACTIVATE("admin/user/service/activate"),
    CHANGE("admin/user/service/change"),
    SERVICE_TASKS("admin/user/service/spool"),
    WITHDRAWALS("admin/user/service/withdraw"),
    BONUSES("admin/user/bonus"),
    STORAGE("admin/storage/manage"),
    PROMO("admin/promo"),
    CATALOG("admin/service"),
    CATALOG_CHILDREN("admin/service/children"),
    EVENTS("admin/service/event"),
    SERVERS("admin/server"),
    SERVER_GROUPS("admin/server/group"),
    IDENTITIES("admin/server/identity"),
    QUEUES("admin/spool/queues"),
    JOBS("admin/spool"),
    JOB_PAUSE("admin/spool/manual/pause"),
    JOB_RESUME("admin/spool/manual/resume"),
    JOB_RETRY("admin/spool/manual/retry"),
    JOB_SUCCESS("admin/spool/manual/success"),
    QUEUE_PAUSE("admin/spool/queues/pause"),
    QUEUE_RESUME("admin/spool/queues/resume"),
    QUEUE_DELETE("admin/spool/queues/delete"),
    JOB_STATUSES("admin/spool/statuses"),
    SSH_TEST("admin/transport/ssh/test"),
    SSH_INIT("admin/transport/ssh/init"),
    MAIL_TEST("admin/mail_test.cgi"),
    GENERATE_KEY("admin/server/identity/generate"),
    CONSOLE("admin/console.cgi"),
    ARCHIVE("admin/spool/history"),
    TEMPLATES("admin/template"),
    TEMPLATE_RENAME("admin/template-rename"),
    FAVORITES("admin/template-favorites"),
    EXECUTE("admin/template-execute"),
    TEMPLATE_SERVICE("template"),
    VERSION_SAVE("admin/cloud/template/save"),
    AUTHOR("admin/cloud/template/identity"),
    SHARE_TEMPLATE("admin/cloud/template/share"),
    UNPUBLISH("admin/cloud/template/public/unpublish"),
    VOTE("admin/cloud/template/public/vote"),
    TRACKING("admin/cloud/template/tracking"),
    DELETE_VERSION("admin/cloud/template/delete"),
    DELETE_VERSIONS("admin/cloud/template/delete-all"),

    CONFIG("admin/config"),
    OTP_STATUS("user/otp"),
    OTP_SETUP("user/otp/setup"),
    REGISTER_KEY("user/passkey/register"),
    BOT_CONFIG("admin/config/telegram"),
    BOT_SEND("telegram/send_message"),
    BOT_UPDATES("telegram/get_updates"),
    BOT_SET("telegram/set_webhook"),
    BOT_DROP("telegram/delete_webhook"),
    PASSKEYS("user/passkey"),
    PASSWORD_STATUS("user/password-auth"),
    LOGS("admin/logs/api"),
    ANALYTICS("admin/analytics"),
    TOPOLOGY("admin/topology"),
    TOPOLOGY_CLEAR("admin/topology/cache/clear"),
    CLOUD("admin/cloud/user"),
    CLOUD_AUTH("admin/cloud/user/auth"),
    CLOUD_EMAIL("admin/cloud/user/email"),
    RESET_CODE("admin/cloud/user/passwd/reset/code"),
    RESET_VERIFY("admin/cloud/user/passwd/reset/code/verify"),
    CLOUD_PAY("admin/cloud/paysystems"),
    SUB_LIST("admin/cloud/proxy/service/sub/list"),
    SUB_ORDER("admin/cloud/proxy/service/sub/reg"),
    SUB_RENEW("admin/cloud/proxy/service/sub/renewal"),
    PROVIDER_ORDER("admin/cloud/proxy/service/paysystems/order"),
    PAY_CONFIG("admin/config/pay_systems"),

    SUBSCRIPTION("admin/cloud/proxy/service/sub/get"),
    PROVIDERS("admin/cloud/proxy/service/paysystems/list"),
    CURRENCIES("admin/cloud/currencies"),
    SHARED("admin/cloud/template/share/list"),
    MARKET("admin/cloud/template/public/list"),
    OWN("admin/cloud/template/own-list"),
    VERSIONS("admin/cloud/template/info"),
    VERSION_SOURCE("admin/cloud/template/import")
}

internal fun serverReply(endpoint: Endpoint, raw: String): JSONObject {
    // mail_test.cgi в SHM 3.10.0 отвечает пустым массивом после постановки письма в очередь.
    if (endpoint == Endpoint.MAIL_TEST && raw.trim().matches(Regex("""\[\s*]"""))) return JSONObject()
    return JSONObject(raw)
}

internal sealed class ConnectionIssue : Exception() {
    class Gate(val origin: HttpUrl) : ConnectionIssue()
    class SignIn : ConnectionIssue()
    class Failure(val reason: String) : ConnectionIssue()
}

internal data class ShmUser(val id: Long, val name: String, val balance: BigDecimal?, val blocked: Boolean)
internal data class ShmPayment(val id: Long, val user: Long, val amount: BigDecimal, val date: String, val system: String)
internal data class Batch<T>(val rows: List<T>, val total: Int)
internal data class Overview(
    val userCount: Int, val services: Int, val byStatus: Map<String, Int>,
    val days: Map<LocalDate, BigDecimal>
)
internal sealed interface LoginResult {
    object Otp : LoginResult
    class Session(val id: String) : LoginResult
}

private fun fail(message: String): Nothing = throw ConnectionIssue.Failure(message)
private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

internal fun endpointUrl(server: HttpUrl, endpoint: Endpoint, query: Map<String, String> = emptyMap()): String {
    if (endpoint==Endpoint.PANEL_CONFIG || endpoint==Endpoint.PANEL_VERSION) {
        require(query.isEmpty())
        return server.origin()+"/"+endpoint.path
    }
    val suffix = query.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }
    val prefix = if (endpoint in setOf(Endpoint.CONSOLE,Endpoint.MAIL_TEST,Endpoint.LOGOUT)) "shm" else "shm/v1"
    return "${server.origin()}/$prefix/${endpoint.path}" + if (suffix.isBlank()) "" else "?$suffix"
}

internal fun paymentFilter(value: String, byUser: Boolean): String {
    require(value.matches(Regex("[0-9]+")) && value.toLongOrNull() != null)
    val field = if (byUser) "user_id" else "id"
    return """{"$field":"$value"}"""
}

internal fun dailyTotals(rows: List<ShmPayment>, today: LocalDate): Map<LocalDate, BigDecimal> {
    val values = (6 downTo 0).associate { today.minusDays(it.toLong()) to BigDecimal.ZERO }.toMutableMap()
    for (row in rows) {
        if (row.system.lowercase() in setOf("", "manual", "0")) continue
        val date = LocalDate.parse(row.date.take(10))
        if (date in values) values[date] = values.getValue(date) + row.amount
    }
    return values
}

private fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONObject.requiredId(key: String) = string(key).toLongOrNull() ?: fail("SHM не вернул идентификатор")
internal fun JSONObject.payment() = ShmPayment(
    requiredId("id"), requiredId("user_id"),
    string("money").toBigDecimalOrNull() ?: fail("Некорректная сумма платежа"),
    string("date"), string("pay_system_id")
)

internal class ShmApi(private val server: HttpUrl, private val gateCookie: String, private val session: String? = null) {
    private fun request(
        endpoint: Endpoint,
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null
    ): JSONObject {
        val raw = transfer(endpoint, query, body).toString(Charsets.UTF_8)
        val objectValue = if (raw.trimStart().startsWith("[")) {
            JSONObject().put("data", JSONArray(raw))
        } else JSONObject(raw)
        if (objectValue.optInt("status", 200) >= 400 || objectValue.opt("error") is String &&
            objectValue.optString("error").isNotBlank()) fail("Запрос отклонен сервером SHM")
        return objectValue
    }

    fun downloadPage(part: DownloadPart, params: Map<String,String>): JSONObject {
        require(part != DownloadPart.HOME)
        return request(part.endpoint,params)
    }

    fun downloadDetails(part: DownloadPart): JSONObject {
        val details = JSONObject()
        try {
            when (part) {
                DownloadPart.SERVERS, DownloadPart.EVENTS -> {
                    val groups = request(Endpoint.SERVER_GROUPS,mapOf("limit" to "0")).objects("data")
                    details.put("groups",JSONArray(groups.map {
                        JSONObject().put("group_id",it.field("group_id")).put("name",it.field("name")).put("transport",it.field("transport"))
                    }))
                }
                DownloadPart.JOBS -> details.put("counts",JSONObject(statusCounts(request(Endpoint.JOB_STATUSES))))
                DownloadPart.TEMPLATES -> request(Endpoint.FAVORITES).templatePayload().optJSONArray("favorites")?.let {
                    details.put("favorites",JSONArray(it.strings()))
                }
                else -> Unit
            }
        } catch (_: ConnectionIssue.Failure) {
            // Основной список доступен и без прав на дополнительные сведения.
        }
        return details
    }

    fun storage(record: ClientRecord.Storage): StorageContent =
        StorageContent(transfer(Endpoint.STORAGE, emptyMap(), null, record), record.json)

    fun uses(code: String): PromoHistory = promoHistory(code) { request(Endpoint.PROMO, it) }

    fun saveSettings(change: ConfigChange) {
        saveConfiguration(change, { request(Endpoint.CONFIG, mapOf("limit" to "0")) }) { method, key, payload ->
            val bytes = transfer(Endpoint.CONFIG, emptyMap(), payload, update = ConfigWrite(method,key))
            val response = JSONObject(bytes.toString(Charsets.UTF_8))
            if (response.optInt("status",200) >= 400 || !response.isNull("error") && response.optString("error").isNotBlank())
                fail("SHM отклонил изменение настроек")
        }
    }

    private sealed interface Write {
        val method: String
    }
    private class ConfigWrite(override val method: String, val key: String) : Write
    private class UserWrite(val id: Long) : Write { override val method = "POST" }

    private class KeyWrite(val change:ConfigKeyChange):Write {
        override val method = if (change.deleting) "DELETE" else if (change.arrayEdit) "POST" else "PUT"
    }

    fun changeKey(change:ConfigKeyChange) = change.apply({
        request(Endpoint.CONFIG,mapOf("key" to change.name,"limit" to "2"))
    },{
        JSONObject(transfer(Endpoint.CONFIG,change.query,change.body,update=KeyWrite(change)).toString(Charsets.UTF_8))
    })

    fun isKeycloakAdmin() = keycloakAdmin(request(Endpoint.CURRENT_USER))

    private object SessionExit : Write { override val method = "POST" }

    fun logout():Boolean = confirmSessionExit({
        val reply = transfer(Endpoint.LOGOUT,emptyMap(),JSONObject(),update=SessionExit)
        JSONObject(reply.toString(Charsets.UTF_8))
    },{
        request(Endpoint.CURRENT_USER)
    })

    private class CloudWrite(val change:CloudChange):Write {
        override val method = change.action.method
    }

    fun cloud() = CloudGateway({ request(it) }) { change ->
        val raw = transfer(change.endpoint,change.query,change.body,update=CloudWrite(change)).toString(Charsets.UTF_8)
        when {
            raw.isBlank() && change.action==CloudAction.LOGOUT -> JSONObject()
            raw.trimStart().startsWith("[") -> JSONObject().put("data",JSONArray(raw))
            else -> JSONObject(raw)
        }
    }

    fun cloudRead(endpoint:Endpoint):JSONObject {
        require(endpoint in setOf(Endpoint.CLOUD,Endpoint.SUBSCRIPTION,Endpoint.SUB_LIST,Endpoint.PROVIDERS,
            Endpoint.PAY_CONFIG,Endpoint.CURRENCIES,Endpoint.CLOUD_PAY))
        return request(endpoint)
    }

    private object ClearTopology : Write { override val method = "POST" }

    fun diagram() = DiagramGateway({ endpoint,params -> request(endpoint,params) },::storage,
        { records().apply(it) },{
            JSONObject(transfer(Endpoint.TOPOLOGY_CLEAR,emptyMap(),JSONObject(),update = ClearTopology).toString(Charsets.UTF_8))
        })

    private class TemplateWrite(val change:TemplateChange):Write {
        override val method = change.action.method
    }

    fun templates() = TemplateGateway({ endpoint,params -> request(endpoint,params) }) { change,body ->
        val raw = transfer(change.action.endpoint,change.query,body,update = TemplateWrite(change)).toString(Charsets.UTF_8)
        if (change.action.endpoint == Endpoint.TEMPLATES && body != null && raw.trim() == body.getString("id"))
            JSONObject().put("status",200)
        else JSONObject(raw)
    }

    fun cloudInfo(query:ReadQuery):JSONObject {
        require(query.section == ReadSection.VERSIONS)
        val info = request(Endpoint.VERSIONS,query.parameters()).templatePayload()
        if (info.field("template_id") != query.value) fail("Облачный шаблон не совпадает")
        return info
    }

    fun cloudCopy(query:ReadQuery,revision:CloudRevision):JSONObject {
        require(query.section == ReadSection.VERSIONS && revision.version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+""")))
        val result = request(Endpoint.VERSION_SOURCE,query.parameters() + ("version" to revision.version)).templatePayload()
        val row = if (result.has("template")) result else result.templatePayload()
        if (row.field("template_id") != query.value || row.revision() != revision ||
            !revision.hash.matches(Regex("[a-f0-9]{64}")) || row.opt("template") !is String) fail("Обновите список версий")
        return row
    }

    fun cloudAuthor() = request(Endpoint.AUTHOR).templatePayload().field("login")
    fun tracking(query:ReadQuery) = request(Endpoint.TRACKING,query.parameters()).templatePayload()

    private class AdminWrite(val change:AdminChange): Write {
        override val method = change.action.method
    }

    fun newBotInfo():BotInfo {
        val config = currentConfig(request(Endpoint.CONFIG,mapOf("limit" to "0")),"telegram")
        return BotInfo("",config?.let(::configVersion),"","","",false,emptyList())
    }

    fun registerOptions() = registrationOptions(server,request(Endpoint.REGISTER_KEY))

    fun adminActions() = AdminGateway({ endpoint ->
        request(endpoint,if (endpoint == Endpoint.CONFIG) mapOf("limit" to "0") else emptyMap())
    },{ change,body ->
        JSONObject(transfer(change.endpoint,change.query(),body,update = AdminWrite(change)).toString(Charsets.UTF_8))
    },::saveSettings)

    private class PeopleWrite(val change: PeopleChange,val params: Map<String,String>) : Write {
        override val method = change.method
    }

    fun people() = PeopleGateway({ endpoint,params -> request(endpoint,params) }) { change,params,body ->
        JSONObject(transfer(change.endpoint,params,body,update = PeopleWrite(change,params)).toString(Charsets.UTF_8))
    }

    fun permissionOptions(admin:Boolean) = groupPermissions(UserGroup(0,"",admin,"allow",emptyList()),
        request(if (admin) Endpoint.ADMIN_LOCATIONS else Endpoint.USER_LOCATIONS,mapOf("limit" to "0")))

    private class TaskWrite(val change: TaskChange) : Write {
        override val method = change.action.method
    }

    fun tasks() = TaskGateway({ endpoint,params -> request(endpoint,params) }) { change,body ->
        JSONObject(transfer(change.action.endpoint,change.query,body,update = TaskWrite(change)).toString(Charsets.UTF_8))
    }

    private class ServerWrite(val change: ServerChange) : Write {
        override val method = change.action.method
    }

    fun serverKeys() = request(Endpoint.IDENTITIES,mapOf("limit" to "0")).objects("data")
        .associate { it.getLong("id") to it.field("name") }

    fun generateIdentity(): IdentityPair {
        val reply = request(Endpoint.GENERATE_KEY)
        val pair = reply.optJSONArray("data")?.optJSONObject(0) ?: reply.optJSONObject("data")
            ?: fail("SHM не вернул ключи")
        val privatePart = pair.optString("private_key","")
        val publicPart = pair.optString("public_key","")
        if (privatePart.isBlank() || publicPart.isBlank() || publicPart.contains("PRIVATE KEY",true))
            fail("Проверьте ответ генератора ключей")
        return IdentityPair(privatePart,publicPart)
    }

    fun servers() = ServerGateway({ endpoint,params -> request(endpoint,params) }) { change,body ->
        val raw = transfer(change.endpoint,change.query,body,update = ServerWrite(change)).toString(Charsets.UTF_8)
        serverReply(change.endpoint,raw)
    }

    private class CatalogWrite(val change: CatalogChange) : Write {
        override val method = change.action.method
    }

    fun catalogGroups() = request(Endpoint.SERVER_GROUPS,mapOf("limit" to "0")).objects("data")
        .map { ServerGroup(it.getInt("group_id"),it.field("name"),it.field("transport")) }

    fun catalog() = CatalogGateway({ endpoint,params -> request(endpoint,params) }) { change,body ->
        JSONObject(transfer(change.endpoint,change.query,body,update = CatalogWrite(change)).toString(Charsets.UTF_8))
    }

    private class RecordWrite(val change: RecordChange) : Write {
        override val method = change.method
    }

    fun templateNames() = request(Endpoint.TEMPLATES,mapOf("limit" to "0")).objects("data")
        .map { it.field("id") }.filter { it.isNotBlank() }.distinct().sorted()

    fun records() = RecordGateway({ endpoint,params -> request(endpoint,params) },::storage) { change,body ->
        val bytes = transfer(change.endpoint,change.query,body,update = RecordWrite(change))
        JSONObject(bytes.toString(Charsets.UTF_8))
    }

    private class LedgerWrite(val command: LedgerCommand) : Write {
        override val method = command.action.method
    }

    fun availablePlans(): List<PlanOption> = request(Endpoint.CATALOG,mapOf("limit" to "0"))
        .objects("data").filter { it.field("deleted").yesNo() != "Да" }.map { it.planOption() }

    fun ledger(): LedgerGateway = LedgerGateway({ endpoint,params -> request(endpoint,params) }) { command, body ->
        try {
            val reply = transfer(command.action.endpoint,command.query(),body,update = LedgerWrite(command))
            JSONObject(reply.toString(Charsets.UTF_8))
        } catch (e: ConnectionIssue) {
            throw e
        } catch (_: Exception) {
            fail("Нет подтверждения от SHM. Проверьте результат перед повтором.")
        }
    }

    private class ActionWrite(val command: ProfileCommand) : Write {
        override val method = command.action.method
    }

    fun cabinetAddress() = CabinetAddress.from(request(Endpoint.CLIENT_CONFIG))

    fun executeProfile(command: ProfileCommand): ProfileResult {
        val action = command.action
        val body = command.payload()
        val current = userRow(command.id) { endpoint, params -> request(endpoint,params) }
        command.validate(current)
        if (action == ProfileAction.CABINET && command.cabinet?.base != cabinetAddress().base)
            fail("Адрес кабинета изменился. Откройте подтверждение заново.")
        command.claim()
        try {
            val reply = transfer(action.endpoint,command.query(),body,update = ActionWrite(command))
            val confirmed = confirmProfileResult(command,JSONObject(reply.toString(Charsets.UTF_8)))
            if (action == ProfileAction.DELETE) {
                val rows = request(Endpoint.USERS, mapOf("filter" to JSONObject().put("user_id",command.id).toString(),
                    "limit" to "2")).optJSONArray("data")
                if (rows == null || rows.length() != 0) fail("Удаление не подтверждено. Проверьте список пользователей.")
            }
            return confirmed
        } catch (e: ConnectionIssue) {
            throw e
        } catch (_: Exception) {
            fail("Нет подтверждения от SHM. Проверьте результат перед повтором.")
        }
    }

    fun profileGroups(): Map<String,String> = request(Endpoint.GROUPS, mapOf("limit" to "0"))
        .objects("data").filter { it.field("gid").toLongOrNull() != null }
        .associate { it.field("gid") to joinInfo("#" + it.field("gid"), it.field("name")) }

    fun saveProfile(change: ProfileChange): ShmUser {
        val row = saveUserProfile(change, { id ->
            userRow(id) { endpoint, query -> request(endpoint,query) }
        }) { body ->
            val bytes = transfer(Endpoint.USERS, emptyMap(), body, update = UserWrite(change.edit.id))
            val response = JSONObject(bytes.toString(Charsets.UTF_8))
            if (response.optInt("status",200) >= 400 || !response.isNull("error") && response.optString("error").isNotBlank())
                fail("SHM отклонил изменение пользователя")
        }
        return ShmUser(row.requiredId("user_id"),row.string("full_name").ifBlank { row.string("login") },
            row.string("balance").toBigDecimalOrNull(),row.field("block").yesNo() == "Да")
    }

    private fun transfer(
        endpoint: Endpoint, query: Map<String, String>, body: JSONObject?,
        storage: ClientRecord.Storage? = null, consoleEnd: ((Boolean) -> Unit)? = null,
        update: Write? = null
    ): ByteArray {
        check(endpoint != Endpoint.TEMPLATE_SERVICE || update is TemplateWrite && update.change.action==TemplateAction.RUN_SERVICE)
        check(endpoint != Endpoint.PROVIDER_ORDER || update is CloudWrite && update.change.action==CloudAction.BUY)
        check((endpoint == Endpoint.LOGOUT) == (update === SessionExit))
        if (update is KeyWrite) {
            check(endpoint==Endpoint.CONFIG && storage==null && consoleEnd==null &&
                query==update.change.query && body===update.change.body)
        } else if (update === SessionExit) {
            check(query.isEmpty() && storage == null && consoleEnd == null && body?.length() == 0)
        } else if (update is CloudWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.endpoint && query == change.query)
            check(body === change.body && (body == null) == (update.method in listOf("GET","DELETE")))
        } else if (update === ClearTopology) {
            check(endpoint == Endpoint.TOPOLOGY_CLEAR && body?.length() == 0 && storage == null && query.isEmpty())
        } else if (update is TemplateWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.action.endpoint && query == change.query)
            check((body == null) == (change.action in setOf(TemplateAction.DELETE,TemplateAction.RUN_SERVICE)))
            if (change.action == TemplateAction.RUN) check(body?.getLong("user_id") == change.user)
        } else if (update is AdminWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.endpoint && query == change.query())
            check(change.action != AdminAction.ADD_BOT)
            check((body == null) == (update.method == "DELETE" || change.action in
                setOf(AdminAction.SETUP,AdminAction.PASSWORD_ON)))
        } else if (update is PeopleWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.endpoint && query == update.params)
            check((body == null) == change.delete)
            if (change.owner != null) check(if (change.delete) query["user_id"] == change.owner.toString()
                else body?.getLong("user_id") == change.owner)
        } else if (update is TaskWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.action.endpoint && query == change.query)
            check((body == null) == (change.action == TaskAction.DELETE))
            if (update.method == "POST") check(body?.getLong("id") == change.source?.target?.id)
            if (update.method == "PUT") {
                val settings = requireNotNull(body).getJSONObject("settings")
                check(if (change.everyone) !settings.has("user_id") else settings.getLong("user_id") == change.owner)
            }
        } else if (update is ServerWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.endpoint && query == change.query)
            check((body == null) == (change.action == ServerAction.DELETE))
            if (update.method == "POST") check(body?.getLong(change.kind.key) == change.source?.target?.id)
        } else if (update is CatalogWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.endpoint && query == change.query)
            check((body == null) == (update.method == "DELETE"))
            if (update.method == "POST") check(body?.getLong(change.kind.field) == change.source?.id)
        } else if (update is RecordWrite) {
            val change = update.change
            check(storage == null && consoleEnd == null && endpoint == change.endpoint && query == change.query)
            check((body == null) == (change.method == "DELETE"))
        } else if (update is LedgerWrite) {
            val cmd = update.command
            check(storage == null && consoleEnd == null && endpoint == cmd.action.endpoint && query == cmd.query())
            check(if (cmd.action == LedgerAction.DELETE) body == null && cmd.snapshot?.target?.kind == CardKind.SERVICE
                else body != null && body.requiredId("user_id") == cmd.owner)
        } else if (update is ActionWrite) {
            val cmd = update.command
            check(storage == null && consoleEnd == null && endpoint == cmd.action.endpoint && query == cmd.query())
            check(if (cmd.action == ProfileAction.DELETE) body == null && cmd.id > 1
                else body != null && body.requiredId("user_id") == cmd.id)
        } else if (update is UserWrite) {
            check(endpoint == Endpoint.USERS && query.isEmpty() && storage == null && consoleEnd == null)
            check(body != null && body.requiredId("user_id") == update.id && body.length() > 1)
            check(body.keys().asSequence().all { it in profileColumns || it == "user_id" || it == "settings" })
        } else if (update is ConfigWrite) {
            check(endpoint == Endpoint.CONFIG && body != null && query.isEmpty() && storage == null && consoleEnd == null)
            check((update.method == "POST" && update.key.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) ||
                (update.method == "PUT" && update.key.isEmpty()))
        } else check(endpoint == Endpoint.PASSKEY || (endpoint == Endpoint.LOGIN) == (body != null))
        check(storage == null || endpoint == Endpoint.STORAGE && body == null && query.isEmpty())
        check((endpoint == Endpoint.CONSOLE) == (consoleEnd != null))
        val address = when {
            update is TemplateWrite && update.change.action==TemplateAction.RUN_SERVICE ->
                serviceTemplateUrl(server,update.change)
            update is RecordWrite && update.method == "DELETE" -> server.newBuilder()
                .addPathSegments("shm/v1/" + endpoint.path).addPathSegment(update.change.key)
                .apply { for ((name,value) in query) addQueryParameter(name,value) }.build().toString()
            storage != null -> storageUrl(server, storage)
            update is ConfigWrite && update.key.isNotEmpty() -> endpointUrl(server, endpoint) + "/" + update.key
            else -> endpointUrl(server, endpoint, query)
        }
        val conn = URL(address).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            val exiting = endpoint == Endpoint.LOGOUT || endpoint == Endpoint.CURRENT_USER
            conn.connectTimeout = if (exiting) 3000 else 12_000
            conn.readTimeout = if (exiting) 4000 else 20_000
            conn.setRequestProperty("Accept", when {
                storage != null -> "application/octet-stream"
                consoleEnd != null -> "text/plain"
                else -> "application/json"
            })
            conn.setRequestProperty("User-Agent",hubAgent)
            conn.setRequestProperty("Cache-Control", "no-store")
            val cookie = if (update === SessionExit) sessionExitCookie(gateCookie,requireNotNull(session)) else gateCookie
            if (cookie.isNotBlank()) conn.setRequestProperty("Cookie",cookie)
            if (endpoint !in setOf(Endpoint.CHECK,Endpoint.COMPANY,Endpoint.LOGIN,Endpoint.PASSKEY,
                    Endpoint.PANEL_CONFIG,Endpoint.PANEL_VERSION)) {
                conn.setRequestProperty("session-id", session ?: throw ConnectionIssue.SignIn())
            }
            if (body != null) {
                val large = (update as? RecordWrite)?.change as? StorageChange
                val bytes = if (large?.largeJson==true) large.largePayload(body) else body.toString().toByteArray()
                try {
                    conn.requestMethod = update?.method ?: "POST"
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(bytes) }
                } finally { bytes.fill(0) }
            } else conn.requestMethod = update?.method ?: "GET"

            val status = conn.responseCode
            if (status==404 && endpoint==Endpoint.SUBSCRIPTION && update==null &&
                conn.contentType.orEmpty().contains("json",true))
                return JSONObject().put("absent",true).toString().toByteArray()
            if (update is CloudWrite && status in 400..599 && status!=401) {
                val reason = conn.errorStream?.bufferedReader()?.use { stream ->
                    val chars = CharArray(2048)
                    String(chars,0,stream.read(chars).coerceAtLeast(0))
                }.orEmpty()
                if ("insufficient money" in reason) fail("Недостаточно средств на балансе SHM Cloud")
                if ("IP" in reason && "prohibited" in reason) fail("Проверьте привязку IP в SHM Cloud")
                if ("code" in reason && "invalid" in reason.lowercase()) fail("Неверный код подтверждения")
                if (status==429) fail("Слишком много попыток. Попробуйте позже.")
                fail("SHM не подтвердил действие (HTTP $status). Проверьте состояние перед повтором.")
            }
            if (status==413 && update is RecordWrite && update.change is StorageChange)
                fail("Сервер отклонил размер документа (HTTP 413). Вернитесь к редактированию.")
            if (update is AdminWrite && status in 400..599) {
                if (status == 401) throw ConnectionIssue.SignIn()
                if (status == 403) fail("Нет прав на это действие")
                if (update.change.action == AdminAction.SET_HOOK) fail("Проверьте вебхук. Прежний мог быть удален.")
                fail("SHM не подтвердил действие (HTTP $status). Обновите раздел.")
            }
            if ((update === ClearTopology || update is RecordWrite || update is CatalogWrite || update is ServerWrite || update is TaskWrite || update is PeopleWrite || update is TemplateWrite) && status in 400..599 && status != 401) {
                if (status == 403) fail("Нет прав на это действие.")
                fail("SHM не подтвердил операцию (HTTP $status). Обновите список перед повтором.")
            }
            if (update is LedgerWrite && status in 400..599 && status != 401) {
                if (status == 403) fail("Нет прав на это действие.")
                val reason = conn.errorStream?.bufferedReader()?.use { reader ->
                    val buffer = CharArray(2048)
                    String(buffer,0,reader.read(buffer).coerceAtLeast(0))
                }.orEmpty()
                if ("from the past" in reason) fail("Списание за прошлый период нельзя изменить.")
                if ("Not enough money" in reason) fail("Недостаточно средств.")
                if ("Can't delete service" in reason) fail("Удалить можно только заблокированную или неоплаченную услугу.")
                fail("SHM не подтвердил операцию (HTTP $status). Проверьте карточку.")
            }
            if (update is ActionWrite && status in 400..599 && status != 401) {
                if (status == 403) fail("Недостаточно прав для этой операции.")
                if (update.command.action == ProfileAction.DELETE && status == 400) {
                    val reason = conn.errorStream?.bufferedReader()?.use { reader ->
                        val buffer = CharArray(2048)
                        String(buffer, 0, reader.read(buffer).coerceAtLeast(0))
                    }.orEmpty()
                    when {
                        "delete admin" in reason -> fail("Нельзя удалить администратора.")
                        "non-zero balance" in reason -> fail("Для обычного удаления нужен нулевой баланс.")
                        "user with services" in reason -> fail("У пользователя есть услуги. Обычное удаление недоступно.")
                    }
                }
                fail("SHM не подтвердил операцию (HTTP $status). Проверьте результат перед повтором.")
            }
            if (update is UserWrite && status == 403) fail("Нет прав на изменение пользователя")
            if (update != null && status == 403) fail("Нет прав на изменение настроек")
            if (update != null && status == 401) throw ConnectionIssue.SignIn()
            if (endpoint == Endpoint.PASSKEY && status in listOf(400, 401, 403)) {
                fail("SHM отклонил вход по ключу доступа.")
            }
            when (status) {
                in 300..399 -> {
                    val destination = conn.getHeaderField("Location").orEmpty()
                    verifiedRedirect(server, destination)?.let { throw ConnectionIssue.Gate(it) }
                    fail("Неизвестный адрес перенаправления. Запрос остановлен.")
                }
                401 -> if (body != null) fail("SHM отклонил вход. Проверьте логин и пароль.")
                    else throw ConnectionIssue.SignIn()
                403 -> fail(if (body != null) "SHM не разрешил вход по паролю." else "Недостаточно прав в SHM.")
                429 -> fail("Слишком много попыток. Повторите позже.")
                !in 200..299 -> fail("Сервер вернул HTTP $status")
            }
            if (conn.contentType.orEmpty().contains("text/html", true)) fail("Вместо ответа SHM получена веб-страница.")
            if (storage != null && !conn.contentType.orEmpty().startsWith("application/octet-stream", true))
                fail("SHM не вернул файл хранилища")
            if (consoleEnd != null) {
                if (!conn.contentType.orEmpty().startsWith("text/plain", true)) fail("SHM не вернул журнал")
                consoleEnd(conn.getHeaderField("x-console-eof") != "0")
            }
            val limit = if (storage == null) 4_194_304 else maxStorageBytes
            return conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val block = ByteArray(8192)
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    if (out.size() + n > limit) fail("Ответ SHM слишком большой")
                    out.write(block, 0, n)
                }
                out.toByteArray()
            }
        } finally { conn.disconnect() }
    }

    fun source(ref: SourceRef) = fetchSource(ref) { endpoint, params -> request(endpoint, params) }

    fun childPlans(id: Long): List<ReadRow> {
        require(id > 0)
        return catalogChildren(id, request(Endpoint.CATALOG_CHILDREN, mapOf("service_id" to id.toString())))
    }

    fun configuration(tab: SettingsTab): List<SettingsBlock> {
        val response = request(Endpoint.CONFIG, mapOf("limit" to "0"))
        return settingsBlocks(tab, response) { endpoint, query -> request(endpoint, query) }
    }

    fun accessGroup(id: Long): AccessGroup = loadAccessGroup(id) { endpoint, query -> request(endpoint, query) }

    fun task(target: TaskTarget): TaskDetails {
        val section = target.kind.section
        val params = ReadQuery(section, "id", target.id.toString()).parameters()
        return taskDetails(target, request(section.endpoint, params))
    }

    fun logChunk(pipeline: Long, offset: Int): LogChunk {
        require(pipeline > 0 && offset > 0)
        var finished = true
        val bytes = transfer(Endpoint.CONSOLE, mapOf("id" to pipeline.toString(), "offset" to offset.toString()),
            null, consoleEnd = { finished = it })
        return LogChunk(bytes, finished)
    }

    fun serverDetails(target: ServerTarget) = loadServerDetails(target) { endpoint, params -> request(endpoint, params) }

    fun billingCard(target: BillingTarget) = loadBillingCard(target) { endpoint, params -> request(endpoint, params) }

    fun profile(id: Long) = loadUserProfile(id) { endpoint, params -> request(endpoint, params) }

    suspend fun table(source:TableSource,options:GridOptions,active:()->Boolean = { true }) =
        gridPage(source,options) { endpoint,params ->
            if (!active()) throw kotlinx.coroutines.CancellationException()
            request(endpoint,params)
        }

    fun browse(query: ReadQuery,refreshAnalytics:Boolean=false): ReadResult {
        require(!refreshAnalytics || query.section==ReadSection.ANALYTICS)
        val params = if (refreshAnalytics) query.parameters()+("no_cache" to "1") else query.parameters()
        val response = request(query.section.endpoint,params)
        val groups = if (query.section == ReadSection.EVENTS || query.section == ReadSection.SERVERS) try {
            request(Endpoint.SERVER_GROUPS, mapOf("limit" to "0")).objects("data").associateBy { it.field("group_id") }
        } catch (_: ConnectionIssue.Failure) { emptyMap() } else emptyMap()
        val result = readResponse(query, response, groups)
        if (query.section == ReadSection.TEMPLATES) {
            val starred = try { templates().favorites().toSet() } catch (_:ConnectionIssue.Failure) { null }
            return result.copy(favorites = starred)
        }
        if (query.section != ReadSection.JOBS || query.subject != null || query.value.isNotBlank()) return result
        val counts = try {
            statusCounts(request(Endpoint.JOB_STATUSES))
        } catch (_: ConnectionIssue.Failure) { emptyMap() }
        return result.copy(counts = counts)
    }

    fun showsSwagger():Boolean = try {
        swaggerEnabled(transfer(Endpoint.PANEL_CONFIG,emptyMap(),null).toString(Charsets.UTF_8))
    } catch (_:Exception) { false }

    fun reference(admin:Boolean):ApiReference? {
        if (!showsSwagger()) return null
        return parseReference(request(if (admin) Endpoint.ADMIN_DOCS else Endpoint.CLIENT_DOCS))
    }

    fun panelInfo():PanelInfo {
        val ui = runCatching { VersionInfo.parse(request(Endpoint.PANEL_VERSION)) }.getOrNull()
        val backend = runCatching { VersionInfo.parse(request(Endpoint.SYSTEM_VERSION)) }.getOrNull()
        val status = runCatching {
            val user=cloud().user()
            val sub=user.optJSONObject("sub")
            when {
                user.field("login").isBlank() -> "Нет подключения"
                sub==null -> "Нет подписки"
                else -> joinInfo(sub.field("status").statusTitle(),sub.field("expire"))
            }
        }.getOrDefault("Нет данных")
        return PanelInfo(ui,backend,status)
    }

    fun checkGate(): PanelLogin {
        val result = request(Endpoint.CHECK)
        val methods = result.optJSONArray("data")?.optJSONObject(0) ?: result.optJSONObject("data")
        if (methods?.has("auth") != true && methods?.has("oauth2") != true && methods?.has("passkey") != true)
            fail("Не удалось подтвердить адрес SHM")
        val company = try { request(Endpoint.COMPANY).firstData() }
        catch (e:ConnectionIssue.Gate) { throw e }
        catch (_:Exception) { null }
        return panelLogin(requireNotNull(methods),company)
    }

    fun options() = passkeyOptions(server, request(Endpoint.PASSKEY))

    fun authenticateKey(proof: String): LoginResult.Session {
        val reply = request(Endpoint.PASSKEY, body = passkeyBody(proof))
        return sessionResult(reply.optJSONArray("data")?.optJSONObject(0) ?: reply.optJSONObject("data") ?: reply)
    }

    fun login(login: String, password: String, otp: String): LoginResult {
        val body = JSONObject().put("login", login).put("password", password)
        if (otp.isNotBlank()) body.put("otp_token", otp)
        val reply = request(Endpoint.LOGIN, body = body)
        if (reply.string("otp_required") in setOf("1", "true")) return LoginResult.Otp
        if (reply.string("msg") == "INVALID_OTP_TOKEN") fail("Неверный код двухфакторной аутентификации")
        if (reply.string("email_validation_required") in setOf("1", "true")) fail("SHM требует подтверждения email")
        return sessionResult(reply)
    }

    private fun sessionResult(reply: JSONObject): LoginResult.Session {
        val id = reply.string("id")
        if (id.isBlank() || id.any { it.code !in 33..126 }) fail("SHM не выдал сессию")
        return LoginResult.Session(id)
    }

    private fun <T> batch(reply: JSONObject, parse: (JSONObject) -> T): Batch<T> {
        val array = reply.optJSONArray("data") ?: fail("Нет списка в ответе SHM")
        val rows = List(array.length()) { parse(array.getJSONObject(it)) }
        return Batch(rows, reply.optInt("items", rows.size))
    }

    fun users(search: String = "", offset: Int = 0): Batch<ShmUser> =
        profilePage(search, offset) { endpoint, query ->
            batch(request(endpoint, query)) { row ->
                ShmUser(row.requiredId("user_id"), row.string("full_name").ifBlank { row.string("login") },
                    row.string("balance").toBigDecimalOrNull(), row.string("block") in setOf("1", "true"))
            }
        }

    fun payments(search: String = "", byUser: Boolean = true, offset: Int = 0): Batch<ShmPayment> {
        val query = mutableMapOf("limit" to pageSize.toString(), "offset" to offset.toString(),
            "sort_field" to "id", "sort_direction" to "desc")
        if (search.isNotBlank()) query["filter"] = paymentFilter(search, byUser)
        return batch(request(Endpoint.PAYMENTS, query)) { it.payment() }
    }

    fun overview(count: Int): Overview {
        val stats = request(Endpoint.STATUSES).getJSONArray("data").getJSONObject(0)
        val statuses = stats.getJSONObject("statuses")
        val today = LocalDate.now(ZoneId.of("Europe/Moscow"))
        val range = mapOf("field" to "date", "start" to today.minusDays(6).toString(),
            "stop" to today.toString(), "limit" to "0")
        val payments = batch(request(Endpoint.PAYMENTS, range)) { it.payment() }
        if (payments.total > payments.rows.size) fail("Неполная выборка платежей за неделю")
        return Overview(count, stats.getInt("total"),
            statuses.keys().asSequence().filterNot { it == "REMOVED" }.associateWith { statuses.getInt(it) },
            dailyTotals(payments.rows, today))
    }
}

package dev.pinkerton.shmhub

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

internal enum class AdminAction(val title:String,val endpoint:Endpoint,val method:String) {
    SETUP("Настроить OTP",Endpoint.OTP_SETUP,"POST"),
    ENABLE("Включить OTP",Endpoint.OTP_STATUS,"PUT"),
    DISABLE("Отключить OTP",Endpoint.OTP_STATUS,"DELETE"),
    REGISTER("Добавить Passkey",Endpoint.REGISTER_KEY,"POST"),
    RENAME("Переименовать",Endpoint.PASSKEYS,"POST"),
    REMOVE("Удалить Passkey",Endpoint.PASSKEYS,"DELETE"),
    PASSWORD_ON("Включить вход по паролю",Endpoint.PASSWORD_STATUS,"POST"),
    PASSWORD_OFF("Отключить вход по паролю",Endpoint.PASSWORD_STATUS,"DELETE"),
    ADD_BOT("Новый Telegram бот",Endpoint.CONFIG,"PUT"),
    REMOVE_BOT("Удалить бота",Endpoint.BOT_CONFIG,"DELETE"),
    SEND("Тестовое сообщение",Endpoint.BOT_SEND,"POST"),
    UPDATES("Получить обновления",Endpoint.BOT_UPDATES,"POST"),
    SET_HOOK("Установить вебхук",Endpoint.BOT_SET,"POST"),
    DROP_HOOK("Удалить вебхук",Endpoint.BOT_DROP,"POST")
}

internal val defaultUpdates = listOf("message","inline_query","callback_query","pre_checkout_query","my_chat_member")
internal val updateTypes = defaultUpdates + listOf("edited_message","channel_post","edited_channel_post",
    "business_connection","business_message","edited_business_message","deleted_business_messages",
    "message_reaction","message_reaction_count","chosen_inline_result","shipping_query","poll","poll_answer",
    "chat_member","chat_join_request","chat_boost","removed_chat_boost","purchased_paid_media")

internal fun webhookSecret():String {
    val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    val rng = SecureRandom()
    return buildString { repeat(50) { append(chars[rng.nextInt(chars.length)]) } }
}

internal class AdminKey(val id:String,val name:String)
internal class AccessState(val otp:Boolean?,val passwordDisabled:Boolean?,val keys:List<AdminKey>?) {
    fun checkAction(action:AdminAction,id:String) {
        val allowed = when (action) {
            AdminAction.SETUP,AdminAction.ENABLE -> otp == false && passwordDisabled == false
            AdminAction.DISABLE -> otp == true
            AdminAction.PASSWORD_ON -> passwordDisabled == true
            AdminAction.PASSWORD_OFF -> passwordDisabled == false && !keys.isNullOrEmpty()
            AdminAction.RENAME -> keys?.any { it.id == id } == true
            AdminAction.REMOVE -> keys?.any { it.id == id } == true && (passwordDisabled == false || keys.size > 1)
            AdminAction.REGISTER -> keys != null
            else -> false
        }
        require(allowed) {
            if (action == AdminAction.REMOVE) "Проверьте ключ. Перед удалением последнего Passkey включите вход по паролю."
            else "Проверьте способы входа и обновите раздел"
        }
    }
}

internal fun JSONObject.firstData() = optJSONArray("data")?.optJSONObject(0) ?: optJSONObject("data")
internal fun accessState(otp:JSONObject?,keys:JSONObject?,password:JSONObject?):AccessState {
    fun flag(obj:JSONObject?,key:String) = when (obj?.field(key)?.yesNo()) {
        "Да" -> true
        "Нет" -> false
        else -> null
    }
    return AccessState(flag(otp,"enabled"),flag(password,"password_auth_disabled"),
        keys?.optJSONArray("credentials")?.objects()?.mapNotNull { item ->
            item.field("id").takeIf { it.isNotBlank() }?.let { AdminKey(it,item.field("name")) }
        })
}

internal class BotInfo(val name:String,val version:String?,val url:String,val template:String,
                       val chat:String,val installed:Boolean,val updates:List<String>)
internal class OtpSetup(val uri:String,val secret:String,val codes:List<String>)

internal class AdminChange(
    val action:AdminAction, val key:AdminKey? = null, val bot:BotInfo? = null,
    val name:String = "", private val code:String = "", val url:String = "",
    val updates:List<String> = emptyList(), private val values:Map<String,String> = emptyMap()
) : ReviewedChange {
    val endpoint = action.endpoint
    val id = key?.id.orEmpty()
    val profile = bot?.name ?: name
    private val sent = AtomicBoolean()
    var setup:OtpSetup? = null
    var result:String? = null
    override val summary = linkedMapOf("Действие" to action.title)
    init {
        if (key != null) summary["Passkey"] = key.name
        if (bot != null || action == AdminAction.ADD_BOT) {
            require(profile.matches(Regex("[a-zA-Z0-9_-]{1,128}")) &&
                profile !in setOf("webhook_url","xtr_exchange_rate","__proto__","constructor","prototype")) {
                "Проверьте имя профиля"
            }
            summary["Профиль"] = profile
        }
        when (action) {
            AdminAction.SETUP -> summary["OTP"] = "SHM создаст новый секрет и резервные коды. Прежняя незавершенная настройка станет недействительной."
            AdminAction.ENABLE,AdminAction.DISABLE -> require(code.matches(Regex(if (action == AdminAction.ENABLE) "[0-9]{6}" else "[0-9]{6}|[0-9]{8}"))) { "Проверьте код OTP" }
            AdminAction.REGISTER,AdminAction.RENAME -> {
                require(name.isNotBlank() && name.length <= 128) { "Введите имя Passkey до 128 символов" }
                summary["Имя"] = name
            }
            AdminAction.PASSWORD_OFF -> summary["Последствие"] = "Останется только вход через Passkey. SHM отключит OTP. Убедитесь, что у вас есть рабочий ключ."
            AdminAction.ADD_BOT -> {
                require(values["token"].orEmpty().matches(Regex("[0-9]+:[A-Za-z0-9_-]+"))) { "Проверьте токен бота" }
                require(values["secret"].orEmpty().matches(Regex("[a-zA-Z0-9_-]{1,128}"))) { "Проверьте секрет вебхука" }
                summary["Шаблон"] = values["template_id"].orEmpty().ifBlank { "Нет" }
                summary["chat_id"] = values["chat_id"].orEmpty().ifBlank { "Нет" }
            }
            AdminAction.SEND -> {
                require(!bot?.chat.isNullOrBlank()) { "Укажите chat_id в настройках бота" }
                summary["Получатель"] = requireNotNull(bot).chat
                summary["Сообщение"] = testText
            }
            AdminAction.SET_HOOK -> {
                val parsed = url.toHttpUrlOrNull()
                require(parsed != null && parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty() &&
                    parsed.query == null && parsed.fragment == null) { "Проверьте URL вебхука (HTTPS)" }
                require(!bot?.template.isNullOrBlank()) { "Сохраните шаблон в настройках бота" }
                summary["URL вебхука"] = url
                summary["Шаблон"] = requireNotNull(bot).template
                summary["Типы обновлений"] = updates.joinToString().ifBlank { "Пустой список" }
                summary["Последствие"] = "Сначала SHM удалит прежний вебхук. При ошибке бот может перестать получать обновления."
            }
            AdminAction.REMOVE_BOT -> summary["Последствие"] = "Удаляется профиль SHM. Вебхук в Telegram удаляется отдельно."
            else -> Unit
        }
    }
    private val testText get() = "🤖 Тестовое сообщение от SHM Admin\n\nЕсли вы получили это сообщение, значит настройка работает."
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    fun query() = when (action) {
        AdminAction.DISABLE -> mapOf("token" to code)
        AdminAction.REMOVE -> mapOf("credential_id" to id)
        AdminAction.REMOVE_BOT -> mapOf("value" to profile)
        else -> emptyMap()
    }
    fun newBot() = JSONObject().apply {
        for (field in listOf("token","secret","template_id","chat_id","description"))
            values[field]?.takeIf { it.isNotBlank() }?.let { put(field,it) }
        put("webhook_set",false)
    }
    fun body(current:JSONObject?,registration:JSONObject?):JSONObject? = when (action) {
        AdminAction.ENABLE -> JSONObject().put("token",code)
        AdminAction.RENAME -> JSONObject().put("credential_id",id).put("name",name)
        AdminAction.REGISTER -> requireNotNull(registration)
        AdminAction.SEND,AdminAction.UPDATES,AdminAction.SET_HOOK,AdminAction.DROP_HOOK -> {
            val item = requireNotNull(current).getJSONObject(profile)
            val token = item.optString("token","")
            if (token.isBlank()) throw ConnectionIssue.Failure("В профиле нет токена")
            JSONObject().put("token",token).apply {
                if (action == AdminAction.SEND) put("chat_id",item.field("chat_id")).put("text",testText)
                if (action == AdminAction.SET_HOOK) {
                    val secret = item.optString("secret","")
                    if (secret.isBlank()) throw ConnectionIssue.Failure("Сначала сохраните секрет вебхука")
                    put("secret",secret).put("url",url).put("template_id",item.field("template_id"))
                        .put("tg_profile",profile).put("allowed_updates",JSONArray(updates))
                }
            }
        }
        else -> null
    }
}

internal class AdminGateway(
    private val fetch:(Endpoint)->JSONObject,
    private val write:(AdminChange,JSONObject?)->JSONObject,
    private val save:(ConfigChange)->Unit
) {
    private fun state() = accessState(fetch(Endpoint.OTP_STATUS).firstData(),fetch(Endpoint.PASSKEYS).firstData(),
        fetch(Endpoint.PASSWORD_STATUS).firstData())
    private fun config() = currentConfig(fetch(Endpoint.CONFIG),"telegram")
    fun apply(change:AdminChange,registration:JSONObject? = null):String {
        change.claim()
        val action = change.action
        val profile = change.profile
        val bot = change.bot
        val current = if (bot != null || action == AdminAction.ADD_BOT) {
            val value = config()
            if (value?.let(::configVersion) != bot?.version)
                throw ConnectionIssue.Failure("Настройки ботов изменились. Обновите раздел.")
            if (action == AdminAction.ADD_BOT) {
                if (value?.has(profile) == true) throw ConnectionIssue.Failure("Такой профиль уже существует")
                save(ConfigChange(ConfigEdit("telegram",profile,bot?.version,emptyList()),
                    JSONObject().put(profile,change.newBot()),listOf(profile)))
                return "Профиль создан"
            }
            if (value?.optJSONObject(profile) == null) throw ConnectionIssue.Failure("Профиль не найден")
            value
        } else {
            try { state().checkAction(action,change.id) }
            catch (e:IllegalArgumentException) { throw ConnectionIssue.Failure(e.message.orEmpty()) }
            null
        }
        val payload = change.body(current,registration)
        try {
            val reply = write(change,payload)
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error"))
            val data = reply.firstData()
            if (action == AdminAction.REMOVE_BOT) {
                check(config()?.has(profile) != true)
                return "Профиль удален"
            }
            if (bot != null) {
                val telegram = if (reply.has("ok")) reply else requireNotNull(data)
                if (!telegram.optBoolean("ok")) throw ConnectionIssue.Failure(
                    if (action == AdminAction.SET_HOOK) "Ошибка установки. Проверьте вебхук, прежний мог быть удален."
                    else "Telegram отклонил запрос. Проверьте настройки бота.")
                when (action) {
                    AdminAction.UPDATES -> {
                        change.result = (protect(telegram) as JSONObject).toString(2)
                        return "Результат getUpdates"
                    }
                    AdminAction.SEND -> return "Тестовое сообщение отправлено"
                    AdminAction.SET_HOOK,AdminAction.DROP_HOOK -> {
                        val setting = action == AdminAction.SET_HOOK
                        check(telegram.optBoolean("result"))
                        val item = JSONObject(requireNotNull(current).getJSONObject(profile).toString()).put("webhook_set",setting)
                        val patch = JSONObject().put(profile,item)
                        if (setting) {
                            item.put("allowed_updates",JSONArray(change.updates))
                            patch.put("webhook_url",change.url)
                        }
                        try { save(ConfigChange(ConfigEdit("telegram",profile,bot.version,emptyList()),patch,listOf(profile))) }
                        catch (_:Exception) {
                            throw ConnectionIssue.Failure("Telegram изменил вебхук, но сохранение в SHM не подтверждено. Проверьте профиль.")
                        }
                        return if (setting) "Вебхук установлен" else "Вебхук удален"
                    }
                    else -> error("Неизвестная операция")
                }
            }
            if (action == AdminAction.SETUP) {
                val setup = requireNotNull(data)
                val uri = setup.getString("qr_url")
                val codes = setup.getJSONArray("backup_codes")
                check(uri.startsWith("otpauth://totp/") && codes.length() > 0)
                change.setup = OtpSetup(uri,setup.getString("secret"),(0 until codes.length()).map { codes.getString(it) })
                return "Настройка OTP"
            }
            check(data?.field("success")?.yesNo() == "Да")
            val after = state()
            return when (action) {
                AdminAction.ENABLE -> { check(after.otp == true); "OTP включен" }
                AdminAction.DISABLE -> { check(after.otp == false); "OTP отключен" }
                AdminAction.PASSWORD_ON -> { check(after.passwordDisabled == false); "Вход по паролю включен" }
                AdminAction.PASSWORD_OFF -> { check(after.passwordDisabled == true && after.otp == false); "Вход только через Passkey" }
                AdminAction.REMOVE -> { check(after.keys?.none { it.id == change.id } == true); "Passkey удален" }
                AdminAction.RENAME -> {
                    check(after.keys?.any { it.id == change.id && it.name == change.name } == true)
                    "Passkey переименован"
                }
                AdminAction.REGISTER -> {
                    check(after.keys?.any { it.id == payload?.optString("credential_id") } == true)
                    "Passkey зарегистрирован"
                }
                else -> error("Неизвестная операция")
            }
        } catch (e:ConnectionIssue) { throw e }
        catch (_:Exception) { throw ConnectionIssue.Failure("Нет подтверждения от SHM. Проверьте состояние перед повтором.") }
    }
}

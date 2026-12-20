package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject

internal enum class SettingsTab(val title: String) {
    GENERAL("Основные"), BRAND("Брендинг"), BOTS("Telegram боты"), SECURITY("Безопасность"),
    AUTH("Авторизация"), PAYMENTS("Платежные системы"), SERVER("Сервер"), ALL("Все настройки")
}

internal class Setting(val label: String, val value: String, val template: Boolean = false, val route: String? = null)
internal class SettingsBlock(val title: String, val items: List<Setting>, val json: String? = null,
    val editors: List<ConfigEdit> = emptyList(),val access:AccessState? = null,val bot:BotInfo? = null,
    val keyVersion:String? = null)

private fun JSONObject.str(key: String, fallback: String = "") =
    if (isNull(key)) fallback else optString(key).ifBlank { fallback }

private fun JSONObject.flag(key: String, default: Boolean = false): String =
    str(key, default.toString()).yesNo().ifBlank { "Нет данных" }

private fun JSONObject.present(key: String) = if (str(key).isBlank()) "Не задан" else "Задан"

private fun safeUrl(raw: String): String {
    val clean = raw.substringBefore('?').substringBefore('#')
    if (clean.isBlank()) return ""
    if (!clean.startsWith("https://", true) && !clean.startsWith("http://", true)) return "Скрыто"
    val scheme = clean.substringBefore("://")
    val rest = clean.substringAfter("://")
    val host = rest.substringBefore('/').substringAfterLast('@')
    val path = rest.substringAfter('/', "")
    return "$scheme://$host" + if (path.isBlank()) "" else "/" + safePath(path)
}

internal fun days(value: String) = when (value) {
    "0" -> "Никогда"
    "1" -> "1 день"
    "3" -> "3 дня"
    "30" -> "1 месяц"
    "90" -> "3 месяца"
    "180" -> "6 месяцев"
    "365", "366" -> "1 год"
    "1095", "1096" -> "3 года"
    else -> "$value дн."
}

internal fun settingsBlocks(
    tab: SettingsTab, reply: JSONObject, get: (Endpoint, Map<String, String>) -> JSONObject
): List<SettingsBlock> {
    val entries = reply.optJSONArray("data")?.objects() ?: throw ConnectionIssue.Failure("SHM не вернул конфигурацию")
    val values = entries.associateBy { it.field("key") }
    fun config(key: String) = values[key]?.parsedSettings("value") ?: JSONObject()
    val api = config("api")
    val url = safeUrl(api.str("url"))
    val blocks = mutableListOf<SettingsBlock>()
    var access:AccessState? = null
    val profiles = mutableMapOf<String,BotInfo>()
    var mailGroups = emptyMap<String,String>()
    fun block(name: String, vararg fields: Pair<String, String>) {
        blocks += SettingsBlock(name, fields.map { Setting(it.first, it.second) })
    }
    when (tab) {
        SettingsTab.GENERAL -> {
            val cli = config("cli")
            block("URL", "для приёма платежей и работы ботов" to url,
                "для личного кабинета" to safeUrl(cli.str("url")),
                "Использовать URL для сброса пароля по токену из письма" to cli.flag("use_for_reset_password"))
            val mail = config("mail")
            val gid = mail.str("server_gid","2").toLongOrNull()?.takeIf { it > 0 }
            val groups = try {
                get(Endpoint.SERVER_GROUPS,mapOf("limit" to "0")).objects("data")
            } catch (_: ConnectionIssue.Failure) { emptyList() }
            val group = groups.find { it.field("group_id") == gid?.toString() }
            mailGroups = groups.filter { it.field("group_id").toLongOrNull() != null }
                .associate { it.field("group_id") to groupLabel(it.field("group_id"), it) }
            val email = mutableListOf(Setting("Группа серверов для отправки почты (server_gid)",
                groupLabel(gid?.toString().orEmpty(),group), route = gid?.let { "server-group:$it" }),
                Setting("Email отправителя",mail.str("from")))
            for ((key, name, variable) in listOf(
                Triple("reset_password","сброса пароля","link"),
                Triple("email_verify","верификации email","code"),
                Triple("email_verify_link","подтверждения email по ссылке","link")
            )) {
                val letter = mail.child(key)
                val message = letter.str("message")
                email += Setting("Тема письма $name", letter.str("subject"))
                email += Setting("Текст письма $name", message)
                if (message.isNotBlank() && !Regex("""\{\{\s*$variable\s*\}\}""").containsMatchIn(message))
                    email += Setting("Проверка переменных", "В тексте нет {{ $variable }}")
            }
            blocks += SettingsBlock("Почта",email)
            val billing = config("billing")
            val mode = when (val value = billing.str("payment_mode","auto")) {
                "auto" -> "Автоматически с баланса"
                "invoice" -> "Через выставление счета"
                else -> value
            }
            block("Биллинг","Тип расчета услуги" to billing.str("type","Simpler"),
                "Валюта биллинга" to billing.str("currency","RUB"), "Режим списания средств клиента" to mode,
                "Процент партнерского начисления" to billing.child("partner").str("income_percent","0"))
            val auto = billing.child("auto_payments")
            val withdraw = auto.child("withdraw")
            val period = withdraw.str("period","1d")
            val frequency = mapOf("1d" to "Раз в день", "3d" to "Раз в 3 дня", "7d" to "Раз в неделю",
                "1m" to "Раз в месяц","1y" to "Раз в год")[period] ?: period
            block("Автоплатежи", "Включить автоплатежи" to auto.flag("enabled"),
                "Не списывать чаще чем" to frequency, "Максимальная сумма автоплатежа" to
                    withdraw.str("max_amount","Без ограничения"))
            val cleanup = billing.child("cleanup")
            val services = cleanup.child("USObject")
            block("Хранение данных",
                "Удалять новые неоплаченные услуги через" to days(services.str("wait_for_pay","10")),
                "Удалять заблокированные услуги через" to days(services.str("block","10")),
                "Удалять данные из Архива задач через" to days(cleanup.str("SpoolHistory","30")),
                "Удалять логи API через" to days(cleanup.str("ApiLogs","30")),
                "Удалять данные статистики через" to days(cleanup.str("Statistics","366")))
        }
        SettingsTab.BRAND -> {
            val company = config("company")
            block("Брендинг", "Название компании" to company.str("name"), "URL логотипа" to safeUrl(company.str("logoUrl")))
        }
        SettingsTab.SERVER -> {
            val cache = config("_shm").child("cache")
            block("Кеширование", "Кеширование конфигурации" to cache.flag("config"),
                "Кеширование шаблонов" to cache.flag("template"), "Кеширование каталога услуг" to cache.flag("service"))
        }
        SettingsTab.SECURITY -> {
            fun status(endpoint: Endpoint): JSONObject? = try {
                val response = get(endpoint, emptyMap())
                response.optJSONArray("data")?.optJSONObject(0) ?: response.optJSONObject("data")
            } catch (_: ConnectionIssue.Failure) { null }
            val otp = status(Endpoint.OTP_STATUS)
            val keys = status(Endpoint.PASSKEYS)
            val password = status(Endpoint.PASSWORD_STATUS)
            access = accessState(otp,keys,password)
            fun state(value: String?, inverse: Boolean = false) = when (value?.yesNo()) {
                "Да" -> if (inverse) "Выключен" else "Включен"
                "Нет" -> if (inverse) "Включен" else "Выключен"
                else -> "Нет данных"
            }
            block("Двухфакторная аутентификация (OTP)", "OTP" to state(otp?.field("enabled")))
            val credentials = keys?.objects("credentials").orEmpty().mapIndexed { index, credential ->
                Setting(credential.str("name","Passkey ${index + 1}"),credential.str("created_at"))
            }
            blocks += SettingsBlock("Зарегистрированные Passkey",listOf(
                Setting("Passkey",state(keys?.field("enabled")))) + credentials)
            block("Режим только Passkey", "Вход по паролю" to state(password?.field("password_auth_disabled"),true))
            block("Настройки API",
                "Разрешена регистрация пользователей через API" to api.flag("allow_user_register",true),
                "Требовать капчу при регистрации" to api.flag("allow_user_register_captcha"),
                "Секретный ключ капчи (captcha_secret)" to api.present("captcha_secret"),
                "Требовать email" to api.flag("allow_user_register_email"),
                "Способ валидации email" to if (api.str("register_email_validation") == "link") "Валидация через ССЫЛКУ" else "Валидация через КОД",
                "Разрешена аутентификация пользователей через API" to api.flag("allow_user_auth",true))
        }
        SettingsTab.AUTH -> {
            val passkey = config("passkey")
            block("Вход через Passkey", "Включен" to passkey.flag("enabled"), "Домен Passkey (RP ID)" to passkey.str("rp_id"))
            val oauth = config("oauth2")
            val names = mapOf("google" to "Google","github" to "GitHub","keycloak" to "Keycloak")
            for (provider in (names.keys + oauth.keys().asSequence().toList()).distinct()) {
                if (provider !in names && oauth.optJSONObject(provider) == null) continue
                val item = oauth.child(provider)
                val isRealm = provider == "keycloak"
                val fields = item.optJSONArray("fields") ?: JSONArray()
                val choices = (listOf("email") + (0 until fields.length()).map { fields.optString(it) }).distinct()
                val info = mutableListOf(Setting("Включен",item.flag("enabled")),
                    Setting("Только для администраторов",item.flag("only_admin",isRealm)),
                    Setting("client_id",item.str("client_id")), Setting("client_secret",item.present("client_secret")),
                    Setting("Callback URL",if (url.startsWith("http")) "${url.trimEnd('/')}/shm/v1/oauth2/callback/$provider" else ""),
                    Setting("Запрашиваемые данные у провайдера",choices.joinToString(", ")))
                if (isRealm) {
                    info += Setting("issuer (URL realm)",safeUrl(item.str("issuer")))
                    info += Setting("Привязывать существующего",item.flag("auto_link",true))
                    info += Setting("Только существующие",item.flag("no_register",true))
                }
                blocks += SettingsBlock(names[provider] ?: provider,info)
            }
        }
        SettingsTab.BOTS -> {
            val telegram = config("telegram")
            val version = configVersion(telegram)
            for (name in telegram.keys()) {
                if (name == "webhook_url" || name == "xtr_exchange_rate") continue
                val bot = telegram.optJSONObject(name) ?: continue
                val updates = bot.optJSONArray("allowed_updates") ?: JSONArray()
                val state = when (bot.field("webhook_set").yesNo()) {
                    "Да" -> "Установлен"
                    "Нет" -> "Не установлен"
                    else -> "Нет данных"
                }
                profiles[name] = BotInfo(name,version,safeUrl(telegram.str("webhook_url")).ifBlank { url },
                    bot.str("template_id"),bot.str("chat_id"),state == "Установлен",
                    (0 until updates.length()).map { updates.optString(it) })
                blocks += SettingsBlock(name,listOf(
                    Setting("Описание",bot.str("description")), Setting("Шаблон",bot.str("template_id"),template = true),
                    Setting("chat_id",bot.str("chat_id")), Setting("Токен бота",bot.present("token")),
                    Setting("Секретный ключ для вебхука",bot.present("secret")),
                    Setting("Статус вебхука",state),
                    Setting("Типы обновлений (allowed_updates)",(0 until updates.length()).joinToString(", ") {
                        updates.optString(it)
                    }.ifEmpty { "По умолчанию" }),
                    Setting("OIDC",bot.flag("oidc_enabled")), Setting("client_id",bot.str("client_id")),
                    Setting("client_secret",bot.present("client_secret"))))
            }
        }
        SettingsTab.ALL -> for ((key, row) in values.toSortedMap()) {
            blocks += SettingsBlock(key, emptyList(), safeSettingsJson(key,row.opt("value")),keyVersion=configKeyVersion(row))
        }
        SettingsTab.PAYMENTS -> Unit
    }
    val editors = configEditors(tab,entries,mailGroups)
    return blocks.map { SettingsBlock(it.title,it.items,it.json,editors[it.title].orEmpty(),access,profiles[it.title],it.keyVersion) }
}

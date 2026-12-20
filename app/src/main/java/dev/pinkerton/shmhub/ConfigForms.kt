package dev.pinkerton.shmhub

import org.json.JSONObject

private val currencies by lazy {
    ("AED AMD AUD AZN BDT BGN BHD BOB BRL BYN CAD CHF CNY CUP CZK DKK DZD EGP ETB EUR GBP GEL HKD HUF " +
        "IDR INR IRR JPY KGS KRW KZT MDL MMK MNT NGN NOK NZD OMR PLN QAR RON RUB RSD SAR SEK SGD XTR THB " +
        "TJS TMT TRY UAH USD UZS VND XDR ZAR").split(' ').associateWith { code ->
        val name = if (code == "XTR") "Telegram Stars" else runCatching {
            java.util.Currency.getInstance(code).getDisplayName(java.util.Locale.forLanguageTag("ru-RU"))
        }.getOrDefault(code)
        joinInfo(code,name.takeUnless { it == code }.orEmpty())
    }
}

internal fun configEditors(tab: SettingsTab, rows: List<JSONObject>,
                           mailGroups: Map<String,String> = emptyMap()): Map<String,List<ConfigEdit>> {
    val result = mutableMapOf<String,MutableList<ConfigEdit>>()
    val data = rows.associateBy { it.field("key") }
    fun form(section: String, key: String, title: String = section, define: FieldSet.() -> Unit) {
        if (!key.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) return
        val row = data[key]
        val source = if (row == null) null else row.parsedSettings("value") ?: return
        val fields = FieldSet(source ?: JSONObject()).apply(define).fields
        if (fields.isNotEmpty()) result.getOrPut(section) { mutableListOf() } +=
            ConfigEdit(key, title, source?.let(::configVersion), fields)
    }
    when (tab) {
        SettingsTab.GENERAL -> {
            form("URL","api","URL API") { add("url","для приёма платежей и работы ботов",ConfigKind.URL) }
            form("URL","cli","Личный кабинет") {
                add("url","для личного кабинета",ConfigKind.URL)
                flag("use_for_reset_password","Использовать URL для сброса пароля по токену из письма")
            }
            form("Почта","mail") {
                add("server_gid","Группа серверов для отправки почты (server_gid)",ConfigKind.NUMBER,"2",mailGroups)
                add("from","Email отправителя")
                for ((prefix,name) in listOf("reset_password" to "сброса пароля","email_verify" to "верификации email",
                    "email_verify_link" to "подтверждения email по ссылке")) {
                    add("$prefix.subject","Тема письма $name")
                    add("$prefix.message","Текст письма $name",ConfigKind.MULTILINE)
                }
            }
            form("Биллинг","billing") {
                add("type","Тип расчета услуги",default="Simpler",choices=mapOf("Simpler" to "Simpler","Honest" to "Honest"))
                add("currency","Валюта биллинга",default="RUB",choices=currencies)
                add("payment_mode","Режим списания средств клиента",default="auto",
                    choices=mapOf("auto" to "Автоматически с баланса","invoice" to "Через выставление счета"))
                add("partner.income_percent","Процент партнерского начисления",ConfigKind.PERCENT,"0")
            }
            form("Автоплатежи","billing") {
                flag("auto_payments.enabled","Включить автоплатежи")
                add("auto_payments.withdraw.period","Не списывать чаще чем",default="1d",
                    choices=mapOf("1d" to "Раз в день","3d" to "Раз в 3 дня","7d" to "Раз в неделю","1m" to "Раз в месяц","1y" to "Раз в год"))
                add("auto_payments.withdraw.max_amount","Максимальная сумма автоплатежа",ConfigKind.AMOUNT)
            }
            form("Хранение данных","billing") {
                val periods = listOf("1","3","7","10","14","30","0").associateWith(::days)
                val history = listOf("1","3","7","10","30","90","180","366","1096","0").associateWith(::days)
                add("cleanup.USObject.wait_for_pay","Удалять новые неоплаченные услуги через",ConfigKind.NUMBER,"10",periods)
                add("cleanup.USObject.block","Удалять заблокированные услуги через",ConfigKind.NUMBER,"10",periods)
                add("cleanup.SpoolHistory","Удалять данные из Архива задач через",ConfigKind.NUMBER,"30",history)
                add("cleanup.ApiLogs","Удалять логи API через",ConfigKind.NUMBER,"30",history)
                add("cleanup.Statistics","Удалять данные статистики через",ConfigKind.NUMBER,"366",history)
            }
        }
        SettingsTab.BRAND -> form("Брендинг","company") {
            add("name","Название компании")
            add("logoUrl","URL логотипа",ConfigKind.URL)
        }
        SettingsTab.SERVER -> form("Кеширование","_shm") {
            flag("cache.config","Кеширование конфигурации")
            flag("cache.template","Кеширование шаблонов")
            flag("cache.service","Кеширование каталога услуг")
        }
        SettingsTab.SECURITY -> form("Настройки API","api") {
            flag("allow_user_register","Разрешена регистрация пользователей через API",true)
            flag("allow_user_register_captcha","Требовать капчу при регистрации")
            add("captcha_secret","Секретный ключ капчи (captcha_secret)",ConfigKind.SECRET)
            flag("allow_user_register_email","Требовать email")
            add("register_email_validation","Способ валидации email",default="code",
                choices=mapOf("code" to "Валидация через КОД","link" to "Валидация через ССЫЛКУ"))
            flag("allow_user_auth","Разрешена аутентификация пользователей через API",true)
        }
        SettingsTab.AUTH -> {
            form("Вход через Passkey","passkey") {
                flag("enabled","Вход через Passkey")
                add("rp_id","Домен Passkey (RP ID)")
            }
            val oauth = data["oauth2"]?.parsedSettings("value") ?: JSONObject()
            val names = mapOf("google" to "Google","github" to "GitHub","keycloak" to "Keycloak")
            for (provider in names.keys + oauth.keys().asSequence().toList()) {
                if (!provider.matches(Regex("[a-zA-Z0-9_-]+"))) continue
                form(names[provider] ?: provider,"oauth2") {
                    val realm = provider == "keycloak"
                    flag("$provider.enabled","Включен")
                    flag("$provider.only_admin","Только для администраторов",realm)
                    add("$provider.client_id","client_id")
                    add("$provider.client_secret","client_secret",ConfigKind.SECRET)
                    add("$provider.fields","Запрашиваемые данные у провайдера",ConfigKind.LIST,"email")
                    if (realm) {
                        add("$provider.issuer","issuer (URL realm)",ConfigKind.URL)
                        flag("$provider.auto_link","Привязывать существующего",true)
                        flag("$provider.no_register","Только существующие",true)
                    }
                }
            }
        }
        SettingsTab.BOTS -> {
            val bots = data["telegram"]?.parsedSettings("value") ?: JSONObject()
            for (name in bots.keys()) {
                if (bots.optJSONObject(name) == null || !name.matches(Regex("[a-zA-Z0-9_-]+"))) continue
                form(name,"telegram") {
                    add("$name.description","Описание")
                    add("$name.template_id","Шаблон")
                    add("$name.chat_id","chat_id")
                    add("$name.token","Токен бота",ConfigKind.SECRET)
                    add("$name.secret","Секретный ключ для вебхука",ConfigKind.SECRET)
                    flag("$name.oidc_enabled","OIDC")
                    add("$name.client_id","client_id")
                    add("$name.client_secret","client_secret",ConfigKind.SECRET)
                }
            }
        }
        SettingsTab.ALL -> for ((key,row) in data) {
            val json = safeSettingsJson(key,row.opt("value"))
            if (json.startsWith("{")) form(key,key) {
                addJson(json)
            }
        }
        SettingsTab.PAYMENTS -> Unit
    }
    return result
}

private fun FieldSet.addJson(json: String) {
    fields += ConfigField("value","Значение",json,ConfigKind.JSON)
}

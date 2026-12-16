package dev.pinkerton.shmhub

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean

internal enum class CloudAction(val title:String,val endpoint:Endpoint,val method:String="POST") {
    LOGIN("Войти",Endpoint.CLOUD_AUTH), REGISTER("Регистрация",Endpoint.CLOUD,"PUT"),
    RESET_IP("Сбросить привязку IP",Endpoint.CLOUD_AUTH,"PUT"),
    LOGOUT("Выйти из SHM Cloud",Endpoint.CLOUD_AUTH,"DELETE"),
    BIND("Привязать email",Endpoint.CLOUD_EMAIL,"PUT"), VERIFY("Подтвердить email",Endpoint.CLOUD_EMAIL),
    REQUEST("Восстановление пароля",Endpoint.RESET_CODE), RESET("Новый пароль",Endpoint.RESET_VERIFY),
    SUBSCRIBE("Оформить подписку",Endpoint.SUB_ORDER), RENEW("Период продления",Endpoint.SUB_RENEW),
    BUY("Купить",Endpoint.PROVIDER_ORDER,"GET"), SAVE("Сохранить настройки",Endpoint.PAY_CONFIG),
    REMOVE("Удалить копию",Endpoint.PAY_CONFIG,"DELETE"), RATE("Сохранить настройки",Endpoint.CURRENCIES),
    RELOAD("Обновить курсы",Endpoint.CURRENCIES,"GET")
}

internal val rateModes = linkedMapOf("" to "Нет","fixed" to "Фиксированное значение",
    "numeric" to "Числовая надбавка","percent" to "Процентная надбавка")

internal fun cloudPassword(text:String) = text.length in 8..128 && text.any { it in 'a'..'z' } &&
    text.any { it in 'A'..'Z' } && text.any { it in '0'..'9' } && text.any { !it.isLetterOrDigit() }

internal fun cloudPaymentUrl(prefix:String,amount:String):String {
    val sum = amount.trim().replace(',','.')
    require(sum.matches(Regex("""[0-9]{1,10}(\.[0-9]{1,2})?""")) && sum.toBigDecimal().signum()>0) { "Проверьте сумму" }
    val url = (prefix+sum).toHttpUrlOrNull()
    require(url!=null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment==null &&
        prefix.toHttpUrlOrNull()?.host==url.host) { "Некорректная платежная ссылка" }
    return url.toString()
}

internal fun JSONObject.cloudObject():JSONObject = optJSONObject("data") ?: optJSONArray("data")?.optJSONObject(0) ?: this
internal fun JSONObject.cloudList():List<JSONObject> = optJSONArray("data")?.objects()
    ?: optJSONObject("data")?.optJSONArray("data")?.objects() ?: emptyList()
internal fun JSONObject.yes(key:String) = field(key).yesNo()=="Да"
internal fun JSONObject.rawValue(key:String):String = if (isNull(key)) "" else optString(key)
internal fun JSONObject.cloudRates():List<JSONObject> {
    val obj = optJSONObject("data") ?: this
    val entries = optJSONArray("data")?.objects() ?: obj.keys().asSequence().mapNotNull { obj.optJSONObject(it) }.toList()
    return entries.filter { it.field("currency").isNotBlank() && it.field("value").toBigDecimalOrNull()!=null }
        .sortedBy { it.field("currency") }
}

internal fun adjusted(row:JSONObject,mode:String,value:String):BigDecimal {
    val delta = if (mode.isBlank()) BigDecimal.ZERO else
        requireNotNull(value.trim().replace(',','.').takeIf { it.matches(Regex("""-?[0-9]{1,12}(\.[0-9]{1,10})?""")) }?.toBigDecimal()) {
            "Проверьте значение модификатора"
        }
    return rateWithAdjustment(row.field("value").toBigDecimal(),requireNotNull(rateModes[mode]),delta)
        .also { require(it.signum()>0) { "Проверьте итоговый курс" } }
}

internal class CloudChange private constructor(
    val action:CloudAction, val body:JSONObject?, val query:Map<String,String> = emptyMap(),
    val reference:String = "", val version:String = "", val login:String = "",
    details:Map<String,String> = emptyMap()
) : ReviewedChange {
    val endpoint = action.endpoint
    override val summary = linkedMapOf("Действие" to action.title).apply { putAll(details) }
    private val sent = AtomicBoolean()
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен")
    }
    var follow:CloudAction? = null
    var rates:List<JSONObject>? = null
    companion object {
        fun account(action:CloudAction,identifier:String,password:String="",code:String=""):CloudChange {
            val name = identifier.trim()
            val auth = action==CloudAction.LOGIN || action==CloudAction.RESET_IP
            val v = JSONObject()
            if (action==CloudAction.LOGOUT) return CloudChange(action,null,login=name,
                details=mapOf("Логин" to name,"Последствие" to "Отключение SHM Cloud для всей панели"))
            require(name.isNotEmpty() && name.length<=if (auth || action==CloudAction.REGISTER) 128 else 254) { "Введите логин" }
            if (!auth) require(name.matches(Regex("""[^\s@]+@[^\s@]+\.[^\s@]+"""))) { "Проверьте email" }
            when (action) {
                CloudAction.LOGIN,CloudAction.RESET_IP -> {
                    require(password.length in 1..128) { "Введите пароль" }
                    v.put("login",name).put("password",password)
                }
                CloudAction.REGISTER,CloudAction.RESET -> {
                    require(cloudPassword(password)) { "Пароль от 8 до 128 символов, латинские буквы обоих регистров, цифра и спецсимвол" }
                    v.put("password",password)
                    if (action==CloudAction.REGISTER) v.put("login",name).put("login_type","email")
                    else {
                        require(code.matches(Regex("[0-9]{6}"))) { "Введите шестизначный код" }
                        v.put("email",name)
                    }
                    if (code.isNotBlank()) v.put("code",code)
                }
                CloudAction.BIND,CloudAction.REQUEST,CloudAction.VERIFY -> {
                    v.put("email",name)
                    if (action==CloudAction.VERIFY && code.isNotBlank()) v.put("code",code)
                }
                else -> error("Неизвестная операция")
            }
            require(code.length <= 16) { "Проверьте код" }
            val details = linkedMapOf((if (auth) "Логин" else "Email") to name)
            if (action==CloudAction.RESET_IP) details["Последствие"] = "Изменится привязка облачного аккаунта к IP"
            if (code.isBlank() && !auth) details["Подтверждение"] = "SHM Cloud может отправить письмо"
            return CloudChange(action,v,details=details)
        }

        fun purchase(action:CloudAction,login:String,row:JSONObject,current:JSONObject?=null):CloudChange {
            require(login.isNotBlank()) { "Войдите в SHM Cloud" }
            val details = linkedMapOf("SHM Cloud" to login)
            if (action==CloudAction.BUY) {
                val key = row.field("name")
                require(key.matches(Regex("[A-Za-z0-9_-]+")) && !row.yes("paid") && !row.yes("configured"))
                val price = requireNotNull(row.field("price").toBigDecimalOrNull()?.takeIf { it.signum()>0 })
                details["Платежная система"] = row.field("title").ifBlank { key }
                details["Стоимость"] = price.rubles()
                return CloudChange(action,null,mapOf("ps" to key),key,configVersion(row),login,details)
            }
            require(action==CloudAction.SUBSCRIBE || action==CloudAction.RENEW)
            val renewal = action==CloudAction.RENEW
            val id = (if (renewal && !row.isNull("next")) row.field("next") else row.field("service_id")).toLong()
            require(id>0 || renewal && id == -1L)
            details["Подписка SHM"] = row.field("name")
            if (id>0) {
                val price = if (renewal && !row.isNull("price_next")) row.field("price_next") else row.field("price")
                require(price.toBigDecimalOrNull()?.signum() in listOf(0,1)) { "Не удалось проверить цену" }
                details[if (renewal) "При продлении" else "Стоимость"] = price.asMoney()
                if (!renewal && row.has("price_next")) details["Далее"] = row.field("price_next").asMoney()
            }
            return CloudChange(action,JSONObject().put("service_id",id),reference=current?.let(::configVersion).orEmpty(),
                version=configVersion(row),login=login,details=details)
        }

        fun reload() = CloudChange(CloudAction.RELOAD,null,mapOf("no_cache" to "1"))
        fun rate(row:JSONObject,mode:String,amount:String):CloudChange {
            val code = row.field("currency")
            require(code.matches(Regex("[A-Za-z0-9_]{2,16}")))
            val result = adjusted(row,mode,amount)
            val delta = if (mode.isBlank()) BigDecimal.ZERO else amount.trim().replace(',','.').toBigDecimal()
            val value = JSONObject().put("addition_type",mode).put("addition_value",delta)
            return CloudChange(CloudAction.RATE,JSONObject().put("currencies",JSONObject().put(code,value)),
                reference=code,version=configVersion(row),details=mapOf("Валюта" to code,
                    "Номинал" to row.field("nominal"),"Модификатор" to rateModes.getValue(mode),
                    "Значение" to delta.toPlainString(),"Итоговый курс" to result.toPlainString()))
        }

        fun provider(config:JSONObject,name:String,key:String,patch:JSONObject?,labels:List<String>):CloudChange {
            require(name.matches(Regex("[A-Za-z0-9_-]+")) && (key==name || key.matches(Regex("${name}_[0-9]+"))))
            val details = linkedMapOf("Платежная система" to name,"Ключ" to key)
            if (patch==null) {
                require(key!=name && config.optJSONObject(key)?.field("paysystem")==name) { "Удалять можно только копии" }
                return CloudChange(CloudAction.REMOVE,null,mapOf("value" to key),key,configVersion(config),details=details)
            }
            require(patch.length()>0) { "Нет изменений" }
            if (key!=name) require(patch.field("paysystem")==name)
            details["Поля"] = labels.joinToString()
            if (patch.has("need_update_to")) details["Обновить до"] = patch.field("need_update_to")
            return CloudChange(CloudAction.SAVE,JSONObject().put(key,patch),reference=key,version=configVersion(config),details=details)
        }
    }
}

internal class CloudGateway(private val read:(Endpoint)->JSONObject,private val send:(CloudChange)->JSONObject) {
    fun subscription():JSONObject? {
        val response=read(Endpoint.SUBSCRIPTION)
        if (response.yes("absent")) return null
        val row=response.cloudObject()
        if (row.field("status") !in setOf("ACTIVE","PROGRESS","NOT PAID","BLOCK","REMOVED","NOT_PAID"))
            throw ConnectionIssue.Failure("SHM не подтвердил статус подписки")
        return row
    }
    fun user() = read(Endpoint.CLOUD).cloudObject()
    fun config():JSONObject {
        val reply = read(Endpoint.PAY_CONFIG)
        return reply.firstData() ?: throw ConnectionIssue.Failure("Нет конфигурации платежных систем")
    }
    private fun stale():Nothing = throw ConnectionIssue.Failure("Данные изменились. Обновите раздел и проверьте значения.")
    fun apply(c:CloudChange):String {
        c.claim()
        val a = c.action
        if (c.login.isNotBlank() && user().field("login")!=c.login) stale()
        when (a) {
            CloudAction.SAVE,CloudAction.REMOVE -> if (configVersion(config())!=c.version) stale()
            CloudAction.RATE -> if (read(Endpoint.CURRENCIES).cloudRates().none { configVersion(it)==c.version }) stale()
            CloudAction.BUY -> if (read(Endpoint.PROVIDERS).cloudList().none { configVersion(it)==c.version } ||
                config().has(c.reference)) stale()
            CloudAction.RENEW,CloudAction.SUBSCRIBE -> {
                if (subscription()?.let(::configVersion).orEmpty()!=c.reference) stale()
                if (c.body!!.getLong("service_id")>0 && read(Endpoint.SUB_LIST).cloudList().none { configVersion(it)==c.version }) stale()
            }
            else -> Unit
        }
        try {
            val reply = send(c)
            val result = reply.cloudObject()
            check(reply.optInt("status",200) in 200..299 && reply.isNull("error") && result.isNull("error"))
            return when (a) {
                CloudAction.LOGIN,CloudAction.RESET_IP -> {
                    check(user().field("login").equals(c.body!!.getString("login"),true))
                    "Вход в SHM Cloud выполнен"
                }
                CloudAction.LOGOUT -> "SHM Cloud отключен"
                CloudAction.REGISTER -> when {
                    result.yes("email_validation_required") && result.field("email_validation")=="code" -> {
                        c.follow=CloudAction.REGISTER
                        "Введите код из письма"
                    }
                    result.yes("email_validation_required") -> "Проверьте почту и подтвердите регистрацию"
                    else -> "Регистрация завершена"
                }
                CloudAction.BIND,CloudAction.VERIFY -> if (result.field("msg")=="Email verified successfully") "Email подтвержден"
                    else {
                        check(result.field("msg")=="Verification code sent" || result.field("msg").contains("sent",true))
                        c.follow=CloudAction.VERIFY
                        "Проверьте почту для подтверждения"
                    }
                CloudAction.REQUEST -> { c.follow=CloudAction.RESET; "Введите код из письма" }
                CloudAction.RESET -> "Пароль изменен. Войдите в SHM Cloud"
                CloudAction.SUBSCRIBE -> "Запрос на оформление принят. Проверьте статус подписки"
                CloudAction.RENEW -> {
                    check(subscription()?.field("next")==c.body?.field("service_id"))
                    "Период продления обновлен"
                }
                CloudAction.BUY -> "Запрос на покупку принят. Проверьте статус в каталоге"
                CloudAction.SAVE -> {
                    val saved = config().getJSONObject(c.reference)
                    val patch = c.body!!.getJSONObject(c.reference).copyJson()
                    val update = patch.remove("need_update_to")
                    check(matchesPatch(saved,patch))
                    if (update!=null && saved.field("version")!=update.toString()) "Настройки сохранены. Обновление версии пока не подтверждено"
                    else "Настройки сохранены"
                }
                CloudAction.REMOVE -> { check(!config().has(c.reference)); "Копия удалена" }
                CloudAction.RELOAD -> { c.rates=reply.cloudRates(); "Курсы запрошены заново" }
                CloudAction.RATE -> {
                    val expected = c.body!!.getJSONObject("currencies").getJSONObject(c.reference)
                    val rates = read(Endpoint.CURRENCIES).cloudRates()
                    val actual = rates.single { it.field("currency")==c.reference }
                    check(actual.field("addition_type")==expected.field("addition_type") &&
                        (actual.field("addition_value").toBigDecimalOrNull() ?: BigDecimal.ZERO)
                            .compareTo(expected.field("addition_value").toBigDecimal())==0)
                    c.rates=rates
                    "Курс сохранен"
                }
            }
        } catch (e:ConnectionIssue) { throw e }
        catch (_:Exception) { throw ConnectionIssue.Failure("Результат не подтвержден. Обновите раздел перед повтором.") }
    }
}

package dev.pinkerton.shmhub

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.math.BigDecimal
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ProfileAction(val title: String, val confirm: String, val endpoint: Endpoint, val method: String) {
    PAY("Начисление платежа", "Начислить платеж", Endpoint.MANUAL_PAYMENT, "PUT"),
    BONUS("Начисление бонуса", "Начислить бонус", Endpoint.BONUSES, "PUT"),
    PASSWORD("Смена пароля", "Сменить пароль", Endpoint.USER_PASSWORD, "POST"),
    CABINET("В кабинет", "В кабинет", Endpoint.USER_SESSION, "PUT"),
    DELETE("Удаление пользователя", "Удалить", Endpoint.USERS, "DELETE")
}

internal fun manualAmount(text: String): BigDecimal {
    val normalized = text.trim().replace(',', '.')
    require(normalized.matches(Regex("""[+-]?(?:[0-9]{1,8}(?:\.[0-9]{1,2})?|\.[0-9]{1,2})"""))) {
        "Введите сумму с точностью до сотых"
    }
    return normalized.toBigDecimal().also { require(it.signum() != 0) { "Сумма не может быть нулевой" } }
}

internal fun generateUserPassword(): String {
    val random = SecureRandom()
    val alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#%+-_"
    return buildString { repeat(20) { append(alphabet[random.nextInt(alphabet.length)]) } }
}

internal class CabinetAddress private constructor(val base: HttpUrl) {
    val origin = base.newBuilder().encodedPath("/").query(null).fragment(null).build().origin()
    fun accepts(url: String): Boolean {
        val next = url.toHttpUrlOrNull() ?: return false
        return next.isHttps && next.host == base.host && next.port == base.port &&
            next.username.isEmpty() && next.password.isEmpty()
    }
    fun link(session: String): String {
        require(session.isNotBlank() && session.all { it.code in 33..126 })
        return base.newBuilder().addQueryParameter("session_id", session).build().toString()
    }

    companion object {
        fun from(reply: JSONObject): CabinetAddress {
            val url = reply.objects("data").singleOrNull()?.optString("url")?.toHttpUrlOrNull()
            if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.queryParameterNames.any { it.equals("session_id",true) })
                throw ConnectionIssue.Failure("Проверьте HTTPS-адрес личного кабинета в конфигурации SHM.")
            return CabinetAddress(url)
        }
    }
}

internal class ProfileCommand(
    val action: ProfileAction, val id: Long, val login: String, val balance: String,
    val amount: BigDecimal? = null, val comment: String = "", private val password: String = "",
    val force: Boolean = false, val cabinet: CabinetAddress? = null, private val confirmation: String = ""
) {
    private val sent = AtomicBoolean()
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен. Обновите карточку.")
    }

    fun query(): Map<String,String> = if (action != ProfileAction.DELETE) emptyMap() else buildMap {
        put("user_id",id.toString())
        if (force) put("force","1")
    }

    fun payload(): JSONObject? {
        require(id > 0)
        val body = JSONObject().put("user_id",id)
        when (action) {
            ProfileAction.PAY, ProfileAction.BONUS -> {
                val sum = manualAmount(requireNotNull(amount).toPlainString())
                if (action == ProfileAction.PAY) body.put("money",sum).put("pay_system_id","manual")
                else body.put("bonus",sum)
                if (comment.isNotBlank()) body.put("comment",JSONObject().put("text",comment))
            }
            ProfileAction.PASSWORD -> {
                require(password.isNotBlank() && password.codePointCount(0,password.length) in 6..128)
                body.put("password",password)
            }
            ProfileAction.CABINET -> requireNotNull(cabinet)
            ProfileAction.DELETE -> {
                require(id != 1L && confirmation == "delete")
                return null
            }
        }
        return body
    }

    fun validate(row: JSONObject) {
        if (row.field("user_id").toLongOrNull() != id || row.field("login") != login)
            throw ConnectionIssue.Failure("Пользователь изменился. Обновите карточку.")
        if (action == ProfileAction.DELETE) {
            if (id == 1L || row.field("gid") == "1") throw ConnectionIssue.Failure("Нельзя удалить администратора.")
            if (row.field("balance").asMoney() != balance)
                throw ConnectionIssue.Failure("Баланс изменился. Обновите карточку.")
            if (!force && row.field("balance").toBigDecimalOrNull()?.signum() != 0)
                throw ConnectionIssue.Failure("Для обычного удаления нужен нулевой баланс.")
        }
    }
}

internal class ProfileResult(val message: String, val cabinetLink: String? = null)

internal fun confirmProfileResult(command: ProfileCommand, reply: JSONObject): ProfileResult {
    val action = command.action
    if (reply.optInt("status",200) !in 200..299 || !reply.isNull("error") && reply.optString("error").isNotBlank())
        throw ConnectionIssue.Failure("SHM не подтвердил операцию. Обновите карточку.")
    if (action == ProfileAction.CABINET) {
        val id = reply.opt("id") as? String ?: throw ConnectionIssue.Failure("SHM не вернул сессию клиента")
        return ProfileResult("В кабинет",requireNotNull(command.cabinet).link(id))
    }
    if (action == ProfileAction.DELETE) return ProfileResult("Пользователь удален")
    val row = reply.objects("data").singleOrNull()
    if (row == null || row.field("user_id").toLongOrNull() != command.id)
        throw ConnectionIssue.Failure("Не удалось подтвердить пользователя. Проверьте результат перед повтором.")
    if (action == ProfileAction.PASSWORD) return ProfileResult("Пароль изменен")
    val pay = action == ProfileAction.PAY
    val amount = row.field(if (pay) "money" else "bonus").toBigDecimalOrNull()
    val record = row.field("id").toLongOrNull()
    if (amount == null || amount.compareTo(requireNotNull(command.amount)) != 0 || record == null || record <= 0 ||
        pay && row.field("pay_system_id") != "manual") {
        throw ConnectionIssue.Failure("SHM не подтвердил сумму. Проверьте историю перед повтором.")
    }
    return ProfileResult(if (pay) "Платёж создан · ID $record" else "Бонус начислен · ID $record")
}

package dev.pinkerton.shmhub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal fun serverAddress(input: String): HttpUrl {
    val trimmed = input.trim().trimEnd('/')
    val address = if ("://" in trimmed) trimmed else "https://$trimmed"
    val parsed = address.toHttpUrlOrNull()
    require(parsed != null && parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.query == null && parsed.fragment == null && '\\' !in address && '@' !in address &&
        parsed.encodedPath == "/" && !parsed.host.endsWith(".") &&
        address.substringAfter("://").none { it.isWhitespace() || it == '/' }) {
        "Введите HTTPS-адрес панели без пути, например admin.example.org"
    }
    return parsed
}

internal fun HttpUrl.origin(): String = toString().removeSuffix("/")

internal fun verifiedRedirect(admin: HttpUrl, location: String): HttpUrl? {
    val dest = admin.resolve(location) ?: return null
    if (!dest.isHttps || dest.username.isNotEmpty() || dest.password.isNotEmpty() ||
        dest.encodedPath !in setOf("/login", "/login/") || dest.fragment != null) return null
    if (dest.host != admin.host && (admin.topPrivateDomain() == null ||
            dest.topPrivateDomain() != admin.topPrivateDomain())) return null
    val target = dest.queryParameter("redirect_uri")?.toHttpUrlOrNull() ?: return null
    if (!target.isHttps || target.host != admin.host || target.port != admin.port ||
        target.username.isNotBlank() || target.password.isNotBlank()) return null
    return dest.newBuilder().encodedPath("/").query(null).build()
}

internal fun backgroundUrl(origin: HttpUrl, configured: String): HttpUrl? {
    if (configured.isBlank()) return null
    return origin.resolve(configured)?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }
}

internal fun isPublicImageAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address
    if (bytes.size == 4) {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        if (b0 == 0) return false
        if (b0 == 100 && (b1 and 0xC0) == 64) return false
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return false
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return false
        if (b0 == 198 && b1 == 51 && b2 == 100) return false
        if (b0 == 203 && b1 == 0 && b2 == 113) return false
        if (b0 >= 240) return false
        return true
    }
    if (bytes.size == 16) {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        if ((b0 and 0xFE) == 0xFC) return false
        val ipv4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
        if (ipv4Mapped) return isPublicImageAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
        val nat64 = b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B &&
            (4..11).all { bytes[it].toInt() == 0 }
        if (nat64) return isPublicImageAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
        return true
    }
    return false
}

internal class GateResult(val cookie: String, val pending: Boolean, val expires: Long)

internal class GateClient(private val admin: HttpUrl, private val origin: HttpUrl) {
    companion object {
        fun probePanel(admin: HttpUrl) {
            val request = Request.Builder().url(admin).get().header("Cache-Control", "no-store").build()
            client.newCall(request).execute().use { reply ->
                if (reply.isRedirect) {
                    val location = reply.header("Location").orEmpty()
                    verifiedRedirect(admin, location)?.let { throw ConnectionIssue.Gate(it) }
                    val same = admin.resolve(location)
                    if (same == null || !same.isHttps || same.host != admin.host || same.port != admin.port ||
                        same.username.isNotBlank() || same.password.isNotBlank()) {
                        throw ConnectionIssue.Failure("Неизвестный адрес перенаправления. Запрос остановлен.")
                    }
                }
            }
        }

        private val client = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(20, TimeUnit.SECONDS).build()
    }

    private fun request(path: String, data: JSONObject? = null, pending: String? = null): Pair<JSONObject, Cookie?> {
        val url = requireNotNull(origin.resolve(path))
        val builder = Request.Builder().url(url)
            .header("Accept", "application/json").header("Cache-Control", "no-store")
        if (data != null) {
            builder.header("Origin", origin.origin())
            builder.post(data.toString().toRequestBody("application/json".toMediaType()))
        }
        if (pending != null) builder.header("Cookie", pending)
        client.newCall(builder.build()).execute().use { reply ->
            if (!reply.isSuccessful) throw ConnectionIssue.Failure(when (reply.code) {
                401, 403 -> if (pending == null) "Tinyauth отклонил вход. Проверьте данные."
                    else "Проверьте код Tinyauth."
                429 -> "Tinyauth временно ограничил вход. Повторите позже."
                else -> "Не удалось подтвердить Tinyauth (HTTP ${reply.code})"
            })
            val source = reply.body?.source() ?: throw ConnectionIssue.Failure("Пустой ответ Tinyauth")
            if (source.request(262145)) throw ConnectionIssue.Failure("Некорректный ответ Tinyauth")
            val parsed = JSONObject(source.readUtf8())
            val session = Cookie.parseAll(url, reply.headers).firstOrNull {
                it.name.startsWith("tinyauth-session") && it.httpOnly &&
                    it.matches(admin) && it.matches(origin) && it.expiresAt > System.currentTimeMillis() &&
                    it.value.isNotBlank()
            }
            return parsed to session
        }
    }

    fun verify(): HttpUrl? {
        val app = request("/api/context/app").first
        val providers = app.optJSONArray("providers")
        if (app.optInt("status") != 200 || app.optString("appUrl").toHttpUrlOrNull() != origin ||
            providers == null || (0 until providers.length()).none { providers.optJSONObject(it)?.optString("id") == "local" })
            throw ConnectionIssue.Failure("Не удалось подтвердить вход Tinyauth по логину и паролю.")
        return backgroundUrl(origin, app.optString("backgroundImage"))
    }

    // Фон Tinyauth получаем без сессии. Для логотипа cookie допустима только на адресе панели.
    fun background(url: HttpUrl): Bitmap? = image(url,"")

    fun logo(value:String,gate:String):Bitmap? {
        val url = backgroundUrl(admin,value) ?: return null
        val same = url.host==admin.host && url.port==admin.port
        return image(url,if (same) gate else "")
    }

    private fun image(url:HttpUrl,gate:String):Bitmap? {
        val images = client.newBuilder()
            .callTimeout(6, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).filter {
                    hostname == origin.host || isPublicImageAddress(it)
                }
            }).build()
        val request = Request.Builder().url(url).header("Accept","image/*")
        if (gate.isNotBlank()) request.header("Cookie",gate)
        images.newCall(request.build()).execute().use { reply ->
            if (!reply.isSuccessful || reply.body?.contentType()?.type != "image") return null
            val stream = reply.body?.source() ?: return null
            if (stream.request(6L * 1024 * 1024 + 1)) return null
            val bytes = stream.readByteArray()
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            if (info.outWidth !in 1..16000 || info.outHeight !in 1..16000) return null
            info.inJustDecodeBounds = false
            while (maxOf(info.outWidth, info.outHeight) / info.inSampleSize.coerceAtLeast(1) > 2048) {
                info.inSampleSize = info.inSampleSize.coerceAtLeast(1) * 2
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        }
    }

    fun authenticate(login: String, password: String, code: String, pending: String?): GateResult {
        val (reply, cookie) = if (pending == null) {
            request("/api/user/login", JSONObject().put("username", login).put("password", password))
        } else {
            request("/api/user/totp", JSONObject().put("code", code), pending)
        }
        if (reply.optInt("status") != 200 || cookie == null)
            throw ConnectionIssue.Failure("Tinyauth не выдал сессию для этой панели.")
        return GateResult("${cookie.name}=${cookie.value}", reply.optBoolean("totpPending"), cookie.expiresAt)
    }
}

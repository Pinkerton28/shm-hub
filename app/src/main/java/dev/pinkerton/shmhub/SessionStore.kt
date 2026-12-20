package dev.pinkerton.shmhub

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SavedSession(
    val admin: HttpUrl, val provider: HttpUrl?, val cookie: String, val expires: Long, val session: String?
) {
    fun activeCookie(now: Long) = if (now < expires) cookie else ""

    fun encrypt(key: SecretKey): ByteArray {
        val bytes = JSONObject().put("admin", admin.origin()).put("provider", provider?.origin())
            .put("cookie", cookie).put("expires", expires).put("session", session).toString().toByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == 12)
            return cipher.iv + cipher.doFinal(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    companion object {
        fun decrypt(bytes: ByteArray, key: SecretKey): SavedSession {
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
            try {
                val json = JSONObject(String(plain, Charsets.UTF_8))
                val admin = serverAddress(json.getString("admin"))
                val provider = if (json.has("provider")) serverAddress(json.getString("provider")) else null
                val cookie = json.getString("cookie")
                require(cookie.isEmpty() || provider != null)
                return SavedSession(admin, provider, cookie, json.getLong("expires"),
                    if (json.has("session")) json.getString("session") else null)
            } finally {
                plain.fill(0)
            }
        }
    }
}

internal fun newDeviceKey(alias: String): SecretKey {
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    val spec = KeyGenParameterSpec.Builder(alias,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
    if (android.os.Build.VERSION.SDK_INT >= 28) spec.setUnlockedDeviceRequired(true)
    generator.init(spec.build())
    return generator.generateKey()
}

internal class SessionStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "session.v1"))
    private val alias = "shm-hub.session.v1"
    private val keys by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    private fun key() = keys.getKey(alias, null) as? SecretKey

    fun hasSaved(): Boolean = file.baseFile.isFile

    fun read(): SavedSession? {
        if (!file.baseFile.exists()) return null
        return SavedSession.decrypt(file.readFully(), requireNotNull(key()))
    }

    // Выход может произойти, пока Keystore еще шифрует ответ предыдущего входа.
    @Volatile private var generation = 0L
    fun revision() = generation

    fun save(value: SavedSession, expected: Long) {
        val bytes = value.encrypt(key() ?: newDeviceKey(alias))
        synchronized(this) {
            if (generation != expected) return
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }
    }

    @Synchronized fun clear() {
        generation++
        file.delete()
        check(!file.baseFile.exists())
    }
}

package dev.pinkerton.shmhub

import org.junit.Assert.*
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator

class SavedSessionTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val admin = serverAddress("admin.example.org:8443")
    private val provider = serverAddress("auth.example.org")

    @Test fun independentLoginsSurviveRestart() {
        for (gate in listOf("", "synthetic-cookie")) {
            for (id in listOf(null, "synthetic-session")) {
                val state = SavedSession(admin, provider, gate, 100, id)
                val restored = SavedSession.decrypt(state.encrypt(key), key)
                assertEquals(admin, restored.admin)
                assertEquals(provider, restored.provider)
                assertEquals(gate, restored.activeCookie(99))
                assertEquals("", restored.activeCookie(100))
                assertEquals(id, restored.session)
            }
        }
    }

    @Test fun directLoginAndAuthenticatedEncryption() {
        val state = SavedSession(admin, null, "", 0, "synthetic-session")
        val bytes = state.encrypt(key)
        assertFalse(bytes.contentEquals(state.encrypt(key)))
        assertNull(SavedSession.decrypt(bytes, key).provider)
        assertFalse(String(bytes).contains("synthetic-session"))
        bytes[13] = (bytes[13].toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { SavedSession.decrypt(bytes, key) }
    }
}

package dev.pinkerton.shmhub

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import javax.crypto.KeyGenerator

class SecurityHardeningTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun rejectsNonPublicImageAddressesAndAllowsPublicOnes() {
        val blocked = listOf(
            "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.169.254",
            "100.64.0.1", "100.127.255.254", "0.0.0.1", "192.0.0.1", "192.0.2.1",
            "198.18.0.1", "198.51.100.1", "203.0.113.1", "240.0.0.1",
            "::1", "fc00::1", "fd12::1", "fe80::1",
            "64:ff9b::10.0.0.1"
        )
        for (ip in blocked) {
            assertFalse("Должен блокироваться адрес $ip", isPublicImageAddress(InetAddress.getByName(ip)))
        }
        // IPv4-mapped IPv6 проверяем напрямую байтами, так как getByName разворачивает их в Inet4Address.
        val mapped = listOf(
            byteArrayOf(127, 0, 0, 1),
            byteArrayOf(100, 64, 0, 1),
            byteArrayOf(10, 0, 0, 1)
        )
        for (v4 in mapped) {
            val bytes = ByteArray(16)
            bytes[10] = 0xFF.toByte()
            bytes[11] = 0xFF.toByte()
            System.arraycopy(v4, 0, bytes, 12, 4)
            assertFalse("Должен блокироваться IPv4-mapped адрес", isPublicImageAddress(InetAddress.getByAddress(bytes)))
        }
        val allowed = listOf(
            "8.8.8.8", "1.1.1.1", "100.63.255.254", "100.128.0.1",
            "2606:4700:4700::1111", "64:ff9b::8.8.8.8"
        )
        for (ip in allowed) {
            assertTrue("Должен разрешаться адрес $ip", isPublicImageAddress(InetAddress.getByName(ip)))
        }
    }

    @Test fun protectRedactsExtendedSecretPatternsWithoutTouchingPlainText() {
        val sample = JSONObject()
            .put("tg", "123456789:AAHxxxxxxxxxxxxxxxxxxxxxxxxx")
            .put("jwt", "header eyJhbGciOiJIUzI1NiJ9.payload.sig")
            .put("pem", "-----BEGIN")
            .put("ssh", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA")
            .put("bearer", "prefix Bearer tok123")
            .put("kv", "api_key=abc")
            .put("status", "Активен")
            .put("date", "2026-12-20")
            .put("count", 12)
            .put("note", "Обычный комментарий")
        val masked = protect(sample) as JSONObject
        for (key in listOf("tg", "jwt", "pem", "ssh", "bearer", "kv")) {
            assertEquals("Поле $key должно быть скрыто", "Скрыто", masked.getString(key))
        }
        assertEquals("Активен", masked.getString("status"))
        assertEquals("2026-12-20", masked.getString("date"))
        assertEquals(12, masked.getInt("count"))
        assertEquals("Обычный комментарий", masked.getString("note"))
    }

    @Test fun taskLogRedactsExtendedSecretPatterns() {
        val log = TaskLog()
        val lines = listOf(
            "Обычная строка",
            "-----BEGIN PRIVATE KEY-----",
            "token_val eyJhbGciOiJIUzI1NiJ9.payload.sig",
            "bot 123456789:AAHxxxxxxxxxxxxxxxxxxxxxxxxx",
            "x-api-key: test",
            "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQ",
            "Готово"
        ).joinToString("\n")
        assertTrue(log.append(LogChunk(lines.toByteArray(Charsets.UTF_8), true)))
        assertEquals(
            listOf("Обычная строка", "Скрыто", "Скрыто", "Скрыто", "Скрыто", "Скрыто", "Готово"),
            log.lines()
        )
    }

    @Test fun downloadStoreReadsAndWritesAfterBufferZeroing() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val dir = folder.newFolder("cache")
        val store = DownloadStore(dir, key)
        val part = DownloadPart.PAYMENTS
        val payload = JSONObject().put("data", JSONArray().put(
            JSONObject().put("id", 7).put("user_id", 3).put("money", "42.00")
                .put("pay_system_id", "unit").put("date", "2026-12-20")
        )).put("items", 1)
        store.configure(DownloadOptions(setOf(part), 60, false))
        val info = store.save(part, true, fetch = { payload }) {}
        assertEquals(1, info.count)
        val page = store.page(part)!!
        assertEquals(1, page.getInt("items"))
        assertEquals(7, page.objects("data").single().getInt("id"))
    }

    @Test fun relockTimeoutLogic() {
        assertFalse(shouldRelock(null, 1_000_000L, UnlockMode.IMMEDIATE))
        assertTrue(shouldRelock(100_000L, 100_000L, UnlockMode.IMMEDIATE))
        assertTrue(shouldRelock(500_000L, 100_000L, UnlockMode.IMMEDIATE))

        assertFalse(shouldRelock(100_000L, 159_999L, UnlockMode.MIN_1))
        assertTrue(shouldRelock(100_000L, 160_000L, UnlockMode.MIN_1))

        assertFalse(shouldRelock(null, 1_000_000L, UnlockMode.MIN_5))
        assertFalse(shouldRelock(100_000L, 100_000L, UnlockMode.MIN_5))
        assertFalse(shouldRelock(100_000L, 399_999L, UnlockMode.MIN_5))
        assertTrue(shouldRelock(100_000L, 400_000L, UnlockMode.MIN_5))
        assertTrue(shouldRelock(100_000L, 500_000L, UnlockMode.MIN_5))
        assertTrue(shouldRelock(500_000L, 100_000L, UnlockMode.MIN_5))

        assertFalse(shouldRelock(100_000L, 999_999L, UnlockMode.MIN_15))
        assertTrue(shouldRelock(100_000L, 1_000_000L, UnlockMode.MIN_15))

        assertFalse(shouldRelock(100_000L, 999_999_999L, UnlockMode.LAUNCH_ONLY))
        assertFalse(shouldRelock(500_000L, 100_000L, UnlockMode.LAUNCH_ONLY))
        assertFalse(shouldRelock(100_000L, 999_999_999L, UnlockMode.OFF))
        assertFalse(shouldRelock(500_000L, 100_000L, UnlockMode.OFF))
    }

    @Test fun unlockModeParsingDefaultsToFiveMinutes() {
        assertEquals(UnlockMode.MIN_5, parseUnlockMode(null))
        assertEquals(UnlockMode.MIN_5, parseUnlockMode("UNKNOWN"))
        for (mode in UnlockMode.entries) {
            assertEquals(mode, parseUnlockMode(mode.name))
        }
    }

    @Test fun criticalEnumsPreserveStableNames() {
        assertEquals(HubTheme.DARK, HubTheme.valueOf("DARK"))
        assertEquals(DownloadPart.PAYMENTS, DownloadPart.valueOf("PAYMENTS"))
        assertEquals(Endpoint.LOGIN, Endpoint.valueOf("LOGIN"))
        assertEquals(ActionMode.SERVER, ActionMode.valueOf("SERVER"))
        assertEquals(Stage.LOCKED, Stage.valueOf("LOCKED"))
        assertEquals(UnlockMode.MIN_5, UnlockMode.valueOf("MIN_5"))
        assertEquals(UnlockMode.OFF, UnlockMode.valueOf("OFF"))
    }
}

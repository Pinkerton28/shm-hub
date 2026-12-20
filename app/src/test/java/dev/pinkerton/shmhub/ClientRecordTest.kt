package dev.pinkerton.shmhub

import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClientRecordTest {
    private val now = LocalDateTime.parse("2026-12-16T00:00:00")
    private fun sample() = JSONObject("""{"id":"DEMO_X","user_id":42,"template_id":"demo",
        "settings":{"status":1,"reusable":1,"quantity":0},"used":null,"used_by":null}""")

    @Test fun bonusCanBeNegativeOrZeroAndKeepsLongComment() {
        val message = "подробности ".repeat(120)
        val comment = JSONObject().put("from_user_id", 9).put("message", message).put("token", "do-not-show")
        val item = JSONObject().put("id",1).put("user_id",4).put("bonus","-50.25").put("comment",comment)
        val bonus = item.bonusRecord()
        assertTrue(bonus.json)
        assertEquals(9L, bonus.from)
        assertEquals("-50.25", bonus.amount)
        assertFalse(bonus.comment.contains("do-not-show"))
        assertEquals(message, JSONObject(bonus.comment).getString("message"))
        val plain = item.put("bonus",0).put("comment","текст").bonusRecord()
        assertEquals("0", plain.amount)
        assertFalse(plain.json)
        assertEquals("текст", plain.comment)
    }

    @Test fun storageLocationIncludesOwnerAndEscapesFileName() {
        val server = serverAddress("admin.example.org:8443")
        fun location(id: Int, name: String) = storageUrl(server,
            JSONObject().put("user_id",id).put("name",name).storageRecord())
        val first = location(1,"a b?#")
        assertEquals("https://admin.example.org:8443/shm/v1/admin/storage/manage/a%20b%3F%23?user_id=1", first)
        assertNotEquals(first, location(2,"a b?#"))
        for (invalid in listOf("", "..", "../file", "x\\y", "x".repeat(33))) {
            assertThrows(IllegalArgumentException::class.java) { location(1, invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) { location(0, "test") }
    }

    @Test fun downloadKeepsOriginalBytesEvenIfPreviewIsFormatted() {
        val raw = """{"value":"Привет","zero":0}""".toByteArray()
        val file = StorageContent(raw.copyOf(), true)
        assertEquals("JSON", file.language)
        assertTrue(file.lines.size > 1)
        assertArrayEquals(raw, file.bytes)
        val invalid = StorageContent("{broken".toByteArray(), true)
        assertTrue(invalid.invalidJson)
        assertEquals("Текст", invalid.language)
        assertEquals(listOf("{broken"), invalid.lines)
        assertFalse(StorageContent("false".toByteArray(), true).invalidJson)
        assertTrue(StorageContent(ByteArray(0), false).lines.isEmpty())
        val large = "a" + "я".repeat(1048576)
        val split = StorageContent(large.toByteArray(),false)
        assertFalse(split.singlePage)
        assertEquals(large, (0 until split.pageCount).joinToString("") { split.preview(it).single() })
    }

    @Test fun redemptionIsADateNotABoolean() {
        val item = sample().put("used","2026-12-01 01:02:03").put("used_by",43)
        val promo = item.promoRecord(now)
        assertTrue(promo.redeemed)
        assertEquals(43L, promo.usedBy)
        assertEquals("2026-12-01 01:02:03", promo.used)
        assertEquals("Использован", promo.state)
        assertEquals("Исчерпан", sample().promoRecord(now).state)
        val ordinary = sample().put("settings",JSONObject()).put("expire","2026-12-15 23:59:59")
        assertEquals("Истек", ordinary.promoRecord(now).state)
        assertFalse(ordinary.promoRecord(now).reusable)
        assertEquals("Неактивен", sample().put("settings","{\"status\":0}").promoRecord(now).state)
    }

    @Test fun historyChecksExactCodeAndOmitsRoot() {
        fun page(row: JSONObject) = JSONObject().put("items",2).put("data",JSONArray().put(row))
        val entries = promoHistory("DEMO_X") { params ->
            assertEquals("DEMO_X", JSONObject(params.getValue("filter")).getJSONObject("id").getString("="))
            if (params.getValue("offset")=="0") page(sample())
            else page(sample().put("user_id",67).put("used","2026-11-15 12:00:00").put("used_by",67)
                .put("settings",JSONObject().put("reusable",1).put("quantity",3)))
        }
        assertEquals(67L, entries.uses.single().user)
        assertEquals(42L, entries.original?.owner)
        assertEquals(0L, entries.original?.remaining)
        assertThrows(ConnectionIssue.Failure::class.java) {
            promoHistory("other") { page(sample()) }
        }
    }
}

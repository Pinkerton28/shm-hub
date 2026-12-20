package dev.pinkerton.shmhub

import org.junit.Assert.*
import org.junit.Test

class LibraryTest {
    private val author = demoCloud()
    private val path = "payment"
    private val id = author.local.links.getValue(path).id

    @Test fun shareIsIndependentOfPublicExecution() {
        val public = author.share(id, true, emptyMap())
        assertFalse(public.entries.getValue(id).latest.doc.meta.allowPublic)
        assertNotNull(public.select("luna").readable(id))
        val hidden = public.share(id, false, emptyMap())
        assertNull(hidden.select("luna").readable(id))
    }

    @Test fun importIsExplicitAndCanBeRevoked() {
        val luna = author.share(id, false, mapOf("luna" to Access.READ)).select("luna")
        assertThrows(IllegalArgumentException::class.java) {
            luna.importVersion(id, "1.0.1", "payment", false)
        }
        val copy = luna.importVersion(id, "1.0.1", "copy", false)
        assertEquals(author.local.doc(path), copy.local.doc("copy"))
        assertThrows(IllegalArgumentException::class.java) { copy.publishVersion("copy", "1.0.2", "") }
        assertThrows(IllegalArgumentException::class.java) { copy.share(id, true, emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { copy.deleteVersion(id, null) }
        val revoked = copy.select("atlas").share(id, false, emptyMap()).select("luna")
        assertNull(revoked.readable(id))
        assertEquals(copy.local.doc("copy"), revoked.local.doc("copy"))
        assertThrows(IllegalArgumentException::class.java) { revoked.importVersion(id, "1.0.0", "new", false) }
        val own = revoked.publishVersion("copy", "1.0.0", "", ownCopy = true)
        assertNotEquals(id, own.local.links.getValue("copy").id)
    }

    @Test fun editingSharedVersionDoesNotSilentlyOverwriteOriginal() {
        val luna = author.share(id, false, mapOf("luna" to Access.EDIT)).select("luna")
            .importVersion(id, "1.0.1", "copy", false)
        val edited = luna.withLocal(luna.local.write("copy", Document("Правка от получателя")))
            .publishVersion("copy", "1.0.2", "Проверка")
        val owner = edited.select("atlas")
        assertEquals(author.local.doc(path), owner.local.doc(path))
        assertTrue(owner.changed(path))
        assertThrows(IllegalArgumentException::class.java) { owner.publishVersion(path, "1.0.3", "") }
        val imported = owner.importVersion(id, "1.0.2", path, true)
        assertEquals("Правка от получателя", imported.local.doc(path).text)
        assertFalse(imported.changed(path))
    }

    @Test fun restoreThenSaveKeepsHistory() {
        val restored = author.importVersion(id, "1.0.0", path, true)
        assertEquals("Платеж получен.", restored.local.doc(path).text)
        assertEquals("1.0.0", restored.local.links.getValue(path).version)
        val saved = restored.publishVersion(path, "1.0.2", "Восстановление")
        val history = saved.entries.getValue(id).history
        assertEquals(listOf("1.0.2", "1.0.1", "1.0.0"), history.map { it.version })
        assertEquals(history.first().doc, history.last().doc)
        assertNotEquals(history.first().doc, history[1].doc)
    }

    @Test fun invalidPathsAndVersions() {
        for (invalid in listOf("", "a/b.tt", "../a", "a//b", "/a", "a|b"))
            assertFalse(validTemplatePath(invalid))
        assertTrue(validTemplatePath("отчеты/баланс_1"))
        for (number in listOf("1", "a.b.c", "1.0.1"))
            assertThrows(IllegalArgumentException::class.java) { author.publishVersion(path, number, "") }
        assertEquals("1.3.0", bump("1.2.9", 1))
        assertEquals("2.0.0", bump("1.2.9", 0))
    }

    @Test fun deletionDetachesImportsWithoutRemovingLocalContent() {
        val dual = author.share(id, false, mapOf("luna" to Access.READ)).select("luna")
            .importVersion(id, "1.0.1", "test", false).select("atlas")
        val deleted = dual.deleteVersion(id, null)
        assertFalse(id in deleted.entries)
        assertFalse("test" in deleted.select("luna").local.links)
        assertEquals(dual.local.doc(path), deleted.select("luna").local.doc("test"))
    }

    @Test fun formSettingsAndMetadataAreVersioned() {
        val key = "partners/partner_tiers_all"
        val updated = author.publishVersion(key, "1.0.0", "Форма")
        val ref = updated.local.links.getValue(key).id
        val luna = updated.share(ref, false, mapOf("luna" to Access.READ)).select("luna")
            .importVersion(ref, "1.0.0", key, false)
        val form = luna.local.doc(key).meta.fields
        assertEquals(3, form.size)
        assertEquals(4, form[0].options.size)
        assertEquals("false", form.last().initial)
        assertThrows(IllegalArgumentException::class.java) { Parameter("bad key", "Тест").check() }
    }

    @Test fun cloneIsIndependentAndLinkedRulesRemainValid() {
        assertThrows(IllegalArgumentException::class.java) { author.local.removeLocal(path) }
        val next = author.local.moveLocal(path, "clone", true)
        assertNull(next.links["clone"])
        assertEquals(author.local.doc(path), next.doc("clone"))
        assertTrue("sample" in next.moveLocal("clone", "sample", false).templates)
    }

    @Test fun paidDemoAndRating() {
        val purchased = author.buy(2)
        assertEquals(1380, purchased.account.balance)
        assertTrue(purchased.readable(2) != null)
        assertEquals(1500, purchased.select("luna").account.balance)
        assertThrows(IllegalArgumentException::class.java) { purchased.buy(2) }
        assertEquals(5, purchased.rate(2, 5).entries.getValue(2).ratings["atlas"])
        assertThrows(IllegalArgumentException::class.java) { author.rate(2, 5) }
        assertThrows(IllegalArgumentException::class.java) { author.copy(connected = false).buy(2) }
    }

    @Test fun diffAndRender() {
        assertEquals(listOf(" ", "-", "+", " "), compareLines("a\nb\nc", "a\nd\nc").map { it.mark })
        assertTrue(compareLines("a", "a").isEmpty())
        val text = renderDemo("{{# comment #}}{{ user.id }} {{ value }}", demo.user(40096), "200", mapOf("value" to "да"))
        assertEquals("40096 да", text)
    }

    @Test fun decimalRates() {
        val rate = rateWithAdjustment("90.15".toBigDecimal(), "Процентная надбавка", "10".toBigDecimal())
        assertEquals("99.1650", rate.toPlainString())
    }

    @Test fun removingFromMarketDoesNotRevokeExplicitGrants() {
        val link = author.local.links.getValue("partner_tiers")
        val market = author.share(link.id, true, mapOf("luna" to Access.EDIT),
            marketPath = "демо/новый_путь")
        val entry = market.entries.getValue(link.id)
        assertEquals("partner_tiers", entry.path)
        assertEquals("демо/новый_путь", entry.marketPath)
        assertEquals(2, entry.history.size)
        val hidden = market.unpublish(link.id)
        assertFalse(hidden.entries.getValue(link.id).public)
        assertTrue(hidden.select("luna").readable(link.id)!!.canEdit("luna"))
        assertNull(hidden.addAccount("demo123").readable(link.id))
        assertEquals(link, hidden.local.links.getValue("partner_tiers"))
        assertThrows(IllegalArgumentException::class.java) { market.select("luna").unpublish(link.id) }
        val stillPublic = market.share(link.id, true, emptyMap()).select("luna")
        assertNotNull(stillPublic.readable(link.id))
        assertFalse(stillPublic.readable(link.id)!!.canEdit("luna"))
    }

    @Test fun partnerExecutionFormChecksLevelsAndManualLimit() {
        val fields = author.local.doc("partner_tiers").meta.fields
        assertEquals(listOf("tiers_text", "manual_cap"), fields.map { it.key })
        val values = fields.associate { it.key to it.initial }
        assertEquals("5000", values["manual_cap"])
        checkPartnerFields(values)
        checkPartnerFields(values + ("manual_cap" to "0"))
        listOf("", "1 | 5 | Неверно", "0 | 110 | Неверно", "0 | 5 | А\n0 | 6 | Б").forEach { text ->
            assertThrows(IllegalArgumentException::class.java) {
                checkPartnerFields(values + ("tiers_text" to text))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkPartnerFields(values + ("manual_cap" to "-1"))
        }
    }

    @Test fun changingDemoAccountSeparatesCatalogAndLedger() {
        val billing = Billing(demo.users, demo.accounts, demo.payments, demo.tasks, demoLedger())
        billing.applyDemo(billing.order(40097, initialTariffs.first()))
        val id = billing.ledger.roots.first().id
        billing.cloud = billing.cloud.select("luna")
        assertFalse(billing.ledger.services.any { it.id == id })
        assertFalse("partner_tiers" in billing.directory.templates)
        billing.cloud = billing.cloud.select("atlas")
        assertEquals(id, billing.ledger.roots.first().id)
        assertTrue("partner_tiers" in billing.directory.templates)
    }
}

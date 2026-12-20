package dev.pinkerton.shmhub

import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    private val book = CatalogState()
    private val data = Billing(demo.users, demo.accounts, demo.payments, demo.tasks, demoLedger())

    @Test fun copyResetsOrderAndPrice() {
        val source = book.tariff(110)
        val clone = source.duplicate(book.nextId)
        assertFalse(clone.available)
        assertEquals(0.toBigDecimal(), clone.cost)
        assertTrue(clone.children.isEmpty())
        val edited = book.save(clone.copy(cost = 550.toBigDecimal(), children = listOf(111)))
        assertEquals(550.toBigDecimal(), edited.tariff(clone.id).cost)
        assertEquals(source, edited.tariff(110))
    }

    @Test fun rejectCyclesAndUnknownChildren() {
        assertThrows(IllegalArgumentException::class.java) {
            book.save(book.tariff(111).copy(composite = true, children = listOf(110)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            book.save(book.tariff(110).copy(children = listOf(888)))
        }
    }

    @Test fun editsAffectNewOrdersOnly() {
        val changed = book.tariff(110).copy(title = "Семейный плюс", cost = 425.toBigDecimal(), children = listOf(112))
        data.directory = book.save(changed)
        val result = data.order(40097, changed)
        assertEquals(425.toBigDecimal(), result.withdrawals.first().price)
        assertEquals("Семейный плюс", result.roots.first().name)
        assertEquals(112, result.childrenOf(result.roots.first().id).single().tariffId)
        assertEquals(3, result.childrenOf(2953).size)
        assertEquals("Семейный", result.service(2953).name)
    }

    @Test fun archiveAndRestoreKeepId() {
        val plan = book.tariff(101)
        data.directory = book.save(plan.copy(archived = true))
        assertFalse(plan in data.directory.active)
        assertThrows(IllegalArgumentException::class.java) { data.order(40097, plan) }
        data.directory = data.directory.save(plan)
        assertEquals(101, data.order(40097, plan).roots.first().tariffId)
    }

    @Test fun tariffOptions() {
        assertTrue(validPeriod("0.0712"))
        assertTrue(validPeriod("12"))
        assertFalse(validPeriod("0.0124"))
        assertFalse(validPeriod("0.32"))
        assertFalse(validPeriod("0"))
        assertTrue(book.tariff(110).copy(period = "0", next = 0).instant)
        assertThrows(IllegalArgumentException::class.java) { book.save(book.tariff(101).copy(bonusLimit = 101)) }
        assertThrows(IllegalArgumentException::class.java) {
            book.save(book.tariff(101).copy(fullRefund = true, noRefund = true))
        }
    }

    @Test fun autoGroupDependsOnEvent() {
        assertEquals(13, Trigger.entries.size)
        Trigger.entries.forEach {
            val rule = EventRule(5, "Тест", it)
            if (it == Trigger.CREATE || it == Trigger.NOT_ENOUGH_MONEY) {
                assertThrows(IllegalArgumentException::class.java) { book.save(rule) }
            } else assertEquals(rule, book.save(rule).events.last())
        }
    }

    @Test fun commandOnlyForSshAndSubjectOnlyForMail() {
        val ssh = EventRule(5, "Тест", Trigger.CREATE, group = 3, mode = ActionMode.COMMAND,
            command = "demo", template = "payment", subject = "Тема")
        val stored = book.save(ssh).events.last()
        assertTrue(stored.template.isEmpty() && stored.subject.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { book.save(ssh.copy(group = 2)) }
        val mail = book.save(ssh.copy(group = 2, mode = ActionMode.TEMPLATE)).events.last()
        assertEquals("Тема", mail.subject)
        assertTrue(mail.command.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { book.save(mail.copy(template = "")) }
    }

    @Test fun categoriesMatchPatternsAndPriorities() {
        val rule = EventRule(5, "Тест", Trigger.PAYMENT, category = "vpn-%", priority = 1)
        val changed = book.save(rule)
        assertEquals(listOf(5, 2), changed.related("vpn-one").map { it.id })
        assertEquals(listOf(2), changed.related("другая").map { it.id })
        assertThrows(IllegalArgumentException::class.java) { book.save(rule.copy(priority = 101)) }
    }

    @Test fun decimalPriceAndPeriodSurviveOrdering() {
        val plan = book.tariff(101).copy(cost = parseCost("219,95"), period = "0.0712")
        data.directory = book.save(plan)
        data.applyDemo(data.order(40097, plan))
        val charge = data.ledger.withdrawals.first()
        assertEquals("24.12.2026 02:32", charge.expires)
        assertEquals("219.95".toBigDecimal(), charge.total)
        assertEquals("530.05".toBigDecimal(), data.balance(40097))
        assertThrows(IllegalArgumentException::class.java) { parseCost("10.505") }
        assertFalse(validPeriod("120.1"))
    }

    @Test fun accountRestrictionsAndNextPlan() {
        val plan = book.tariff(115).copy(once = true, credit = true, next = 101, noAutoRenew = true)
        data.directory = book.save(plan)
        data.applyDemo(data.order(40098, plan))
        val order = data.ledger.roots.first()
        assertEquals(101, order.next)
        assertFalse(order.autoBill)
        assertEquals((-450).toBigDecimal(), data.balance(40098))
        assertThrows(IllegalArgumentException::class.java) { data.order(40098, plan) }
    }
}

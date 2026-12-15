package dev.pinkerton.shmhub

import org.junit.Assert.*
import org.junit.Test

class DemoOperationsTest {
    private val data = Billing(demo.users, demo.accounts, demo.payments, demo.tasks, demoLedger())
    private val basic = initialTariffs.first { it.id == 101 }
    private val family = initialTariffs.first { it.id == 110 }
    private val extended = initialTariffs.first { it.id == 115 }

    @Test fun orderDebitsOnlyPaidRoot() {
        data.applyDemo(data.order(40097, family))
        assertEquals(450.toBigDecimal(), data.balance(40097))
        val root = data.ledger.roots.first()
        assertEquals(3, data.ledger.childrenOf(root.id).size)
        assertEquals(1, data.ledger.chargesFor(root.id).size)
        assertEquals("16.01.2027", data.ledger.chargesFor(root.id).single().expires)
    }

    @Test fun unpaidOrderDoesNotCharge() {
        data.applyDemo(data.order(40096, basic))
        val order = data.ledger.roots.first()
        assertEquals(ServiceStatus.NOT_PAID, order.status)
        assertEquals(200.toBigDecimal(), data.balance(40096))
        data.applyDemo(data.ledger.changeStatus(order.id, ServiceStatus.REMOVED))
        assertTrue(data.ledger.findServices(order.id.toString(), IdFilter.ID).isEmpty())
        assertEquals(200.toBigDecimal(), data.balance(40096))
    }

    @Test fun blockingKeepsPaymentsAndChildrenTogether() {
        val blocked = data.ledger.changeStatus(2960, ServiceStatus.BLOCK)
        assertTrue(blocked.childrenOf(2960).all { it.status == ServiceStatus.BLOCK })
        assertEquals(data.ledger.withdrawals, blocked.withdrawals)
        val active = blocked.changeStatus(2960, ServiceStatus.ACTIVE)
        assertTrue(active.childrenOf(2960).all { it.status == ServiceStatus.ACTIVE })
        val removed = blocked.changeStatus(2960, ServiceStatus.REMOVED)
        assertTrue(removed.childrenOf(2960).isEmpty())
        assertEquals(600.toBigDecimal(), removed.withdrawal(3689).debit)
    }

    @Test fun activeOrderCannotBeRemoved() {
        assertThrows(IllegalArgumentException::class.java) {
            data.ledger.changeStatus(2960, ServiceStatus.REMOVED)
        }
    }

    @Test fun plannedChangePreservesCurrentTariffAndBalance() {
        val ledger = data.order(40097, extended, replace = 2964, mode = ChangeMode.LATER)
        assertEquals(115, ledger.service(2964).next)
        assertEquals(101, ledger.service(2964).tariffId)
        assertEquals(data.ledger.withdrawals, ledger.withdrawals)
        val configured = ledger.configure(2964, false, 0, "{}")
        assertFalse(configured.service(2964).autoBill)
        assertEquals(0, configured.service(2964).next)
    }

    @Test fun switchReusesUnpaidRecord() {
        val changed = data.order(40102, basic, replace = 2969)
        assertEquals(1, changed.chargesFor(2969).size)
        assertEquals(300.toBigDecimal(), changed.withdrawal(3686).debit)
        assertEquals(ServiceStatus.ACTIVE, changed.service(2969).status)
    }

    @Test fun partialPeriodIsExplicitAndBounded() {
        val changed = data.order(40099, extended, replace = 2960, mode = ChangeMode.PARTIAL)
        val charge = changed.chargesFor(2960).first()
        assertEquals(400.toBigDecimal(), charge.debit)
        assertEquals(27, charge.days)
        assertEquals("12.01.2027", charge.expires)
        assertFalse(changed.editable(changed.withdrawal(3689)))
        assertEquals("Семейный", changed.withdrawal(3689).tariffName)
        assertEquals(110, changed.withdrawal(3689).tariffId)
        assertEquals(115, changed.service(2960).tariffId)
        assertThrows(IllegalArgumentException::class.java) {
            data.order(40099, basic, replace = 2960, mode = ChangeMode.PARTIAL)
        }
    }

    @Test fun editsCheckDatesAndTotals() {
        val old = data.ledger.withdrawal(3687)
        val updated = old.copy(price = 400.toBigDecimal(), discount = 25, bonuses = 50)
        data.applyDemo(data.ledger.revise(updated))
        assertEquals(250.toBigDecimal(), data.ledger.withdrawal(3687).total)
        assertEquals(200.toBigDecimal(), data.balance(40101))
        assertThrows(IllegalArgumentException::class.java) { old.copy(bonuses = 301) }
        assertThrows(IllegalArgumentException::class.java) { data.ledger.revise(old.copy(charged = null)) }
        assertThrows(IllegalArgumentException::class.java) { data.ledger.revise(old.copy(expires = "01.01.2020")) }
    }
}

package dev.pinkerton.shmhub

import org.junit.Assert.*
import org.junit.Test

class ServiceLedgerTest {
    private val ledger = demo.ledger

    @Test fun compositeOrderHasSingleDebit() {
        val parent = ledger.servicesOf(40096).single()
        val children = ledger.childrenOf(parent.id)
        assertEquals(3, children.size)
        assertEquals(2, children.count { it.status == ServiceStatus.ACTIVE })
        assertEquals(2956, children.single { it.status == ServiceStatus.PROGRESS }.id)
        assertEquals(2956, demo.tasks.single { it.error }.serviceId)
        assertEquals(300.toBigDecimal(), ledger.chargesFor(parent.id).single().debit)
        assertTrue(children.all { ledger.chargesFor(it.id).isEmpty() })
        assertEquals(200.toBigDecimal(), demo.balance(40096))
    }

    @Test fun pendingEntryDoesNotReduceBalance() {
        val charge = ledger.withdrawal(3686)
        assertEquals(450.toBigDecimal(), charge.total)
        assertNull(charge.charged)
        assertEquals(0.toBigDecimal(), charge.debit)
        assertEquals(300.toBigDecimal(), demo.balance(40102))
    }

    @Test fun discountIsAppliedBeforeBonus() {
        val charge = ledger.withdrawal(3687)
        assertEquals(250.toBigDecimal(), charge.total)
        assertEquals(250.toBigDecimal(), charge.debit)
        assertEquals(200.toBigDecimal(), demo.balance(40101))
    }

    @Test fun multipleOrdersAndPaymentsRemainIndependent() {
        assertEquals(8, ledger.roots.size)
        assertEquals(2, ledger.servicesOf(40097).size)
        assertEquals(2, ledger.withdrawalsOf(40097).size)
        assertEquals(750.toBigDecimal(), demo.balance(40097))
        assertEquals(900.toBigDecimal(), ledger.withdrawal(3691).total)
    }

    @Test fun filtersUseExactIds() {
        assertEquals(2956, ledger.findServices("2956", IdFilter.ID).single().id)
        assertEquals(2, ledger.findServices("110", IdFilter.SERVICE).size)
        assertEquals(2, ledger.findWithdrawals("40097", IdFilter.USER).size)
        assertEquals(3686, ledger.findWithdrawals("2969", IdFilter.SERVICE).single().id)
        assertEquals(2969, ledger.findWithdrawals("3686", IdFilter.ID).single().serviceId)
        assertTrue(ledger.findWithdrawals("2969", IdFilter.ID).isEmpty())
        assertTrue(ledger.findServices("4009", IdFilter.USER).isEmpty())
        assertTrue(ledger.findServices("999999999999999", IdFilter.ID).isEmpty())
    }

    @Test fun panelLinksToPinnedSection() {
        val panel = defaultPanel.replaceSlot(0, withdrawalsPage).replaceSlot(3, servicesPage)
        assertEquals(usersPage, panelSelection("withdrawal:3692", defaultPanel))
        assertEquals(servicesPage, panelSelection("service:2956", panel))
        assertEquals(withdrawalsPage, panelSelection("withdrawal:3692", panel))
    }

    @Test(expected = IllegalArgumentException::class)
    fun childCannotBelongToDifferentUser() {
        val root = ledger.service(2953)
        ServiceLedger(listOf(root, ledger.service(2956).copy(userId = root.userId + 1)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectCycles() {
        val root = ledger.service(2953)
        ServiceLedger(listOf(root.copy(parentId = root.id)))
    }
}

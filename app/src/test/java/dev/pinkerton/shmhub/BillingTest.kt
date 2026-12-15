package dev.pinkerton.shmhub

import org.junit.Assert.*
import org.junit.Test

class BillingTest {
    @Test fun lookupUsesAccountOwner() {
        for (query in listOf("810042701", "VLASOVA@example.test", "#40096", "@vlasova", "власова")) {
            assertEquals(40096, demo.find(query).single().id)
        }
        assertTrue(demo.find("999999999").isEmpty())
    }

    @Test fun accountsAreSeparate() {
        assertEquals(17, demo.accounts.size)
        assertEquals(4, demo.accountsOf(40096).size)
        demo.users.forEach { user ->
            val owner = demo.accountsOf(user.id)
            assertEquals(1, owner.count { it.primary })
            assertTrue(owner.all { it.userId == user.id })
        }
    }

    @Test fun paymentsAndBalance() {
        assertEquals(200.toBigDecimal(), demo.balance(40096))
        assertEquals(1700, demo.totals(16..16).single())
        assertEquals(4600, demo.totals(10..16).sum())
    }

    @Test fun panelKeepsUniqueDestinations() {
        assertEquals(listOf(tasksPage, usersPage, payPage, homePage),
            defaultPanel.replaceSlot(0, tasksPage))
        assertEquals(accountsPage, defaultPanel.replaceSlot(1, accountsPage)[1])
        assertEquals(defaultPanel, defaultPanel.replaceSlot(2, menuPage))
        assertEquals(defaultPanel, listOf("Удаленный раздел").panelOrDefault())
        assertEquals(defaultPanel, List(4) { homePage }.panelOrDefault())
    }

    @Test fun menuKeepsHierarchy() {
        assertEquals(25, sections.sumOf { it.children.size.coerceAtLeast(1) })
        assertTrue("Сервера/Группы" in destinations)
        assertTrue("Пользователи/Группы" in destinations)
        assertEquals(10, sections.single { it.title == usersPage }.children.size)
    }

    @Test fun panelTracksDestinationAndFallback() {
        assertEquals(usersPage, panelSelection(profilesPage, defaultPanel))
        assertEquals(usersPage, panelSelection("account:2", defaultPanel))
        assertEquals(tasksPage, panelSelection("job:8124", defaultPanel))
        assertEquals(payPage, panelSelection("payment:0", defaultPanel))
        val custom = defaultPanel.replaceSlot(1, accountsPage)
        assertEquals(accountsPage, panelSelection("owned:40096", custom))
        assertEquals(menuPage, panelSelection(profilesPage, custom))
        assertEquals(profilesPage, panelSelection(profilesPage, custom.replaceSlot(0, profilesPage)))
    }

    @Test fun groupLabelsDistinguishOwners() {
        assertEquals("Пользователи\nГруппы", panelLabel("Пользователи/Группы"))
        assertEquals("Сервера\nГруппы", panelLabel("Сервера/Группы"))
        assertEquals("Персональные данные", panelLabel("Пользователи/Персональные данные"))
        assertEquals("Платежи", panelLabel(payPage))
    }

    @Test fun everyDestinationHasItsOwnIcon() {
        val pages = destinations + cloudPages.map { "SHM Cloud/$it" } + listOf(menuPage, panelPage)
        val resources = pages.map(::iconForRoute)
        assertFalse(resources.contains(0))
        assertEquals(pages.size, resources.distinct().size)
    }

    @Test fun paymentsByOwnerUseExactShmId() {
        assertEquals(listOf(9308, 9302), demo.findPayments("40097").map { it.id })
        assertTrue(demo.findPayments("4009").isEmpty())
        assertTrue(demo.findPayments("810042701").isEmpty())
        assertTrue(demo.findPayments("Анна").isEmpty())
        assertEquals(demo.payments, demo.findPayments("", IdFilter.ID))
        assertTrue(demo.findPayments("9999999999999999999").isEmpty())
    }

    @Test fun paymentAndOwnerIdsDoNotCollide() {
        val first = Payment(81, 73, 0, 16, "14:28", "СБП")
        val second = first.copy(id = 73, userId = 81, amount = -3500)
        val data = Billing(emptyList(), emptyList(), listOf(first, second), emptyList())
        assertEquals(listOf(first), data.findPayments("73"))
        assertEquals(listOf(second), data.findPayments("73", IdFilter.ID))
        assertEquals(second, data.payment(73))
        assertEquals("0 ₽", first.signedAmount())
        assertEquals((-3500).rubles(), second.signedAmount())
    }
}

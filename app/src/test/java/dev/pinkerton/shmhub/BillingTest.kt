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
        assertEquals(200, demo.balance(40096))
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
}

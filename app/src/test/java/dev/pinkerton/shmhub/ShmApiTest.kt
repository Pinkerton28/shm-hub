package dev.pinkerton.shmhub

import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ShmApiTest {
    private val adminOrigin = "https://admin.example.net"
    private val admin = serverAddress(adminOrigin)
    private val auth = "https://auth.example.net"
    private val redirect = "?redirect_uri=https%3A%2F%2Fadmin.example.net%2Fshm%2Fv1%2Fsystem%2Fadmin%2Fauth"

    @Test fun gateIsOnlyTheExpectedHttpsLogin() {
        assertEquals(auth, verifiedRedirect(admin, "$auth/login$redirect")?.origin())
        listOf(
            "http://auth.example.net/login", "$auth.example.org/login",
            "$auth@elsewhere.test/login", "$auth/settings", "not a url"
        ).forEach { assertNull(verifiedRedirect(admin, it + redirect)) }
        assertNull(verifiedRedirect(admin, "$auth/login?redirect_uri=https://example.com"))
        assertNull(verifiedRedirect(admin, "$auth/login"))
    }

    @Test fun discoversCustomLoginHostFromPanelRedirect() {
        val panel = serverAddress("billing.example.org")
        val expected = "https://access.team.example.org"
        val target = "?redirect_uri=https%3A%2F%2Fbilling.example.org%2F"
        assertEquals(expected, verifiedRedirect(panel, "$expected/login$target")?.origin())
        assertNull(verifiedRedirect(panel, "https://access.example.com/login$target"))
        assertNull(verifiedRedirect(panel, "$expected/login$redirect"))
        assertNull(verifiedRedirect(panel, "http://access.team.example.org/login$target"))
        assertNull(verifiedRedirect(panel, "/login"))
    }

    @Test fun configuredImagesResolveAgainstTheDiscoveredGate() {
        val origin = serverAddress("sign-in.example.org")
        assertEquals("https://sign-in.example.org/background.jpg", backgroundUrl(origin, "/background.jpg").toString())
        assertEquals("https://cdn.example.org/image.jpg", backgroundUrl(origin, "https://cdn.example.org/image.jpg").toString())
        listOf("", "http://example.org/bg.jpg", "file:///test", "https://user@example.org/img").forEach {
            assertNull(backgroundUrl(origin, it))
        }
    }

    @Test fun cleanAddressOnly() {
        assertEquals(admin, serverAddress("admin.example.net/"))
        listOf("", "http://example.test", "https://admin@example.test", "https://example.test/api",
            "https://example.test?test=1").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { serverAddress(value) }
        }
    }

    @Test fun queryIsEncodedInsideAdminApi() {
        val url = endpointUrl(admin, Endpoint.SEARCH, mapOf("text" to "Анна & + #?"))
        assertTrue(url.startsWith("$adminOrigin/shm/v1/admin/user/search?text="))
        assertFalse(url.contains("&"))
        assertFalse(url.contains("#"))
        assertTrue(url.contains("%2B"))
        assertEquals("$adminOrigin/shm/admin/mail_test.cgi",endpointUrl(admin,Endpoint.MAIL_TEST))
        assertEquals("$adminOrigin/shm/v1/admin/transport/ssh/test",endpointUrl(admin,Endpoint.SSH_TEST))
        assertEquals("$adminOrigin/shm/v1/admin/transport/ssh/init",endpointUrl(admin,Endpoint.SSH_INIT))
        assertEquals("$adminOrigin/shm/v1/admin/server/identity/generate",endpointUrl(admin,Endpoint.GENERATE_KEY))
        assertEquals("$adminOrigin/shm/user/logout.cgi",endpointUrl(admin,Endpoint.LOGOUT))
        assertEquals("$adminOrigin/shm/v1/user",endpointUrl(admin,Endpoint.CURRENT_USER))
        val publicAndBase = setOf("template","config.js","version.json","admin/system/version","swagger.json","swagger_admin.json",
            "company","user/logout.cgi","user",
            "admin/cloud/user/auth",
            "admin/cloud/user/email",
            "admin/cloud/user/passwd/reset/code",
            "admin/cloud/user/passwd/reset/code/verify",
            "admin/cloud/paysystems",
            "admin/cloud/proxy/service/sub/list",
            "admin/cloud/proxy/service/sub/reg",
            "admin/cloud/proxy/service/sub/renewal",
            "admin/cloud/proxy/service/paysystems/order",
            "admin/config/pay_systems",
            "admin/topology/cache/clear",
            "admin/template-rename",
            "admin/template-favorites",
            "admin/template-execute",
            "admin/cloud/template/save",
            "admin/cloud/template/identity",
            "admin/cloud/template/share",
            "admin/cloud/template/public/unpublish",
            "admin/cloud/template/public/vote",
            "admin/cloud/template/tracking",
            "admin/cloud/template/delete",
            "admin/cloud/template/delete-all",
            "user/otp/setup","user/passkey/register","admin/config/telegram",
            "telegram/send_message","telegram/get_updates","telegram/set_webhook","telegram/delete_webhook",
            "admin/spool/manual/pause","admin/spool/manual/resume",
            "admin/spool/manual/retry","admin/spool/manual/success","admin/spool/queues/pause",
            "admin/spool/queues/resume","admin/spool/queues/delete","admin/mail_test.cgi","admin/transport/ssh/test",
            "admin/transport/ssh/init","admin/server/identity/generate",
            "system/admin/auth", "user/auth", "user/auth/passkey", "admin/user", "admin/user/search",
            "admin/user/pay", "admin/user/service/statuses", "admin/cloud/template/import", "admin/user/service/spool", "admin/service/children",
            "admin/spool/statuses", "admin/console.cgi", "system/locations", "admin/system/locations",
            "user/otp", "user/passkey", "user/password-auth", "admin/user/payment",
            "admin/user/passwd", "admin/user/session", "admin/config/cli","admin/service/order",
            "admin/user/service/stop","admin/user/service/activate","admin/user/service/change")
        assertEquals(publicAndBase + ReadSection.entries.map { it.endpoint.path },
            Endpoint.entries.map { it.path }.toSet())
    }

    @Test fun paymentIdsAreNeverInterchanged() {
        assertEquals("""{"user_id":"123"}""", paymentFilter("123", true))
        assertEquals("""{"id":"123"}""", paymentFilter("123", false))
        listOf("", "a", "1.5", "-1", "3 4").forEach {
            assertThrows(IllegalArgumentException::class.java) { paymentFilter(it, true) }
        }
    }

    @Test fun weeklyWindowHasSevenMoscowDatesAndSignedAmounts() {
        val today = LocalDate.of(2026, 12, 16)
        fun p(date: String, amount: String, system: String) =
            ShmPayment(1, 2, amount.toBigDecimal(), date, system)
        val totals = dailyTotals(listOf(
            p("2026-12-10 15:00:00", "100.45", "test"),
            p("2026-12-10T18:00:00", "-50.25", "test"),
            p("2026-12-16", "10", "manual"),
            p("2026-12-16", "230", "0"),
            p("2026-12-09", "100", "test")
        ), today)
        assertEquals(7, totals.size)
        assertEquals(BigDecimal("50.20"), totals.values.reduce(BigDecimal::add))
        assertEquals(BigDecimal.ZERO, totals[today])
    }

    @Test fun liveRoutesAreRestrictedToReadOnlyData() {
        assertEquals(ReadPage.HOME, readPage(homePage))
        assertEquals(ReadPage.USERS, readPage(usersPage))
        assertEquals(ReadPage.USERS, readPage(profilesPage))
        assertEquals(ReadPage.PAYMENTS, readPage(payPage))
        assertEquals(setOf(homePage, usersPage, profilesPage, payPage),
            destinations.filter { readPage(it) != null }.toSet())
        assertTrue(connectedRoutes.containsAll(destinations))
        assertTrue(destinations.all { readPage(it) != null || remoteSection(it) != null })
        assertTrue(listOf(menuPage, panelPage).all { it in connectedRoutes })
        assertEquals(ReadSection.JOBS, remoteSection(tasksPage))
        listOf(tasksPage, servicesPage, libraryPage, cloudPage, "payment:9309", "user:40096").forEach {
            assertNull(readPage(it))
        }
    }

    @Test fun emptyAndNegativeWeekDoesNotInventIncome() {
        val today = LocalDate.of(2026, 12, 16)
        val empty = dailyTotals(emptyList(), today)
        assertEquals(7, empty.size)
        assertTrue(empty.values.all { it.signum() == 0 })
        val debit = ShmPayment(1, 2, BigDecimal("-50.50"), "2026-12-14", "test")
        val signed = dailyTotals(listOf(debit), today)
        assertEquals(BigDecimal("-50.50"), signed[today.minusDays(2)])
    }
}

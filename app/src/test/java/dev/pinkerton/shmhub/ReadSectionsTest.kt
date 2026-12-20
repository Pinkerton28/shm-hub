package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadSectionsTest {
    private fun rows(section: ReadSection, text: String) = readResponse(ReadQuery(section), JSONObject(text)).rows

    @Test fun listOfPermittedPathsIsClosed() {
        val allowed = """
            user/accounts user/group user/profile user/service user/service/withdraw user/bonus
            storage/manage promo service service/event server server/group server/identity
            spool/queues spool spool/history template config logs/api analytics topology
            cloud/user cloud/proxy/service/sub/get cloud/proxy/service/paysystems/list cloud/currencies
            cloud/template/share/list cloud/template/public/list cloud/template/own-list cloud/template/info
        """.trim().split(Regex("\\s+")).map { "admin/$it" }.toSet()
        assertEquals(allowed, ReadSection.entries.map { it.endpoint.path }.toSet())
        assertFalse(ReadSection.entries.any { it.endpoint == Endpoint.LOGIN })
        for (section in ReadSection.entries) {
            if (section == ReadSection.VERSIONS) continue
            assertTrue(ReadQuery(section).parameters().keys.none { it in setOf("refresh", "no_cache", "action") })
        }
    }

    @Test fun queryDoesNotAcceptArbitraryParameters() {
        assertThrows(IllegalArgumentException::class.java) {
            ReadQuery(ReadSection.TEMPLATES, "action", "run").parameters()
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReadQuery(ReadSection.MARKET, path = "../unknown").parameters()
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReadQuery(ReadSection.VERSIONS, value = "abc").parameters()
        }
        val parent = ReadQuery(ReadSection.SERVICES, "parent", "2953")
        assertEquals("2953", parent.parameters()["parent"])
        val uid = ReadQuery(ReadSection.WITHDRAWALS, "user_id", "40096")
        assertEquals("40096", JSONObject(uid.parameters().getValue("filter")).getString("user_id"))
    }

    @Test fun hiddenDataIsNotRetained() {
        val hidden = "never-display-this"
        for ((section, body) in listOf(
            ReadSection.CONFIG to """{"key":"telegram","value":{"token":"$hidden"}}""",
            ReadSection.SERVERS to """{"name":"test","settings":{"password":"$hidden"}}""",
            ReadSection.KEYS to """{"id":2,"public_key":"$hidden","private_key":"$hidden"}""",
            ReadSection.ACCOUNTS to """{"type":"token","login":"$hidden","user_id":3}""",
            ReadSection.LOGS to """{"url":"/admin/user?$hidden","args":"$hidden","response_error":"$hidden"}""",
            ReadSection.TEMPLATES to """{"id":"test","data":"token = $hidden"}""",
            ReadSection.JOBS to """{"id":2,"response":"$hidden","settings":{"cmd":"$hidden"}}"""
        )) {
            assertFalse(section.title, rows(section, """{"data":[$body]}""").toString().contains(hidden))
        }
    }

    @Test fun readsLinksByOwnerAndService() {
        val row = rows(ReadSection.JOBS, """
            {"data":[{"id":12,"user_id":9,"event":{"name":"CREATE"},"status":"FAIL",
            "settings":{"user_service_id":100}}]}
        """).single()
        assertTrue(row.problem)
        assertEquals(9L, row.userId)
        assertTrue(row.links.any { it.second.field == "user_service_id" && it.second.value == "100" })
        val wd = rows(ReadSection.WITHDRAWALS, """
            {"data":[{"withdraw_id":2,"user_id":9,"user_service_id":100,"total":"12.50","withdraw_date":null}]}
        """).single()
        assertTrue(wd.note.contains("Не списано"))
    }

    @Test fun cloudVersionListAndMarket() {
        val item = rows(ReadSection.SHARED, """
            {"data":[{"templates":[{"template_id":"10000000-0000-0000-0000-000000000001",
            "path":"reports/one","owner_id":5,"meta":{"version":"1.0.0"}}]}]}
        """).single()
        assertEquals("reports/one", item.title)
        assertEquals("5", item.links.single().second.parameters()["owner_id"])
        assertEquals("v1.0.1", rows(ReadSection.VERSIONS,
            """{"versions":[{"version":"1.0.1","author_login":"atlas"}]}""").single().title)
        assertEquals("USD", rows(ReadSection.CURRENCIES,
            """{"usd":{"currency":"USD","value":"90.12"}}""").single().title)
    }

    @Test fun topologyContainsEdgesButNoRawContent() {
        val result = rows(ReadSection.TOPOLOGY, """
            {"nodes":[{"uid":"s","title":"A","content":"hidden"},{"uid":"t","title":"B"}],
             "edges":[{"source":"s","target":"t","label":"run"}]}
        """)
        assertEquals("B", result.first().fields.single().second)
        assertEquals("A", result.last().fields.single().second)
        assertFalse(result.toString().contains("hidden"))
    }

    @Test fun analyticsReadBothPeriodsAndSnapshot() {
        val data = rows(ReadSection.ANALYTICS, """
            {"data":[{"overview":{"total_users":10},"revenue":{"total_revenue":"500.00"},
            "revenue_timeline":[{"day":"2026-12-16","revenue":500}]}]}
        """)
        assertTrue(data.any { it.title == "Выручка" && it.value == "500.00" })
        assertTrue(data.any { it.title == "2026-12-16" })
    }
}

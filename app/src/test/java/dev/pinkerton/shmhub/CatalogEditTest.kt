package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogEditTest {
    private val plan = mapOf("name" to "Связь","cost" to "0,25","period" to "0.0102")
    private val event = mapOf("name" to "payment","title" to "Оплата","category" to "%","server_gid" to "0")
    private fun create(v: Map<String,String>) = CatalogChange(CardKind.TARIFF,CatalogAction.CREATE,null,v)
    private fun rule(v: Map<String,String>) = CatalogChange(CardKind.EVENT,CatalogAction.CREATE,null,v)

    @Test fun billingOptions() {
        val body = create(plan + ("instant" to "1") + ("limit_bonus_percent" to "0")).body(null)!!
        assertEquals(0,body.getInt("period"))
        assertEquals(-1,body.getInt("next"))
        assertEquals(0.25,body.getDouble("cost"),0.0)
        assertEquals(0,body.getJSONObject("config").getInt("limit_bonus_percent"))
        assertThrows(IllegalArgumentException::class.java) {
            create(plan + ("no_money_back" to "1") + ("allow_return_full_wd" to "1"))
        }
        assertThrows(IllegalArgumentException::class.java) { create(plan + ("limit_bonus_percent" to "101")) }
    }

    @Test fun copyAndRestore() {
        val row = JSONObject("""{"service_id":8,"config":{"token":"old","test":1}}""")
        val source = CatalogSource(CardKind.TARIFF,row)
        val copy = CatalogChange(CardKind.TARIFF,CatalogAction.COPY,source,plan,"""{"token":"Скрыто","test":2}""")
        val body = copy.body(row)!!
        assertFalse(body.has("service_id"))
        assertEquals("old",body.getJSONObject("config").getString("token"))
        assertEquals(2,body.getJSONObject("config").getInt("test"))
        assertThrows(IllegalArgumentException::class.java) { CatalogChange(CardKind.TARIFF,CatalogAction.RESTORE,source) }
        val deleted = CatalogSource(CardKind.TARIFF,row.put("deleted",1))
        val restore = CatalogChange(CardKind.TARIFF,CatalogAction.RESTORE,deleted).body(row)!!
        assertEquals(2,restore.length())
        assertEquals(0,restore.getInt("deleted"))
    }

    @Test fun eventValidation() {
        for (name in listOf("create","not_enough_money","unknown"))
            assertThrows(IllegalArgumentException::class.java) { rule(event + ("name" to name)) }
        for (mode in listOf("TEMPLATE","COMMAND"))
            assertThrows(IllegalArgumentException::class.java) { rule(event + ("mode" to mode)) }
        for (priority in listOf("0","101","bad"))
            assertThrows(IllegalArgumentException::class.java) { rule(event + ("prio" to priority)) }
        assertEquals("registered",rule(event + ("name" to "registered")).body(null)!!.getString("name"))
    }

    @Test fun repeatedChildrenAndCycles() {
        val row = JSONObject("""{"service_id":4,"children":[]}""")
        val source = CatalogSource(CardKind.TARIFF,row)
        val command = CatalogChange(CardKind.TARIFF,CatalogAction.CHILDREN,source,children=listOf(5,5))
        assertEquals(2,command.body(row)!!.getJSONArray("children").length())
        val gateway = CatalogGateway({ _,query ->
            if ("filter" in query) JSONObject("""{"data":[$row]}""")
            else JSONObject("""{"data":[{"service_id":5,"children":[4]}]}""")
        },{ _,_ -> error("Запись недопустима") })
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(command) }
        assertThrows(ConnectionIssue.Failure::class.java) { command.claim() }
    }

    @Test fun staleEvent() {
        val source = CatalogSource(CardKind.EVENT,JSONObject("""{"id":2,"title":"Исходное"}"""))
        val command = CatalogChange(CardKind.EVENT,CatalogAction.DELETE,source)
        val gateway = CatalogGateway({ _,_ -> JSONObject("""{"data":[{"id":2,"title":"Изменено"}]}""") },
            { _,_ -> error("Запись недопустима") })
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(command) }
    }
}

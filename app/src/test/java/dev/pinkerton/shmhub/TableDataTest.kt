package dev.pinkerton.shmhub

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TableDataTest {
    private val users=TableSource(Endpoint.USERS)
    private fun section(value:ReadSection)=TableSource(value.endpoint,ReadQuery(value))
    private fun page(vararg rows:JSONObject)=JSONObject().put("items",rows.size).put("data",JSONArray(rows.toList()))

    @Test fun schemasMatchInventory() {
        assertEquals(20,tableSchemas.size)
        assertEquals(190,tableSchemas.values.sumOf { it.size })
        tableSchemas.values.forEach { cols ->
            assertTrue(cols.any { it.visible })
            assertEquals(cols.size,cols.map { it.key }.distinct().size)
            assertFalse(cols.any { it.key=="password" })
        }
        assertEquals(21,users.columns.size)
    }

    @Test fun layoutRoundtripAndReset() {
        val standard=GridLayout.read(users.columns,null)
        val edited=standard.copy(order=standard.order.reversed(),visible=setOf("user_id","bonus"),
            widths=mapOf("bonus" to 230))
        val restored=GridLayout.read(users.columns,edited.encode())
        assertEquals(edited.order,restored.order)
        assertEquals(edited.visible,restored.visible)
        assertEquals(230,restored.widths["bonus"])
        assertEquals(standard,GridLayout.read(users.columns,"password:1:100"))
        assertEquals(400,GridLayout.read(users.columns,"user_id:1:900").widths["user_id"])
    }

    @Test fun filtersMergeAndEscape() {
        val options=GridOptions(filters=mapOf("full_name" to "Анна_%","block" to "1"))
        val filter=JSONObject(options.parameters(users).getValue("filter"))
        assertEquals("1",filter.getJSONObject("block").getString("="))
        assertEquals(searchPattern("Анна_%"),filter.getJSONObject("full_name").getString("-like"))
        val exact=JSONObject(options.copy(exact=true).parameters(users).getValue("filter"))
        assertEquals("Анна_%",exact.getJSONObject("full_name").getString("="))
        val jobs=section(ReadSection.JOBS)
        val nested=GridOptions(filters=mapOf("event_name" to "create","event_title" to "Тест"))
        val event=JSONObject(nested.parameters(jobs).getValue("filter")).getJSONObject("event")
        assertEquals("%CREATE%",event.getJSONObject("name").getString("-like"))
        assertTrue(event.has("title"))
        assertThrows(IllegalArgumentException::class.java) {
            nested.copy(filters=nested.filters+("event" to "abc")).parameters(jobs)
        }
    }

    @Test fun sortCyclesAndRejectsUnknownColumns() {
        val first=GridOptions(offset=50).order("balance")
        assertEquals(0,first.offset)
        assertEquals("asc",first.parameters(users)["sort_direction"])
        assertEquals("desc",first.order("balance").parameters(users)["sort_direction"])
        assertEquals("",first.order("balance").order("balance").sort)
        for (key in listOf("password","settings","?")) assertThrows(IllegalArgumentException::class.java) {
            first.order(key).parameters(users)
        }
        assertThrows(IllegalArgumentException::class.java) { GridOptions(size=19).parameters(users) }
    }

    @Test fun userScopeCannotBeReplaced() {
        val fixed=TableSource(Endpoint.PAYMENTS,owner=42)
        val filter=JSONObject(GridOptions(filters=mapOf("money" to "20")).parameters(fixed).getValue("filter"))
        assertEquals(42,filter.getLong("user_id"))
        assertThrows(IllegalArgumentException::class.java) { GridOptions(filters=mapOf("user_id" to "7")).parameters(fixed) }
        assertThrows(ConnectionIssue.Failure::class.java) {
            runBlocking { gridPage(fixed,GridOptions()) { _,_ -> page(JSONObject().put("user_id",43)) } }
        }
    }

    @Test fun phoneCalculatedOverEveryPage() = runBlocking {
        val options=GridOptions("phone",filters=mapOf("phone" to "77"),size=50,offset=50)
        val offsets=mutableListOf<Int>()
        val result=gridPage(users,options) { _,q ->
            assertFalse("filter" in q)
            assertNotEquals("phone",q["sort_field"])
            val start=q.getValue("offset").toInt()
            offsets+=start
            val data=JSONArray()
            for (i in start until minOf(start+100,150))
                data.put(JSONObject().put("user_id",i+1).put("phone",if (i<30) "123" else "77${300-i}"))
            JSONObject().put("items",150).put("data",data)
        }
        assertEquals(listOf(0,100),offsets)
        assertEquals(120,result.total)
        assertEquals(50,result.lines.size)
        assertEquals("user:100",result.lines.first().route)
    }

    @Test fun noTokenOrPasswordInCells() = runBlocking {
        val account=JSONObject("""{"type":"token","user_id":42,"login":"sensitive","settings":{"token":"sensitive"}}""")
        val item=gridPage(section(ReadSection.ACCOUNTS),GridOptions()) { _,_ -> page(account) }.lines.single()
        assertFalse(item.cells.values.any { it.contains("sensitive") })
        val config=JSONObject("""{"key":"telegram","value":{"bot":{"secret":"sensitive"}}}""")
        val detail=gridPage(TableSource(Endpoint.CONFIG),GridOptions()) { _,_ -> page(config) }.lines.single()
        assertFalse(detail.cells.values.any { it.contains("sensitive") })
        val profile=JSONObject("""{"user_id":42,"password":"sensitive","settings":{"password":"sensitive"},"dogovor":"AB"}""")
        val cells=gridPage(users,GridOptions()) { _,_ -> page(profile) }.lines.single().cells
        assertEquals("AB",cells["dogovor"])
        assertFalse(cells.values.any { it.contains("sensitive") })
    }
}

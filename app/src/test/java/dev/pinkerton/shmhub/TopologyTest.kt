package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TopologyTest {
    private val raw = JSONObject("""{
        "nodes":[{"uid":"cat","type":"category","meta":{"services":[{"service_id":42,"name":"Семейный"}]}},
            {"uid":"event","type":"event","key":"create","title":"Создание"},
            {"uid":"bot","type":"bot","title":"Бот"},
            {"uid":"tpl","type":"template","content":"СОЗДАНИЕ"},{"uid":"next","type":"template"}],
        "edges":[{"source":"cat","target":"event"},{"source":"event","target":"tpl"},
            {"source":"bot","target":"tpl"},{"source":"tpl","target":"next"},{"source":"next","target":"tpl"},
            {"source":"tpl","target":"missing"}],"errors":{"next":"Ошибка разбора"}}""")
    private val graph = TopologyGraph(raw)
    private fun response(row:JSONObject) = JSONObject().put("data",JSONArray().put(row))

    @Test fun directionalChainHandlesCyclesAndLayers() {
        assertEquals(5,graph.edges.size)
        assertEquals(setOf("event","cat","tpl","next"),graph.chain("event",graph.nodes.keys))
        assertEquals(setOf("event","cat"),graph.chain("event",graph.nodes.keys - "tpl"))
        assertTrue(graph.errors.has("next"))
    }

    @Test fun searchRanksTitlesAndFindsServices() {
        assertEquals(listOf("event","tpl"),graph.search("создание",graph.nodes.keys).map { it.first.uid })
        assertEquals("cat",graph.search("семей",graph.nodes.keys).single().first.uid)
        assertTrue(graph.search("42",graph.nodes.keys - "cat").isEmpty())
    }

    @Test fun deterministicLayoutPreservesManualPositions() {
        val placed = graph.arrange()
        assertEquals(graph.nodes.keys,placed.keys)
        assertEquals(placed,graph.arrange())
        val partial = graph.arrange(mapOf("bot" to placed.getValue("cat"),"gone" to NodePosition(-3f,1f)))
        assertEquals(graph.nodes.keys,partial.keys)
        assertEquals(placed["cat"],partial["bot"])
        assertEquals(placed.size,partial.values.distinct().size)
    }

    @Test fun layoutPreservesOtherScopesAndRejectsStaleDraft() {
        val row = JSONObject("""{"name":"topology_layout","user_id":1,"settings":{"json":1}}""")
        val stored = JSONObject("""{"version":1,"scopes":{"all":{"tpl":{"x":-5.5,"y":1}},"payment":{"a":{"x":1,"y":2}}}}""")
        var saved:JSONObject? = null
        val gateway = DiagramGateway({ endpoint,_ -> if (endpoint==Endpoint.TOPOLOGY) response(raw) else response(row) },
            { StorageContent(stored.toString().toByteArray(),true) },
            { cmd ->
                assertEquals(1L,cmd.user)
                assertEquals("POST",cmd.method)
                saved = JSONObject(cmd.content)
                "ok"
            },{ error("Не запрошено") })
        val scope = gateway.load("").scope!!
        val change = DiagramChange(DiagramAction.SAVE,"",LayoutDraft(configVersion(scope),graph.arrange(layoutPositions(scope))))
        gateway.apply(change)
        assertTrue(saved!!.getJSONObject("scopes").has("payment"))
        assertEquals(-5.5f,layoutPositions(saved!!.getJSONObject("scopes").getJSONObject("all")).getValue("tpl").x)
        stored.getJSONObject("scopes").put("all",JSONObject())
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(change) }
    }

    @Test fun brokenLayoutStillAllowsGraphAndClearNeedsConfirmation() {
        val gateway = DiagramGateway({ endpoint,_ -> if (endpoint==Endpoint.TOPOLOGY) raw else JSONObject() },
            { error("Не запрошено") },{ error("Запись недопустима") },{ response(JSONObject().put("success",1).put("keys_cleared",2)) })
        val data = gateway.load("create")
        assertNull(data.scope)
        assertEquals(5,data.graph.nodes.size)
        assertTrue(gateway.apply(DiagramChange(DiagramAction.CLEAR,"")).contains("2"))
    }
}

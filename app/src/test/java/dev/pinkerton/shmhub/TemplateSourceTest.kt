package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TemplateSourceTest {
    private val id = "12345678-1234-1234-1234-123456789abc"
    private val hash = "a".repeat(64)
    private val history = ReadQuery(ReadSection.VERSIONS, value = id, owner = 42)
    private val info = JSONObject("""{"template_id":"$id","versions":[
        {"version":"1.0.1","content_hash":"$hash"},{"version":"1.0.0","content_hash":"$hash"}]}""")

    private fun response(version: String) = JSONObject("""{"data":[{"data":{
        "template_id":"$id","version":"$version","content_hash":"$hash","template":"{{ user.id }}"}}]}""")

    @Test fun localCodeFetchedSeparatelyWithoutTruncation() {
        val list = JSONObject("""{"data":[{"id":"folder/test"}]}""")
        val ref = readResponse(ReadQuery(ReadSection.TEMPLATES), list).rows.single().source!!
        val text = "token = " + "x".repeat(110000) + "\n"
        assertEquals(text, fetchSource(ref) { endpoint, params ->
            assertEquals(Endpoint.TEMPLATES, endpoint)
            assertEquals(mapOf("id" to "folder/test"), params)
            list.getJSONArray("data").getJSONObject(0).put("data", text)
            list
        })
        assertThrows(ConnectionIssue.Failure::class.java) {
            fetchSource(ref) { _, _ -> JSONObject("""{"id":"other","data":"wrong"}""") }
        }
    }

    @Test fun latestFromCloudAndExplicitOlderVersion() {
        val old = readResponse(history, info).rows.last().source!!
        for ((ref, expected) in listOf(SourceRef.Cloud(history) to "1.0.1", old to "1.0.0")) {
            val text = fetchSource(ref) { endpoint, params ->
                assertEquals("42", params["owner_id"])
                assertEquals(id, params["template_id"])
                if (endpoint == Endpoint.VERSIONS) {
                    assertEquals("1.0.1", expected)
                    info
                } else {
                    assertEquals(Endpoint.VERSION_SOURCE, endpoint)
                    assertEquals(expected, params["version"])
                    response(expected)
                }
            }
            assertEquals("{{ user.id }}", text)
        }
    }

    @Test fun rejectsWrongCloudIdentity() {
        val ref = readResponse(history, info).rows.first().source!!
        for (field in listOf("version", "template_id", "content_hash")) {
            val reply = response("1.0.1")
            reply.getJSONArray("data").getJSONObject(0).getJSONObject("data").put(field, "different")
            assertThrows(ConnectionIssue.Failure::class.java) { fetchSource(ref) { _, _ -> reply } }
        }
    }

    @Test fun onlyAccessibleTemplatesOfferSource() {
        for (section in listOf(ReadSection.OWN, ReadSection.SHARED, ReadSection.MARKET)) {
            val reply = JSONObject("""{"templates":[{"template_id":"$id","price":0.5}]}""")
            assertEquals(section != ReadSection.MARKET, readResponse(ReadQuery(section), reply).rows.single().source != null)
        }
    }

    private fun market(price: Any, purchased: Any?, owner: Long? = 42): ReadRow {
        val item = JSONObject().put("template_id",id).put("price",price)
            .put("purchased",purchased).put("owner_id",owner)
        val reply = JSONObject().put("viewer_id",7).put("templates",org.json.JSONArray().put(item))
        return readResponse(ReadQuery(ReadSection.MARKET),reply).rows.single()
    }

    @Test fun paidMarketRequiresConfirmedPurchaseAndAuthor() {
        for (flag in listOf(null, false, 0, "0", "false", "unknown")) {
            val row = market("0.50",flag)
            assertNull(row.source)
            assertTrue(row.links.isEmpty())
        }
        assertNull(market(1,true,null).source)
        assertNull(market(1,true,0).source)
        assertNull(market("?",false).source)
        assertNotNull(market(0,null).source)
        assertNotNull(market("0.00",false).source)
        assertTrue(market(0,null,7).links.single().second.canManageCloudTemplate)
    }

    @Test fun purchasedTemplateImportsWithAuthorWithoutSharingRights() {
        for (flag in listOf(true, 1, "1", "true")) {
            val row = market(0.5,flag)
            val ref = row.source as SourceRef.Cloud
            val query = row.links.single().second
            assertEquals(query,ref.history)
            assertEquals(ReadSection.MARKET,query.catalogOrigin)
            assertFalse(query.canManageCloudTemplate)
            val reply = response("1.0.1")
            val data = reply.getJSONArray("data").getJSONObject(0).getJSONObject("data")
                .put("meta",JSONObject()).put("settings",JSONObject())
            assertEquals("{{ user.id }}",fetchSource(ref) { endpoint, params ->
                assertEquals("42",params["owner_id"])
                if (endpoint == Endpoint.VERSIONS) info else reply
            })
            val local = importedTemplate(query,data.revision(),data,"folder/test",null)
            assertEquals("marketplace",local.origin!!.getString("source"))
            assertEquals("42",local.origin.getString("owner_id"))
            assertTrue(local.cloudId.isBlank())
        }
    }
}

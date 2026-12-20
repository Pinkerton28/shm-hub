package dev.pinkerton.shmhub

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReviewGapsTest {
    @Test fun exactDocumentsBeforePagination() = runBlocking {
        val source=TableSource(Endpoint.PROFILES,ReadQuery(ReadSection.PERSONAL))
        val options=GridOptions(exact=true,filters=mapOf("data" to """{"name":"b","n":1}"""))
        val result=gridPage(source,options) { _,q ->
            assertFalse(q.containsKey("filter"))
            JSONObject("""{"data":[{"id":1,"user_id":42,"data":{"name":"bad"}},
                {"id":2,"user_id":42,"data":{"n":1.0,"name":"b"}}],"items":2}""")
        }
        assertEquals(1,result.total)
        assertEquals("2",(result.lines.single().record as PersonalRecord).id)
        for (key in exactDocumentFields) {
            assertNotEquals(documentMatchKey(key),documentMatchKey(key+"2"))
        }
        assertNotEquals(documentMatchKey("[1,2]"),documentMatchKey("[2,1]"))
    }

    @Test fun onlyChosenServiceAndUserReachTemplate() {
        val template=LiveTemplate("test/ветка","test",JSONObject(),JSONObject())
        val change=TemplateChange(TemplateAction.RUN_SERVICE,template,user=42,service=17)
        val url=serviceTemplateUrl(serverAddress("admin.example.org"),change)
        assertTrue(url.contains("/shm/v1/template/test/"))
        assertTrue(url.contains("usi=17") && url.contains("user_id=42") && url.contains("dry_run=1"))
        assertNull(change.body())
        val api=TemplateGateway({ ep,_ ->
            val row=when(ep) {
                Endpoint.TEMPLATES -> template.body()
                Endpoint.USERS -> JSONObject().put("user_id",42)
                else -> JSONObject().put("user_id",99).put("user_service_id",17)
            }
            JSONObject().put("data",JSONArray().put(row))
        },{ _,_ -> error("Запуск недопустим") })
        assertThrows(ConnectionIssue.Failure::class.java) { api.apply(change) }
        assertThrows(IllegalArgumentException::class.java) { TemplateChange(TemplateAction.RUN_SERVICE,template,user=42,service=0) }
        assertThrows(IllegalArgumentException::class.java) {
            TemplateChange(TemplateAction.RUN_SERVICE,template,user=42,service=17,arguments=JSONObject().put("extra",1))
        }
    }

    @Test fun arrayPreservesHiddenFieldsAndStopsOnChange() {
        val name="trial"
        val old=JSONArray("""[{"token":"hidden1","n":1},{"token":"hidden2","n":3}]""")
        val edited=markArray(safeSettingsJson(name,old))
        assertFalse(edited.toString().contains("hidden1"))
        edited.getJSONObject(0).put("n",2)
        val next=restoreArray(name,old,edited)
        assertEquals(2,next.getJSONObject(0).getInt("n"))
        assertTrue(next.getJSONObject(0).getString("token")=="hidden1")
        val swapped=JSONArray().put(edited.get(1)).put(edited.get(0))
        assertThrows(ConnectionIssue.Failure::class.java) { restoreArray(name,old,swapped) }
        assertThrows(ConnectionIssue.Failure::class.java) { restoreArray(name,old,JSONArray()) }
        assertThrows(IllegalArgumentException::class.java) { ConfigKeyChange(name,"saved","{}",arrayEdit=true) }
    }

    @Test fun staleArrayCannotOverwriteAnotherAdmin() {
        val cmd=ConfigKeyChange("trial","stale","[1]",true)
        assertFalse(cmd.deleting)
        assertThrows(ConnectionIssue.Failure::class.java) {
            cmd.apply({ JSONObject("""{"data":[{"key":"trial","value":[2]}]}""") },{ error("Запись недопустима") })
        }
    }

    @Test fun splitAcrossSurrogateAndValidateWholeDocument() {
        val text="abc🌙\r\nабвг"
        val parts=splitEditorText(text,4)
        assertEquals(text,parts.joinToString(""))
        assertTrue(parts.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
        assertArrayEquals(storageJsonVersion("""{"a":1,"b":[true,null]}"""),storageJsonVersion("""{"b":[true,null],"a":1.0}"""))
        assertFalse(storageJsonVersion("[1]").contentEquals(storageJsonVersion("""["1"]""")))
        assertThrows(IllegalArgumentException::class.java) { storageJsonVersion("""{"a":1,"a":2}""") }
        assertThrows(IllegalArgumentException::class.java) { storageJsonVersion("[1] [2]") }
    }

    @Test fun largeEditUsesOwnerAndEntireDocument() {
        val text="""{"long":"${"a".repeat(2200000)}","end":42}"""
        val original=JSONObject("""{"name":"doc","user_id":42,"settings":{"json":1}}""").storageRecord()
        val file=StorageContent(text.toByteArray(),true)
        val cmd=StorageChange(42,"doc",true,text,original,file)
        assertTrue(cmd.largeJson)
        val body=JSONObject(cmd.largePayload(cmd.body(null)!!).toString(Charsets.UTF_8))
        assertEquals(42,body.getInt("user_id"))
        assertEquals(2200000,body.getJSONObject("data").getString("long").length)
        assertEquals(42,body.getJSONObject("data").getInt("end"))
    }
}

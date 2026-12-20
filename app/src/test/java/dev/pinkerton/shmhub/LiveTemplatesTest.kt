package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class LiveTemplatesTest {
    private val id = "11111111-2222-3333-4444-555555555555"
    private val old = LiveTemplate("demo","{{ value }}\n",JSONObject("""{"keep":true}"""),JSONObject())
    private val revision = CloudRevision("1.2.3","a".repeat(64))
    private fun response(item:JSONObject) = JSONObject().put("data",JSONArray().put(item))

    @Test fun allFieldKindsAndTypedValues() {
        val fields = InputKind.entries.mapIndexed { index,type ->
            Parameter("v$index","Поле",type,listOf("one","two","2.5","2026-12-16","42","ok","true")[index],
                if (type==InputKind.LIST) listOf("ok","no") else emptyList())
        }
        val template = old.withForm(fields,emptyMap())
        assertEquals(old.text,template.text)
        assertTrue(template.settings.getBoolean("keep"))
        assertEquals(7,template.fields.size)
        val args = template.arguments(emptyMap())
        assertEquals(2.5,args.getDouble("v2"),0.0)
        assertEquals(42,args.getLong("v4"))
        assertTrue(args.getBoolean("v6"))
        assertEquals("ok",args.getString("v5"))
        assertThrows(IllegalArgumentException::class.java) { old.withForm(listOf(Parameter("keep","Конфликт")),emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { template.arguments(mapOf("v3" to "2026-02-31")) }
    }

    @Test fun relativeDefaultsStayRelative() {
        val today = LocalDate.of(2028,3,1)
        assertEquals("2028-02-29",formDate("relative:end_of_previous_month",today))
        assertEquals("2028-02-28",formDate("relative:start_of_week",today))
        assertEquals("2027-12-31",formDate("relative:end_of_previous_year",today))
        val t = old.withForm(listOf(Parameter("day","Дата",InputKind.DATE,"relative:today")),emptyMap())
        assertEquals("relative:today",t.fields.single().initial)
        assertEquals(LocalDate.now().toString(),t.arguments(emptyMap()).getString("day"))
    }

    @Test fun staleWritesAndCollisionsFailClosed() {
        val gateway = TemplateGateway({ _,_ -> response(old.body().put("data","Новое")) },
            { _,_ -> error("Запись недопустима") })
        for (c in listOf(TemplateChange(TemplateAction.CREATE,next=old),TemplateChange(TemplateAction.DELETE,old),
            TemplateChange(TemplateAction.RUN,old,user=42))) {
            assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(c) }
            assertThrows(ConnectionIssue.Failure::class.java) { c.claim() }
        }
        assertThrows(IllegalArgumentException::class.java) { TemplateChange(TemplateAction.RUN,old) }
        assertThrows(IllegalArgumentException::class.java) { TemplateChange(TemplateAction.RENAME,old,target="../outside") }
    }

    @Test fun executionShowsClientAndDoesNotSave() {
        val change = TemplateChange(TemplateAction.RUN,old,user=42,arguments=JSONObject().put("value",1))
        val gw = TemplateGateway({ endpoint,_ -> if (endpoint==Endpoint.USERS) response(JSONObject().put("user_id",42)) else response(old.body()) },
            { c,body ->
                assertEquals(Endpoint.EXECUTE,c.action.endpoint)
                assertEquals(42,body!!.getLong("user_id"))
                assertTrue(body.getBoolean("dry_run"))
                response(JSONObject().put("error","текст шаблона"))
            })
        gw.apply(change)
        assertTrue(change.result!!.contains("текст шаблона"))
    }

    @Test fun versionSaveRequiresConfirmedCloudIdAndLocalLink() {
        var row = old.body()
        val gw = TemplateGateway({ _,_ -> response(row) },{ c,body ->
            if (c.action == TemplateAction.VERSION) {
                assertEquals(old.text,body!!.getString("template"))
                assertEquals("1.0.0",body.getJSONObject("meta").getString("version"))
                response(JSONObject().put("template_id",id).put("success",1))
            } else {
                row = body!!
                JSONObject().put("status",200)
            }
        })
        gw.apply(versionChange(old,"1.0.0","Первый","demo",false))
        assertEquals(id,LiveTemplate.from(row).cloudId)
        assertThrows(IllegalArgumentException::class.java) { versionChange(old,"bad","","demo",false) }
        assertFalse(versionChange(LiveTemplate.from(row),"2.0.0","","copy",true).body()!!.has("template_id"))
    }

    @Test fun importsKeepOriginSeparateFromOwnership() {
        val query = ReadQuery(ReadSection.VERSIONS,value=id,owner=5,catalogOrigin=ReadSection.SHARED,author="author")
        val item = JSONObject().put("template_id",id).put("version",revision.version).put("content_hash",revision.hash)
            .put("settings",JSONObject()).put("meta",JSONObject().put("owner","other")).put("template","test")
        val copy = importedTemplate(query,revision,item,"copy",null)
        assertFalse(copy.meta.has("owner"))
        assertEquals("",copy.cloudId)
        assertEquals("5",copy.origin!!.getString("owner_id"))
        assertEquals(id,importedTemplate(query.copy(catalogOrigin=ReadSection.OWN),revision,item,"own",null).cloudId)
        assertThrows(IllegalArgumentException::class.java) { importedTemplate(query,revision.copy(hash="b".repeat(64)),item,"copy",null) }
    }

    @Test fun cloudActionsUseIndividualEndpoints() {
        for (action in listOf(TemplateAction.AUTHOR,TemplateAction.SHARE,TemplateAction.UNPUBLISH,
            TemplateAction.TRACK,TemplateAction.REMOVE_ALL,TemplateAction.REMOVE_VERSION,TemplateAction.VOTE)) {
            val payload = JSONObject().put("template_id",id).put("rating",5).put("login","demo").put("enabled",1)
            val gw = TemplateGateway({ _,_ -> error("Лишний запрос") },{ cmd,_ ->
                assertTrue(cmd.action.endpoint.path.startsWith("admin/cloud/template/"))
                response(payload.copyJson().put("success",true).put("my_rating",5).put("subscribed",1))
            })
            gw.apply(TemplateChange(action,remote=payload))
        }
    }
}

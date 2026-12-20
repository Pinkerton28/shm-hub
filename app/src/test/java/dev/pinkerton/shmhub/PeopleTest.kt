package dev.pinkerton.shmhub

import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PeopleTest {
    private val now = LocalDateTime.parse("2026-12-16T21:00:00")
    private fun data(vararg rows: JSONObject) = JSONObject().put("data", JSONArray(rows.toList()))

    @Test fun tokenHasRestrictionsButNoSecret() {
        val obj = JSONObject("""{"type":"token","user_id":42,"login":"hidden-test",
            "settings":{"gid":4,"expire_at":"2026-12-16 21:00:00","allowed_ips":["192.0.2.0/24","2001:db8::1"],
            "value":"hidden-test","password":"hidden-test"}}""")
        val item = account(obj,now)
        assertEquals(42L,item.owner)
        assertEquals(4L,item.group)
        assertEquals("Скрыто",item.login)
        assertFalse(item.settings!!.contains("hidden-test"))
        assertTrue(item.expires.startsWith("Истёк"))
        assertTrue(account(obj,now.minusSeconds(1)).expires.startsWith("Действителен до"))
        assertEquals(2,item.ips.size)
    }

    @Test fun primaryAndVerificationAreIndependent() {
        for (type in listOf("phone","email")) {
            val obj = JSONObject().put("type",type).put("primary",0)
                .put("settings",JSONObject().put(type, JSONObject().put("verified",true)))
            assertEquals("Да",account(obj).verified)
            assertFalse(account(obj).primary)
            assertEquals("Нет",account(obj.put("settings",JSONObject()).put("primary",1)).verified)
            assertTrue(account(obj).primary)
        }
    }

    @Test fun customAndNestedPersonalDataKeepOwnerAndDoNotTruncate() {
        val text = "абв".repeat(300)
        val fields = JSONObject().put("city","Город").put("custom",text)
            .put("details",JSONObject().put("flag",false).put("secret","hidden-test"))
        val row = JSONObject().put("id",8).put("user_id",9).put("data",fields.toString())
        val result = readResponse(ReadQuery(ReadSection.PERSONAL,"user_id","9"),data(row))
        val profile = result.rows.single().record as PersonalRecord
        assertEquals("8",profile.id)
        assertEquals(9L,profile.owner)
        assertEquals(text,profile.fields.toMap()["custom"])
        assertFalse(profile.document!!.contains("hidden-test"))
        assertFalse(JSONObject(profile.document).getJSONObject("details").getBoolean("flag"))
        assertThrows(ConnectionIssue.Failure::class.java) {
            readResponse(ReadQuery(ReadSection.PERSONAL,"user_id","8"),data(row))
        }
        assertEquals("[]",personalRecord(row.put("data",JSONArray())).document)
        assertEquals("текст",personalRecord(row.put("data","текст")).document)
    }

    @Test fun denyTakesPriorityAndWildcardsCoverWholePrefix() {
        val group = userGroup(JSONObject("""{"gid":4,"is_admin":1,"default_policy":"deny","rules":[
            {"action":"allow","uri":"/admin/user*","methods":["*"]},
            {"action":"deny","uri":"/admin/user","methods":["delete","POST"]},
            {"action":"allow","uri":"*","methods":["GET"]}]}"""))
        assertEquals("deny",group.decision("/admin/user","DELETE"))
        assertEquals("allow",group.decision("/admin/user/accounts","POST"))
        assertEquals("deny",group.decision("/other","POST"))
        assertEquals("allow",group.decision("/other","GET"))
        assertEquals("allow",userGroup(JSONObject("""{"gid":1,"rules":null}""")).decision("/x","GET"))
        assertEquals("unknown",userGroup(JSONObject("""{"gid":2,"rules":"broken"}""")).decision("/x","GET"))
    }

    @Test fun locationsAreReadOnlyAndDependOnGroupType() {
        for (admin in listOf(true,false)) {
            val access = loadAccessGroup(3) { endpoint, params ->
                if (endpoint == Endpoint.GROUPS) {
                    assertEquals(3,JSONObject(params.getValue("filter")).getInt("gid"))
                    data(JSONObject().put("gid",3).put("is_admin",admin).put("rules",JSONArray()))
                } else {
                    assertEquals(if (admin) Endpoint.ADMIN_LOCATIONS else Endpoint.USER_LOCATIONS,endpoint)
                    data(JSONObject("""{"location":"/user","methods":[{"method":"GET","summary":"Просмотр"}]}"""),
                        JSONObject("""{"location":"/admin/server","methods":[{"method":"PUT"}]}"""))
                }
            }
            assertEquals(if (admin) 2 else 1,access.permissions!!.size)
            assertEquals("Просмотр",access.permissions.getValue("Пользователи").single().summary)
        }
        assertThrows(ConnectionIssue.Failure::class.java) {
            loadAccessGroup(5) { _,_ -> data(JSONObject().put("gid",4)) }
        }
    }
}

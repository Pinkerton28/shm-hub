package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PeopleEditTest {
    private val acct = JSONObject("""{"type":"email","user_id":42,"login":"a@example.invalid",
        "settings":{"gid":2,"token":"original","email":{"verified":false}}}""")
    private val item = account(acct)
    private fun reply(row:JSONObject) = JSONObject().put("data",JSONArray().put(row))

    @Test fun ipRanges() {
        for (ip in listOf("127.0.0.1","0.0.0.0/0","192.168.1.0/24","::1","2001:db8::/32"))
            assertTrue(ip,validNetwork(ip))
        for (ip in listOf("127.1","host.local","1.2.3.400","01.2.3.4","::1/129","127.0.0.1/33","::/","1.2.3.4/1/1"))
            assertFalse(ip,validNetwork(ip))
    }

    @Test fun systemGroups() {
        fun edit(gid:Long,admin:String,delete:Boolean=false) = PeopleChange(PeopleKind.GROUP,
            group=UserGroup(gid,"Тест",false,"allow",emptyList()),delete=delete,
            values=mapOf("admin" to admin,"name" to "Тест"))
        assertThrows(IllegalArgumentException::class.java) { edit(1,"0") }
        assertThrows(IllegalArgumentException::class.java) { edit(2,"1") }
        assertThrows(IllegalArgumentException::class.java) { edit(2,"0",true) }
        assertEquals(2,edit(2,"0").body(null)!!.getInt("gid"))
        assertEquals(mapOf("gid" to "3"),edit(3,"0",true).query(null))
    }

    @Test fun policyAndExceptions() {
        for (policy in listOf("allow","deny")) {
            var rules = listOf(AccessRule("/custom/*",listOf("*"),"deny"))
            for (method in accessMethods) rules = setAccess(rules,policy,"/user",method,method=="GET")
            val group = UserGroup(3,"Тест",false,policy,rules)
            assertEquals("allow",group.decision("/user","GET"))
            assertEquals("deny",group.decision("/user","POST"))
            assertEquals("deny",group.decision("/custom/x","GET"))
            assertEquals(rules.size,rulesJson(rules).length())
        }
    }

    @Test fun tokenCreationDoesNotSendLogin() {
        val cmd = PeopleChange(PeopleKind.ACCOUNT,42,values=mapOf("type" to "token","login" to "ignored","ttl" to "7d"))
        val body = cmd.body(null)!!
        assertFalse(body.has("login"))
        assertEquals("7d",body.getJSONObject("settings").getString("ttl"))
        cmd.confirm(42,"once")
        assertTrue(cmd.takeToken()=="once")
        assertNull(cmd.takeToken())
        assertFalse(cmd.summary.toString().contains("once"))
    }

    @Test fun transferUsesOriginalIdentifierAndPreservesSecrets() {
        val cmd = PeopleChange(PeopleKind.ACCOUNT,43,item,values=mapOf("verified" to "1","primary" to "1",
            "login" to "ignored","ips" to "10.0.0.0/8, ::1","gid" to "2"),extra=accountExtra(item))
        val row = cmd.body(acct)!!
        assertEquals(43,row.getLong("user_id"))
        assertEquals(item.login,row.getString("login"))
        val settings = row.getJSONObject("settings")
        assertEquals(2,settings.getJSONArray("allowed_ips").length())
        assertTrue(settings.getJSONObject("email").getBoolean("verified"))
        assertTrue(settings.getString("token")=="original")
        assertThrows(IllegalArgumentException::class.java) { PeopleChange(PeopleKind.ACCOUNT,43,item,delete=true) }
        val remove = PeopleChange(PeopleKind.ACCOUNT,42,item,delete=true)
        assertEquals(setOf("user_id","type","login"),remove.query(acct).keys)
    }

    @Test fun personalRecordRequiresOwner() {
        val row = JSONObject("""{"id":7,"user_id":42,"data":{"name":"Тест","secret":"original"}}""")
        val profile = personalRecord(row)
        val delete = PeopleChange(PeopleKind.PERSONAL,42,personal=profile,delete=true)
        assertEquals(mapOf("id" to "7","user_id" to "42"),delete.query(null))
        val cmd = PeopleChange(PeopleKind.PERSONAL,42,personal=profile,extra="""{"name":"Новое","secret":"Скрыто"}""")
        assertTrue(cmd.body(row)!!.getJSONObject("data").getString("secret")=="original")
        assertThrows(IllegalArgumentException::class.java) { PeopleChange(PeopleKind.PERSONAL,99,personal=profile,delete=true) }
    }

    @Test fun duplicateAndStaleRequestsCannotWrite() {
        val cmd = PeopleChange(PeopleKind.ACCOUNT,42,item,delete=true)
        val api = PeopleGateway({ _,_ -> reply(acct.put("primary",1)) },{ _,_,_ -> error("Запись недопустима") })
        assertThrows(ConnectionIssue.Failure::class.java) { api.apply(cmd) }
        assertThrows(ConnectionIssue.Failure::class.java) { api.apply(cmd) }
    }
}

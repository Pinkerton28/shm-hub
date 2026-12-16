package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileActionsTest {
    private val row = JSONObject("""{"user_id":42,"login":"demo","balance":0,"gid":2}""")
    private fun response(item: JSONObject) = JSONObject().put("data",JSONArray().put(item))
    private fun command(action: ProfileAction) = ProfileCommand(action,42,"demo","0 ₽",manualAmount("-12,30"),"Тест")

    @Test fun amountsAreSignedAndExact() {
        for (invalid in listOf("0","-0","0,00","1.005","1e3","--3","NaN","100000000")) {
            assertThrows(IllegalArgumentException::class.java) { manualAmount(invalid) }
        }
        val pay = command(ProfileAction.PAY)
        val bonus = command(ProfileAction.BONUS)
        assertEquals("manual",pay.payload()!!.getString("pay_system_id"))
        assertEquals("-12.30",pay.payload()!!.get("money").toString())
        assertFalse(bonus.payload()!!.has("money"))
        assertEquals("Тест",bonus.payload()!!.getJSONObject("comment").getString("text"))
        assertFalse(ProfileCommand(ProfileAction.PAY,42,"demo","0 ₽",manualAmount(".05")).payload()!!.has("comment"))
    }

    @Test fun checksReceiptAndRejectsDuplicateSubmission() {
        val pay = command(ProfileAction.PAY)
        pay.claim()
        assertThrows(ConnectionIssue.Failure::class.java) { pay.claim() }
        val receipt = pay.payload()!!.put("id",10)
        assertTrue(confirmProfileResult(pay,response(receipt)).message.contains("10"))
        for (key in listOf("user_id","money","pay_system_id","id")) {
            assertThrows(ConnectionIssue.Failure::class.java) {
                confirmProfileResult(pay,response(JSONObject(receipt.toString()).put(key,0)))
            }
        }
    }

    @Test fun forceRequiresExplicitConfirmationAndCannotTargetAdmin() {
        fun deletion(uid:Long,force:Boolean,confirm:String) =
            ProfileCommand(ProfileAction.DELETE,uid,"demo","0 ₽",force=force,confirmation=confirm)
        for (text in listOf("", "YES", "DELETE","delete ")) {
            assertThrows(IllegalArgumentException::class.java) { deletion(42,true,text).payload() }
        }
        assertThrows(IllegalArgumentException::class.java) { deletion(1,true,"delete").payload() }
        val ordinary = deletion(42,false,"delete")
        val forced = deletion(42,true,"delete")
        assertNull(ordinary.payload())
        assertEquals(mapOf("user_id" to "42"),ordinary.query())
        assertEquals("1",forced.query()["force"])
        ordinary.validate(row)
        assertThrows(ConnectionIssue.Failure::class.java) { forced.validate(row.put("gid",1)) }
        assertThrows(ConnectionIssue.Failure::class.java) { forced.validate(row.put("gid",2).put("balance",9)) }
        assertThrows(ConnectionIssue.Failure::class.java) { ordinary.validate(row.put("user_id",43)) }
    }

    @Test fun cabinetOnlyUsesApprovedOrigin() {
        fun address(url:String) = CabinetAddress.from(response(JSONObject().put("url",url)))
        for (invalid in listOf("http://example.org","https://u:p@example.org","https://example.org/?session_id=other")) {
            assertThrows(ConnectionIssue.Failure::class.java) { address(invalid) }
        }
        val base=address("https://client.example.org/path?key=a#route")
        val link=base.link("test+session")
        assertTrue(base.accepts(link))
        assertTrue(link.contains("key=a&session_id=test%2Bsession#route"))
        assertFalse(base.accepts("https://client.example.org.attacker.invalid/"))
        assertFalse(base.accepts("https://client.example.org:8443"))
        assertFalse(base.accepts("intent://client.example.org"))
        assertFalse(base.accepts("http://client.example.org"))
    }

    @Test fun passwordIsForThisAccountOnly() {
        val password = generateUserPassword()
        val change = ProfileCommand(ProfileAction.PASSWORD,42,"demo","0 ₽",password=password)
        assertTrue(password.length in 6..128)
        assertFalse(change.toString().contains(password))
        assertEquals(2,change.payload()!!.length())
        assertThrows(ConnectionIssue.Failure::class.java) { change.validate(row.put("login","new")) }
        assertThrows(IllegalArgumentException::class.java) { command(ProfileAction.PASSWORD).payload() }
    }
}

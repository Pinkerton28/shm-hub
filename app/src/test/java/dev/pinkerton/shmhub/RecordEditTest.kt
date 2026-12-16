package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecordEditTest {
    private val source = JSONObject("""{"user_id":23,"id":"ONE","template_id":"demo","settings":{
        "reusable":1,"status":1,"quantity":4,"token":"original","meta":{"keep":true,"remove":7}}}""")
    private fun change(item: ClientRecord.Promo? = null, reuse: Boolean = true, count: String = "2",
                       quantity: String = "10", size: String = "9", prefix: String = "P_", extra: String = "{}") =
        PromoChange(item,if (reuse) "ONE" else "","demo",reuse,false,"",quantity,count,size,prefix,extra)

    @Test fun strictJson() {
        for (invalid in listOf("", "{bare:1}", "{'bad':1}", "[2,]", "{} 2", """{"a":1,"a":2}"""))
            assertThrows(IllegalArgumentException::class.java) { recordJson(invalid) }
        assertEquals(2,(recordJson("""[{"ok":true},null]""") as JSONArray).length())
    }

    @Test fun ownershipAndStorageMethods() {
        val storage = JSONObject("""{"name":"a","user_id":23,"settings":{"json":1}}""").storageRecord()
        val file = StorageContent("{}".toByteArray(),true)
        val add = StorageChange(23,"a",false,"текст")
        assertEquals("PUT",add.method)
        assertEquals(mapOf("user_id" to "23"),add.query)
        assertEquals("текст",add.body(null)!!.getString("data"))
        val edit = StorageChange(23,"a",true,"[]",storage,file)
        assertEquals("POST",edit.method)
        assertEquals(23,edit.body(null)!!.getInt("user_id"))
        assertTrue(edit.body(null)!!.get("data") is JSONArray)
        assertThrows(IllegalArgumentException::class.java) { StorageChange(24,"a",true,"{}",storage,file) }
        assertThrows(IllegalArgumentException::class.java) { StorageChange(23,"a",true,"",storage,file,true,"yes") }
        val remove = StorageChange(23,"a",true,"",storage,file,true,"delete")
        assertEquals("DELETE",remove.method)
        assertNull(remove.body(null))
        for (key in listOf("..","a/b","0"," ", "a".repeat(33)))
            assertThrows(IllegalArgumentException::class.java) { StorageChange(23,key,false,"") }
    }

    @Test fun staleContentIsNeverSubmitted() {
        val row = JSONObject("""{"name":"a","user_id":23,"settings":{"json":1}}""")
        val cmd = StorageChange(23,"a",true,"[]",row.storageRecord(),StorageContent("{}".toByteArray(),true))
        val api = RecordGateway({ _,_ -> JSONObject().put("data",JSONArray().put(row)) },
            { StorageContent("[1]".toByteArray(),true) }, { _,_ -> error("Запись недопустима") })
        assertThrows(ConnectionIssue.Failure::class.java) { api.apply(cmd) }
        assertThrows(ConnectionIssue.Failure::class.java) { cmd.claim() }
    }

    @Test fun batchesAndLimits() {
        assertEquals(1000,change(reuse=false,count="1000",size="30").batch)
        assertEquals("ONE",change(quantity="1000").body(null)!!.getString("code"))
        for (bad in listOf("0","1001","1.5")) {
            assertThrows(IllegalArgumentException::class.java) { change(quantity=bad) }
            assertThrows(IllegalArgumentException::class.java) { change(reuse=false,count=bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { change(reuse=false,size="31") }
        assertThrows(IllegalArgumentException::class.java) { change(reuse=false,size="30",prefix="ABC") }
        assertThrows(IllegalArgumentException::class.java) { change(extra="""{"reusable":0}""") }
    }

    @Test fun editPreservesMaskedSettingsAndClearsExpiry() {
        val original = source.promoRecord()
        val extra = """{"token":"Скрыто","meta":{"keep":true}}"""
        val body = change(original,extra=extra).body(source)!!
        assertEquals(23,body.getInt("user_id"))
        assertTrue(body.has("expire") && body.isNull("expire"))
        val settings = body.getJSONObject("settings")
        assertEquals("original",settings.getString("token"))
        assertFalse(settings.getJSONObject("meta").has("remove"))
        assertEquals(10,settings.getInt("quantity"))
        assertThrows(IllegalArgumentException::class.java) { change(original) }
        assertThrows(IllegalArgumentException::class.java) { change(source.put("used_by",7).promoRecord(),extra=extra) }
    }

    @Test fun successStatusAloneIsInsufficient() {
        val cmd = change(source.promoRecord(),extra="""{"token":"Скрыто","meta":{"keep":true}}""")
        val response = JSONObject().put("data",JSONArray().put(source))
        val api = RecordGateway({ _,_ -> response },{ error("Не нужен файл") },{ _,_ -> response })
        assertThrows(ConnectionIssue.Failure::class.java) { api.apply(cmd) }
    }
}

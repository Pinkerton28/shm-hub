package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileEditTest {
    private val groups = mapOf("2" to "Клиенты","5" to "Тест")
    private fun row() = JSONObject("""{"user_id":42,"login":"demo","full_name":"Пример","phone":"123",
        "gid":2,"block":0,"comment":"прежний","balance":"87.50","bonus":9,"credit":"0.00","discount":0,
        "can_overdraft":0,"settings":{"partner":{"income_percent":5,"other":3},"token":"private-example",
        "auto_payments":{"enabled":true,"withdraw":{"max_amount":300,"keep":1}}}}""")
    private fun update(fields: Map<String,String>) = prepareProfileChange(profileEdit(row()),fields,groups)

    @Test fun targetedSaveNeverSendsMoneyOrAnUnchangedFlag() {
        val change = update(mapOf("full_name" to "Новое имя"))
        val source = row().put("balance","500")
        var saved = false
        saveUserProfile(change, { source }) { body ->
            assertEquals(2,body.length())
            assertEquals(42,body.getInt("user_id"))
            assertEquals("Новое имя",body.getString("full_name"))
            source.put("full_name",body.getString("full_name"))
            saved = true
        }
        assertTrue(saved)
    }

    @Test fun protectsIdentityAndChecksValues() {
        for (fields in listOf(mapOf("balance" to "500"),mapOf("bonus" to "100"), mapOf("user_id" to "9"),
            mapOf("login" to "admin"),mapOf("discount" to "101"),mapOf("credit" to "-1"),
            mapOf("partner_id" to "42"),mapOf("gid" to "8"),mapOf("phone" to ""),mapOf(autoLimit to "-1"),
            mapOf(partnerPercent to "110"),emptyMap())) {
            assertThrows(IllegalArgumentException::class.java) { update(fields) }
        }
        val admin = profileEdit(row().put("user_id",1))
        assertFalse(admin.values.containsKey("block"))
        assertThrows(IllegalArgumentException::class.java) {
            prepareProfileChange(admin,mapOf("block" to "true"),groups)
        }
    }

    @Test fun clearsOnlyRequestedSettingsAndKeepsMaskedFields() {
        val original = row()
        val display = JSONObject(profileEdit(original).values.getValue("settings"))
        display.getJSONObject("partner").remove("other")
        val change = update(mapOf("settings" to display.toString(),partnerPercent to "0",autoLimit to "",autoEnabled to "false"))
        assertFalse(change.settingsPatch.toString().contains("private-example"))
        var state = row()
        saveUserProfile(change,{ JSONObject(state.toString()) }) { body ->
            val json = body.getJSONObject("settings")
            assertEquals("private-example",json.getString("token"))
            assertFalse(json.toString().contains("Скрыто"))
            assertFalse(json.getJSONObject("partner").has("other"))
            assertEquals(0,json.getJSONObject("partner").getInt("income_percent"))
            val automatic = json.getJSONObject("auto_payments")
            assertFalse(automatic.getBoolean("enabled"))
            assertFalse(automatic.getJSONObject("withdraw").has("max_amount"))
            assertEquals(1,automatic.getJSONObject("withdraw").getInt("keep"))
            state.put("settings",json)
        }
    }

    @Test fun conflictsDoNotReachServer() {
        val change = update(mapOf("comment" to "новый"))
        for (other in listOf(row().put("user_id",55),row().put("comment","конфликт"))) {
            assertThrows(ConnectionIssue.Failure::class.java) {
                saveUserProfile(change,{ other }) { fail("Отправка при конфликте") }
            }
        }
        val settings = update(mapOf(autoLimit to "400"))
        assertThrows(ConnectionIssue.Failure::class.java) {
            saveUserProfile(settings,{ row().put("settings",JSONObject()) }) { fail("Потеря новых настроек") }
        }
        val document = JSONObject(profileEdit(row()).values.getValue("settings"))
        document.getJSONObject("partner").put("income_percent",1)
        assertThrows(IllegalArgumentException::class.java) {
            update(mapOf("settings" to document.toString(),partnerPercent to "50"))
        }
        document.remove("token")
        assertThrows(IllegalArgumentException::class.java) { update(mapOf("settings" to document.toString())) }
    }

    @Test fun failedVerificationDoesNotTriggerSecondPost() {
        var count = 0
        assertThrows(ConnectionIssue.Failure::class.java) {
            saveUserProfile(update(mapOf("block" to "true")),{ row() }) { count++ }
        }
        assertEquals(1,count)
    }
}

package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConfigEditTest {
    private fun entry(key: String, data: JSONObject) = JSONObject().put("key",key).put("value",data)
    private fun rows(vararg data: JSONObject) = JSONObject().put("data", JSONArray(data.toList()))
    private fun edit(tab: SettingsTab, row: JSONObject, section: String) =
        configEditors(tab, listOf(row)).getValue(section).single()

    @Test fun patchSendsOnlyTouchedFields() {
        val raw = JSONObject("""{"cache":{"config":true,"template":true},"cloud":{"auth":"hidden-test"}}""")
        val item = entry("_shm",raw)
        val form = edit(SettingsTab.SERVER,item,"Кеширование")
        val change = configChange(form, mapOf("cache.config" to "false"))
        assertEquals(1,change.patch.length())
        assertEquals(1,change.patch.getJSONObject("cache").length())
        assertFalse(change.patch.getJSONObject("cache").getBoolean("config"))
        assertFalse(change.patch.toString().contains("hidden-test"))
        var post = 0
        saveConfiguration(change, { rows(item) }) { method, key, _ ->
            assertEquals("POST",method)
            assertEquals("_shm",key)
            post++
            raw.getJSONObject("cache").put("config",false)
        }
        assertEquals(1,post)
        assertTrue(raw.getJSONObject("cache").getBoolean("template"))
        assertThrows(ConnectionIssue.Failure::class.java) {
            saveConfiguration(change,{ rows(item) }) { _,_,_ -> fail("Повторная запись") }
        }
    }

    @Test fun missingKeyDoesNotNeedEmptyIntermediateObject() {
        val form = configEditors(SettingsTab.BRAND,emptyList()).getValue("Брендинг").single()
        val change = configChange(form,mapOf("name" to "Пример"))
        var db = rows()
        saveConfiguration(change,{ db }) { method, path, body ->
            assertEquals("PUT",method)
            assertEquals("",path)
            assertEquals("company",body.getString("key"))
            assertEquals("Пример",body.getJSONObject("value").getString("name"))
            db = rows(body)
        }
    }

    @Test fun placeholderAndPercentageValidation() {
        val forms = configEditors(SettingsTab.GENERAL,emptyList())
        val billing = forms.getValue("Биллинг").single()
        for (invalid in listOf("-1","101","NaN","")) {
            assertThrows(IllegalArgumentException::class.java) {
                configChange(billing,mapOf("partner.income_percent" to invalid))
            }
        }
        val mail = forms.getValue("Почта").single()
        assertThrows(IllegalArgumentException::class.java) {
            configChange(mail,mapOf("email_verify.message" to "Код {{ link }}"))
        }
        val valid = configChange(mail,mapOf("email_verify.message" to "Код {{ code }}"))
        assertEquals("Код {{ code }}",valid.patch.getJSONObject("email_verify").getString("message"))
    }

    @Test fun editedBotDoesNotOverwriteCredentialsOrNeighbors() {
        val item = entry("telegram",JSONObject("""{"test":{"token":"hidden-test","description":"before"},
            "other":{"secret":"hidden-test"}}"""))
        val form = edit(SettingsTab.BOTS,item,"test")
        assertFalse(form.fields.any { it.initial.contains("hidden-test") })
        val patch = configChange(form,mapOf("test.description" to "after","test.token" to "")).patch
        assertEquals(1,patch.length())
        assertEquals(1,patch.getJSONObject("test").length())
        assertFalse(patch.toString().contains("hidden-test"))
        assertThrows(IllegalArgumentException::class.java) { configChange(form,emptyMap()) }
    }

    @Test fun jsonCannotClearMaskedOrMissingFields() {
        val item = entry("company",JSONObject("""{"name":"old","secret":"hidden-test","theme":{"number":4}}"""))
        val form = edit(SettingsTab.ALL,item,"company")
        val initial = form.fields.single().initial
        assertFalse(initial.contains("hidden-test"))
        val updated = JSONObject(initial).put("name","new")
        val patch = configChange(form,mapOf("value" to updated.toString())).patch
        assertEquals(1,patch.length())
        assertEquals("new",patch.getString("name"))
        for (invalid in listOf("{}","{","[]",initial+" trailing",JSONObject(initial).put("secret","removed").toString())) {
            assertThrows(IllegalArgumentException::class.java) { configChange(form,mapOf("value" to invalid)) }
        }
    }

    @Test fun verificationsDoNotRetryWrites() {
        val row = entry("company",JSONObject().put("name","A"))
        val change = configChange(edit(SettingsTab.BRAND,row,"Брендинг"),mapOf("name" to "B"))
        var calls = 0
        assertThrows(ConnectionIssue.Failure::class.java) {
            saveConfiguration(change, { rows(row) }) { _,_,_ -> calls++ }
        }
        assertEquals(1,calls)
        assertEquals(configVersion(JSONObject("""{"b":1,"a":"abc"}""")),
            configVersion(JSONObject("""{"a":"abc","b":1}""")))
    }
}

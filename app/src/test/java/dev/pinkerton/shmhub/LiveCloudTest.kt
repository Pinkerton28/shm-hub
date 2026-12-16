package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveCloudTest {
    private val rate=JSONObject("""{"currency":"TST","nominal":100,"value":12.5}""")
    private val system=JSONObject("""{"name":"demo","title":"Тест","version":"2","price":0,"fields":[
        {"name":"name","required":true,"type":"text"},{"name":"secret","required":true},
        {"name":"weight","type":"number","min":1,"max":100},{"name":"show_for_client","type":"checkbox"},
        {"name":"scope","type":"multiselect","options":[{"value":"test","label":"Проба"}]}]}""")
    private val config=JSONObject("""{"demo":{"name":"Основа","secret":"fixture","version":"1","weight":10},
        "demo_2":{"name":"Копия","paysystem":"demo","weight":23}}""")

    @Test fun currencyUsesQuoteForWholeNominal() {
        for ((mode,expected) in mapOf("" to "12.5000","numeric" to "15.2500","percent" to "12.8438","fixed" to "2.7500")) {
            assertEquals(expected,adjusted(rate,mode,"2,75").toPlainString())
            val cmd=CloudChange.rate(rate,mode,"2,75")
            val patch=cmd.body!!.getJSONObject("currencies").getJSONObject("TST")
            assertEquals(mode,patch.getString("addition_type"))
            assertEquals(if (mode.isBlank()) 0.0 else 2.75,patch.getDouble("addition_value"),0.0)
        }
        assertThrows(IllegalArgumentException::class.java) { adjusted(rate,"percent","-100") }
        assertTrue(JSONObject().cloudRates().isEmpty())
    }

    @Test fun paymentLinkRequiresHttpsAndPositiveAmount() {
        val link="https://example.invalid/pay?amount="
        assertEquals(link+"20.50",cloudPaymentUrl(link,"20,50"))
        for (sum in listOf("-2","0","2&x=3","9.999"))
            assertThrows(IllegalArgumentException::class.java) { cloudPaymentUrl(link,sum) }
        assertThrows(IllegalArgumentException::class.java) { cloudPaymentUrl("http://example.invalid/","1") }
    }

    @Test fun accountChallengeDoesNotRevealPassword() {
        val pass="Example#71"
        val email="local@example.invalid"
        val cmd=CloudChange.account(CloudAction.REGISTER,email,pass)
        assertFalse(cmd.summary.toString().contains(pass))
        assertEquals("email",cmd.body!!.getString("login_type"))
        val gw=CloudGateway({ error("Не запрошено") },{ JSONObject("""{"email_validation_required":1,"email_validation":"code"}""") })
        gw.apply(cmd)
        assertEquals(CloudAction.REGISTER,cmd.follow)
        assertThrows(ConnectionIssue.Failure::class.java) { gw.apply(cmd) }
        assertThrows(IllegalArgumentException::class.java) { CloudChange.account(CloudAction.REGISTER,email,"short") }
        assertThrows(IllegalArgumentException::class.java) { CloudChange.account(CloudAction.RESET,email,pass,"123") }
    }

    @Test fun purchaseRechecksAccountAndPrice() {
        system.put("price",10)
        val cmd=CloudChange.purchase(CloudAction.BUY,"test",system)
        assertEquals("GET",cmd.action.method)
        assertEquals(mapOf("ps" to "demo"),cmd.query)
        val gw=CloudGateway({ e ->
            if (e==Endpoint.CLOUD) JSONObject().put("login","test")
            else JSONObject().put("data",JSONArray().put(system.copyJson().put("price",20)))
        },{ error("Запрещено списание по новой цене") })
        assertThrows(ConnectionIssue.Failure::class.java) { gw.apply(cmd) }
        assertThrows(ConnectionIssue.Failure::class.java) { gw.apply(cmd) }
    }

    @Test fun renewalUsesNextAndStopIsMinusOne() {
        val plan=JSONObject("""{"service_id":10,"next":11,"price":300,"price_next":400}""")
        val cmd=CloudChange.purchase(CloudAction.RENEW,"test",plan,JSONObject())
        assertEquals(11,cmd.body!!.getInt("service_id"))
        assertTrue(cmd.summary.values.any { it.contains("400") })
        val stop=CloudChange.purchase(CloudAction.RENEW,"test",JSONObject().put("service_id",-1))
        assertEquals(-1,stop.body!!.getInt("service_id"))
        assertNull(CloudGateway({ JSONObject().put("absent",true) },{ error("Лишний вызов") }).subscription())
    }

    @Test fun providerCopiesAndUpdates() {
        val provider=paymentCatalog(listOf(system),config,emptyList()).single()
        assertTrue(provider.needsUpdate)
        assertEquals("demo_3",provider.nextKey)
        val cmd=provider.save("demo",mapOf("name" to "Новая","secret" to "","scope" to "test"),emptySet())
        val patch=cmd.body!!.getJSONObject("demo")
        assertFalse(patch.has("secret"))
        assertEquals("2",patch.getString("need_update_to"))
        assertEquals("test",patch.getJSONArray("scope").getString(0))
        val copy=provider.save("demo_2",emptyMap(),setOf("name")).body!!.getJSONObject("demo_2")
        assertTrue(copy.has("weight") && copy.isNull("weight"))
        assertFalse(copy.has("secret"))
        assertThrows(IllegalArgumentException::class.java) { CloudChange.provider(config,"demo","demo",null,emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { provider.save("demo",mapOf("weight" to "101"),emptySet()) }
    }

    @Test fun unavailableCatalogAndConcurrentSettings() {
        val provider=paymentCatalog(emptyList(),config,listOf(system)).single()
        assertEquals("demo",provider.name)
        assertTrue(provider.fields.any { it.key=="scope" })
        val cmd=provider.save("demo",mapOf("weight" to "20"),emptySet())
        config.getJSONObject("demo").put("weight",99)
        val gw=CloudGateway({ JSONObject().put("data",JSONArray().put(config)) },{ error("Лишняя запись") })
        assertThrows(ConnectionIssue.Failure::class.java) { gw.apply(cmd) }
    }
}

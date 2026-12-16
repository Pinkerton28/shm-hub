package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdminActionsTest {
    private val key = AdminKey("fixture","Телефон")
    private val config = JSONObject("""{"demo":{"chat_id":"42","template_id":"demo","token":"dummy","secret":"local","oidc_enabled":true}}""")
    private val bot = BotInfo("demo",configVersion(config),"https://example.org","demo","42",true,defaultUpdates)
    private fun data(item:JSONObject) = JSONObject().put("data",JSONArray().put(item))
    private fun configReply() = data(JSONObject().put("key","telegram").put("value",config))

    @Test fun safeguardsRequireAvailableMethods() {
        val single = AccessState(false,true,listOf(key))
        assertThrows(IllegalArgumentException::class.java) { single.checkAction(AdminAction.REMOVE,key.id) }
        single.checkAction(AdminAction.PASSWORD_ON,"")
        assertThrows(IllegalArgumentException::class.java) { single.checkAction(AdminAction.SETUP,"") }
        val empty = AccessState(false,false,emptyList())
        assertThrows(IllegalArgumentException::class.java) { empty.checkAction(AdminAction.PASSWORD_OFF,"") }
        assertThrows(IllegalArgumentException::class.java) { empty.checkAction(AdminAction.RENAME,key.id) }
        assertThrows(IllegalArgumentException::class.java) { AdminChange(AdminAction.ENABLE,code="12") }
    }

    @Test fun onlyPasskeyDisablesOtpAndAllowsPasswordRestoration() {
        var disabled = false
        var otp = true
        val gateway = AdminGateway({ endpoint ->
            data(when (endpoint) {
                Endpoint.PASSKEYS -> JSONObject().put("credentials",JSONArray().put(JSONObject().put("id",key.id)))
                Endpoint.OTP_STATUS -> JSONObject().put("enabled",otp)
                Endpoint.PASSWORD_STATUS -> JSONObject().put("password_auth_disabled",disabled)
                else -> error("Неожиданный запрос")
            })
        },{ change,body ->
            assertNull(body)
            assertEquals(Endpoint.PASSWORD_STATUS,change.endpoint)
            disabled = change.action.method == "DELETE"
            otp = false
            data(JSONObject().put("success",1))
        },{ error("Не нужна конфигурация") })
        gateway.apply(AdminChange(AdminAction.PASSWORD_OFF))
        assertTrue(disabled && !otp)
        gateway.apply(AdminChange(AdminAction.PASSWORD_ON))
        assertFalse(disabled || otp)
    }

    @Test fun registrationIsBoundToPanel() {
        val server = serverAddress("https://panel.example.org")
        val opts = JSONObject().put("challenge","a".repeat(43)).put("rp",JSONObject().put("id","example.org"))
        assertTrue(registrationOptions(server,data(opts)).isNotBlank())
        opts.getJSONObject("rp").put("id","example.com")
        assertThrows(ConnectionIssue.Failure::class.java) { registrationOptions(server,data(opts)) }
    }

    @Test fun keyLifecycleChecksServerState() {
        var keys = JSONArray()
        val gateway = AdminGateway({ endpoint ->
            data(when (endpoint) {
                Endpoint.PASSKEYS -> JSONObject().put("credentials",keys)
                Endpoint.OTP_STATUS -> JSONObject().put("enabled",0)
                Endpoint.PASSWORD_STATUS -> JSONObject().put("password_auth_disabled",0)
                else -> error("Лишний запрос")
            })
        },{ change,body ->
            keys = if (change.action == AdminAction.REMOVE) {
                assertEquals(key.id,change.query()["credential_id"])
                JSONArray()
            } else JSONArray().put(JSONObject().put("id",body!!.getString("credential_id")).put("name",change.name))
            data(JSONObject().put("success",1))
        },{ error("Лишняя запись") })
        gateway.apply(AdminChange(AdminAction.REGISTER,name=key.name),JSONObject().put("credential_id",key.id))
        gateway.apply(AdminChange(AdminAction.RENAME,key,name="Новый"))
        gateway.apply(AdminChange(AdminAction.REMOVE,key))
        assertEquals(0,keys.length())
    }

    @Test fun webhookUsesProfileAndPreservesFields() {
        val change = AdminChange(AdminAction.SET_HOOK,bot=bot,url=bot.url,updates=defaultUpdates)
        val gateway = AdminGateway({ configReply() },{ cmd,body ->
            assertEquals(Endpoint.BOT_SET,cmd.endpoint)
            assertEquals("demo",body!!.getString("tg_profile"))
            assertTrue(body.has("secret") && body.has("token"))
            assertEquals(5,body.getJSONArray("allowed_updates").length())
            JSONObject().put("ok",true).put("result",true)
        },{ saved ->
            val item = saved.patch.getJSONObject("demo")
            assertTrue(item.getBoolean("oidc_enabled") && item.getBoolean("webhook_set"))
            assertEquals(bot.url,saved.patch.getString("webhook_url"))
        })
        gateway.apply(change)
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(change) }
        assertThrows(IllegalArgumentException::class.java) { AdminChange(AdminAction.SET_HOOK,bot=bot,url="http://example.org") }
    }

    @Test fun noSilentExternalRetryOrFalseSuccess() {
        val gateway = AdminGateway({ configReply() },{ _,_ -> JSONObject().put("ok",true).put("result",true) },
            { error("Запись отклонена") })
        val error = assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(AdminChange(AdminAction.DROP_HOOK,bot=bot)) }
        assertTrue(error.reason.contains("Telegram изменил"))
        config.put("other",true)
        val changed = AdminGateway({ configReply() },{ _,_ -> error("Нельзя отправлять") },{ error("Нельзя сохранять") })
        assertThrows(ConnectionIssue.Failure::class.java) { changed.apply(AdminChange(AdminAction.SEND,bot=bot)) }
    }

    @Test fun telegramTestsAndUpdateMasking() {
        val gateway = AdminGateway({ configReply() },{ cmd,body ->
            if (cmd.action == AdminAction.SEND) assertEquals("42",body!!.getString("chat_id"))
            JSONObject().put("ok",true).put("result",JSONArray().put(JSONObject().put("token","hidden_fixture")))
        },{ error("Лишняя запись") })
        gateway.apply(AdminChange(AdminAction.SEND,bot=bot))
        val updates = AdminChange(AdminAction.UPDATES,bot=bot)
        gateway.apply(updates)
        assertFalse(updates.result!!.contains("hidden_fixture"))
        assertEquals(23,updateTypes.distinct().size)
        assertEquals(50,webhookSecret().length)
    }
}

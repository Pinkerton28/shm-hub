package dev.pinkerton.shmhub

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PanelLoginTest {
    private val admin = serverAddress("https://panel.example.org:8443")

    @Test fun loginWithoutProvidersOrBrandStillWorks() {
        val info = panelLogin(JSONObject("""{"auth":1,"oauth2":{"providers":{}}}"""),null)
        assertFalse(info.keycloak)
        assertFalse(info.passkey)
        assertEquals("",info.company)
    }

    @Test fun panelFlagsAndBrand() {
        val methods = JSONObject("""{"oauth2":{"providers":{"keycloak":true}},"passkey":{"enabled":1}}""")
        val company = JSONObject("""{"name":"Компания","logoUrl":"/logo.png"}""")
        val info=panelLogin(methods,company)
        assertTrue(info.keycloak && info.passkey)
        assertEquals("Компания",info.company)
        assertEquals("https://panel.example.org:8443/logo.png",backgroundUrl(admin,info.logo).toString())
        val providers=methods.getJSONObject("oauth2").getJSONObject("providers")
        providers.put("keycloak",JSONObject().put("enabled",true))
        assertTrue(panelLogin(methods,company).keycloak)
        providers.put("keycloak",JSONObject().put("enabled",false))
        assertFalse(panelLogin(methods,company).keycloak)
        providers.put("keycloak",false)
        assertFalse(panelLogin(methods,company).keycloak)
    }

    @Test fun onlyExactPanelAndMatchingAttemptCanFinishLogin() {
        val start = keycloakStart(admin,"once").toHttpUrl()
        assertEquals("/shm/v1/oauth2/start/keycloak",start.encodedPath)
        val back = requireNotNull(start.queryParameter("return_url"))
        assertEquals("https://panel.example.org:8443/login?hub_attempt=once",back)
        val ok = "$back&oauth2_status=success"
        assertEquals(OAuthStep.SUCCESS,keycloakStep(admin,"once",ok))
        for (location in listOf(ok.replace("8443","8444"),ok.replace("panel.","other."),
            ok.replace("https:","http:"),ok.replace("once","other"),"$ok&oauth2_status=error",
            ok.replace("success","error"),"file:///tmp/login","$ok#other"))
            assertNotEquals(OAuthStep.SUCCESS,keycloakStep(admin,"once",location))
    }

    @Test fun noAmbiguousCookieAndNoOrdinaryUser() {
        assertTrue(keycloakSession("other=test; session_id=fixture")=="fixture")
        assertNull(keycloakSession("session_id=a; session_id=b"))
        assertNull(keycloakSession("other=fixture"))
        assertFalse(keycloakAdmin(JSONObject("""{"data":[{"user_id":42,"gid":2}]}""")))
        assertFalse(keycloakAdmin(JSONObject("""{"data":[]}""")))
        assertTrue(keycloakAdmin(JSONObject("""{"data":[{"user_id":42,"gid":1}]}""")))
    }

    @Test fun allThemeModes() {
        for (system in listOf(true,false)) {
            assertEquals(system,HubTheme.SYSTEM.dark(system))
            assertTrue(HubTheme.DARK.dark(system))
            assertFalse(HubTheme.LIGHT.dark(system))
        }
    }

    @Test fun newKeyValidationAndReadback() {
        for (name in listOf("", " ", "a".repeat(33),"_shm"))
            assertThrows(IllegalArgumentException::class.java) { ConfigKeyChange(name,null) }
        assertThrows(IllegalArgumentException::class.java) { ConfigKeyChange("test",null,"false") }
        val cmd=ConfigKeyChange("demo",null,"[1,2]")
        var data=JSONObject("""{"data":[]}""")
        cmd.apply({ data },{
            data=JSONObject("""{"data":[{"key":"demo","value":[1,2]}]}""")
            JSONObject().put("status",200)
        })
        assertThrows(ConnectionIssue.Failure::class.java) { cmd.apply({ data },{ error("Повтор") }) }
        val collision = ConfigKeyChange("demo",null)
        assertThrows(ConnectionIssue.Failure::class.java) { collision.apply({ data },{ error("Повтор") }) }
    }

    @Test fun protectedAndStaleKeysAreNotDeleted() {
        val row = JSONObject("""{"key":"test","value":{"n":1}}""")
        val cmd = ConfigKeyChange("test",configKeyVersion(row))
        assertEquals(mapOf("key" to "test"),cmd.query)
        assertNull(cmd.body)
        assertThrows(IllegalArgumentException::class.java) { ConfigKeyChange("_shm","v") }
        assertThrows(ConnectionIssue.Failure::class.java) {
            cmd.apply({ JSONObject("""{"data":[{"key":"test","value":{"n":2}}]}""") },{ error("Удаление") })
        }
    }
}

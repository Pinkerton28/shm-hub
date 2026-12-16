package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PasskeyTest {
    private val admin = serverAddress("admin.example.org")
    private fun options(domain: String) = JSONObject().put("challenge", "a".repeat(43))
        .put("rpId", domain).put("userVerification", "required")

    @Test fun acceptsPanelOrParentDomain() {
        for (domain in listOf("admin.example.org", "example.org")) {
            val reply = JSONObject().put("data", org.json.JSONArray().put(options(domain)))
            val request = JSONObject(passkeyOptions(admin, reply))
            assertEquals(domain, request.getString("rpId"))
            assertEquals("required", request.getString("userVerification"))
            assertFalse(request.has("origin"))
        }
    }

    @Test fun rejectsUnrelatedRelyingPartyAndPublicSuffix() {
        for (domain in listOf("org", "other.org", "ample.org", "example.org:443", "auth.example.org")) {
            assertThrows(ConnectionIssue.Failure::class.java) { passkeyOptions(admin, options(domain)) }
        }
        assertThrows(ConnectionIssue.Failure::class.java) {
            passkeyOptions(serverAddress("admin.example.co.uk"), options("co.uk"))
        }
        assertThrows(ConnectionIssue.Failure::class.java) {
            passkeyOptions(admin, options("example.org").put("challenge", ""))
        }
    }

    @Test fun onlyWebAuthnAssertionSentToShm() {
        val body = passkeyBody("""{"type":"public-key","id":"fixture","rawId":"fixture",
            "response":{"clientDataJSON":"test","authenticatorData":"data","signature":"fixture",
            "extra":"discard"},"clientExtensionResults":{}}""")
        assertEquals("fixture", body.getString("credential_id"))
        assertEquals(3, body.length())
        val response = body.getJSONObject("response")
        assertTrue(response.isNull("userHandle"))
        assertFalse(response.has("extra"))
        assertEquals("test", response.getString("clientDataJSON"))
    }
}

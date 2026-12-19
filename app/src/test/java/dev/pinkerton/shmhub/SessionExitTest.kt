package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionExitTest {
    @Test fun onlyCurrentSessionIsSentWithGateCookie() {
        assertEquals("session_id=current",sessionExitCookie("","current"))
        assertEquals("gate=a; session_id=current",sessionExitCookie("gate=a; session_id=old","current"))
        assertThrows(IllegalArgumentException::class.java) { sessionExitCookie("","bad; other=cookie") }
    }

    @Test fun serverMustRejectSessionAfterLogout() {
        val ok = { JSONObject().put("status",0) }
        assertTrue(confirmSessionExit(ok) { throw ConnectionIssue.SignIn() })
        assertFalse(confirmSessionExit(ok) { })
        assertFalse(confirmSessionExit(ok) { throw java.io.IOException() })
        assertFalse(confirmSessionExit({ throw ConnectionIssue.SignIn() }) { fail() })
        assertFalse(confirmSessionExit({ JSONObject() }) { fail() })
    }

    private val item = LiveTemplate("old","saved",JSONObject().put("mode","plain"),JSONObject())
    private val next = LiveTemplate("new",item.text,item.settings,item.meta)
    private val draft = Document("не сохранено","JSON")

    @Test fun renameRebasesMatchingDraftAndKeepsTabOrder() {
        val drafts = mutableMapOf("old" to (item.version to draft))
        val tabs = mutableListOf("first","old","last")
        moveTemplateState(item,"new",drafts,tabs)
        assertEquals(mapOf("new" to (next.version to draft)),drafts)
        assertEquals(listOf("first","new","last"),tabs)
    }

    @Test fun staleDraftStillRequiresComparisonAfterRename() {
        val drafts = mutableMapOf("old" to ("stale" to draft))
        val tabs = mutableListOf("old","new")
        moveTemplateState(item,"new",drafts,tabs)
        assertEquals("stale",drafts.getValue("new").first)
        assertEquals(listOf("new"),tabs)
    }

    @Test fun existingDraftIsNeverOverwritten() {
        val drafts = mutableMapOf("old" to (item.version to draft),"new" to ("prior" to Document("другой")))
        val before = drafts.toMap()
        moveTemplateState(item,"new",drafts,mutableListOf())
        assertEquals(before,drafts)
    }
}

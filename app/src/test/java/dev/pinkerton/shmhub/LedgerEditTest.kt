package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LedgerEditTest {
    private val target = BillingTarget(CardKind.SERVICE, 42, 17)
    private val service = JSONObject("""{"user_id":17,"user_service_id":42,"service_id":5,"status":"ACTIVE","auto_bill":1,"settings":{"quota":3,"token":"dummy"}}""")
    private val plan = PlanOption(8, "Тест", "100", "1", false, "v1")

    @Test fun orderDefaultsAndValidation() {
        fun order(cost: String = "", months: String = "", json: String = "{}") =
            LedgerCommand(LedgerAction.ORDER, 17, null, LedgerDraft(plan, cost, months, json = json)).payload()!!
        assertFalse(order().has("cost"))
        assertFalse(order().has("months"))
        assertEquals(125.45, order("125,45").getDouble("cost"), 0.001)
        assertThrows(IllegalArgumentException::class.java) { order("-1") }
        assertThrows(IllegalArgumentException::class.java) { order(months = "1.0124") }
        assertThrows(IllegalArgumentException::class.java) { order(json = "[]") }
    }

    @Test fun editPreservesHiddenFieldsAndRejectsStaleData() {
        val state = ledgerSnapshot(target, service)
        val draft = LedgerDraft(autoBill = true, json = JSONObject(state.json!!).put("quota", 5).toString())
        val edit = LedgerCommand(LedgerAction.EDIT, 17, state, draft)
        val body = edit.payload(JSONObject(service.toString()))!!
        assertFalse(body.has("auto_bill"))
        assertEquals("dummy", body.getJSONObject("settings").getString("token"))
        assertEquals(5, body.getJSONObject("settings").getInt("quota"))
        assertThrows(ConnectionIssue.Failure::class.java) { edit.payload(service.put("next", 8)) }
        assertThrows(ConnectionIssue.Failure::class.java) { ledgerSnapshot(target, service.put("user_id", 9)) }
    }

    @Test fun statusAndOwnership() {
        fun actions(status: String) = ledgerSnapshot(target, service.put("status", status))
        assertTrue(actions("REMOVED").actions().isEmpty())
        assertFalse(actions("ACTIVE").actions().contains(LedgerAction.DELETE))
        val deletion = LedgerCommand(LedgerAction.DELETE, 17, actions("NOT PAID"), LedgerDraft())
        assertNull(deletion.payload())
        assertEquals(mapOf("user_service_id" to "42", "user_id" to "17"), deletion.query())
        val wrongUser = LedgerCommand(LedgerAction.ACTIVATE, 18, actions("BLOCK"), LedgerDraft())
        assertThrows(IllegalArgumentException::class.java) { wrongUser.payload() }
    }

    @Test fun tariffModes() {
        fun change(mode: ChangeMode) = LedgerCommand(LedgerAction.CHANGE, 17,
            ledgerSnapshot(target, service), LedgerDraft(plan, mode = mode)).payload()!!
        assertEquals(0, change(ChangeMode.LATER).getInt("finish_active"))
        assertThrows(IllegalArgumentException::class.java) { change(ChangeMode.PARTIAL) }
    }

    @Test fun withdrawalRequiresUnchangedPreviewAndCannotRepeat() {
        val charge = JSONObject("""{"user_id":17,"withdraw_id":77,"service_id":5,"user_service_id":42,"total":110}""")
        val state = ledgerSnapshot(BillingTarget(CardKind.WITHDRAWAL, 77, 17), charge)
        val edit = LedgerCommand(LedgerAction.WITHDRAW, 17, state,
            LedgerDraft(cost = "100", months = "1", quantity = "1", discount = "0", bonus = "0"))
        fun response(row: JSONObject) = JSONObject().append("data", row)
        var calls = 0
        val gateway = LedgerGateway({ endpoint, _ ->
            response(if (endpoint == Endpoint.SERVICES) service.put("withdraw_id", 77) else charge)
        }, { _, body ->
            assertEquals(1, body!!.getInt("dry_run"))
            response(JSONObject(charge.toString()).put("total", 100).put("qnt", ++calls))
        })
        assertFalse(edit.payload()!!.has("dry_run"))
        val preview = gateway.calculate(edit)
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(edit, preview) }
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(edit, preview) }
        assertEquals(2, calls)
    }
}

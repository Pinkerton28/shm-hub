package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServerEditTest {
    private val server = ServerKind.SERVER
    private val row = JSONObject("""{"server_id":8,"server_gid":5,"name":"Тест","host":"localhost","transport":"ssh",
        "enabled":1,"settings":{"key_id":7,"template_id":"demo","token":"hidden","custom":3}}""")
    private val target = ServerTarget(server,8)
    private val source = ServerSource(target,row)
    private fun change(action:ServerAction, v:Map<String,String> = source.inputs) =
        ServerChange(server,action,source,v,source.extra!!)
    private fun reply(r:JSONObject) = JSONObject().put("data",JSONArray().put(r))

    @Test fun actionsAndSecrets() {
        val copy = change(ServerAction.COPY)
        assertFalse(copy.body(row)!!.has("server_id"))
        val edit = change(ServerAction.EDIT,source.inputs + ("enabled" to "0"))
        val saved = edit.body(row)!!
        assertEquals(0,saved.getInt("enabled"))
        assertEquals(8,saved.getInt("server_id"))
        assertEquals("hidden",saved.getJSONObject("settings").getString("token"))
        assertFalse(edit.summary.toString().contains("hidden"))
        val remove = change(ServerAction.DELETE)
        assertNull(remove.body(row))
        assertEquals(mapOf("server_id" to "8"),remove.query)
    }

    @Test fun diagnosticsUseSettingsAndPipeline() {
        for (action in listOf(ServerAction.SSH,ServerAction.INIT)) {
            val current = JSONObject(row.toString())
            if (action == ServerAction.SSH) current.getJSONObject("settings").apply {
                remove("template_id")
                put("cmd","echo saved")
            }
            val item = ServerSource(target,current)
            val cmd = ServerChange(server,action,item,item.inputs,item.extra!!)
            val gw = ServerGateway({ endpoint,_ ->
                reply(if (endpoint == Endpoint.SERVERS) current else JSONObject("""{"group_id":5,"transport":"ssh"}"""))
            },{ change,body ->
                assertEquals(if (action == ServerAction.SSH) Endpoint.SSH_TEST else Endpoint.SSH_INIT,change.endpoint)
                assertEquals("PUT",change.action.method)
                assertEquals("localhost",body!!.getString("host"))
                assertEquals(7,body.getInt("key_id"))
                assertEquals(8,body.getInt("server_id"))
                if (action == ServerAction.SSH) {
                    assertEquals(setOf("host","key_id","server_id","cmd"),body.keys().asSequence().toSet())
                    assertEquals("uname",body.getString("cmd"))
                    assertEquals(7,body.getInt("key_id"))
                } else assertEquals("demo",body.getString("template_id"))
                assertFalse(body.has("settings"))
                reply(JSONObject().put("pipeline_id",99))
            })
            gw.apply(cmd)
            assertEquals(99L,cmd.resultId)
            assertThrows(ConnectionIssue.Failure::class.java) { gw.apply(cmd) }
        }
        assertThrows(IllegalArgumentException::class.java) { change(ServerAction.MAIL) }
        assertThrows(IllegalArgumentException::class.java) {
            change(ServerAction.INIT,source.inputs + mapOf("mode" to "cmd","cmd" to "true"))
        }
    }

    @Test fun mailPreservesPasswordUnlessCleared() {
        val smtp = JSONObject("""{"server_id":8,"server_gid":5,"transport":"mail","host":"localhost","name":"Почта",
            "settings":{"password":"dummy","template_id":"letter"}}""")
        val item = ServerSource(target,smtp)
        assertFalse(item.inputs.containsKey("password"))
        val cmd = ServerChange(server,ServerAction.MAIL,item,item.inputs)
        ServerGateway({ endpoint,_ ->
            reply(if (endpoint == Endpoint.SERVERS) smtp else JSONObject("""{"group_id":5,"transport":"mail"}"""))
        },{ change,body ->
            assertEquals(Endpoint.MAIL_TEST,change.endpoint)
            assertEquals("POST",change.action.method)
            assertEquals(8,body!!.getInt("server_id"))
            assertTrue(body.getJSONObject("settings").has("password"))
            JSONObject().put("status",200)
        }).apply(cmd)
        val clear = ServerChange(server,ServerAction.EDIT,item,item.inputs+("clear_password" to "1"))
        assertFalse(clear.body(smtp)!!.getJSONObject("settings").has("password"))
    }

    @Test fun changedTransportAndStaleRowsStopBeforeWriting() {
        for (transport in listOf("mail","ssh")) {
            val gw = ServerGateway({ endpoint,_ ->
                reply(if (endpoint == Endpoint.SERVERS) {
                    if (transport == "ssh") JSONObject(row.toString()).put("enabled",0) else row
                } else JSONObject().put("group_id",5).put("transport",transport))
            },{ _,_ -> error("Запись недопустима") })
            assertThrows(ConnectionIssue.Failure::class.java) { gw.apply(change(ServerAction.EDIT)) }
        }
    }

    @Test fun keyRenameSendsOnlyNameAndId() {
        val key = ServerSource(ServerTarget(ServerKind.KEY,3),JSONObject("""{"name":"old","id":3}"""))
        val rename = ServerChange(ServerKind.KEY,ServerAction.EDIT,key,mapOf("name" to "new","private_key" to "ignore"))
        assertEquals(setOf("name","id"),rename.body(null)!!.keys().asSequence().toSet())
        assertThrows(IllegalArgumentException::class.java) {
            ServerChange(ServerKind.KEY,ServerAction.CREATE,null,mapOf("name" to "a","public_key" to "PRIVATE KEY"))
        }
    }

    @Test fun sshNeverUsesTemplateOrCustomInput() {
        assertThrows(IllegalArgumentException::class.java) {
            change(ServerAction.SSH,source.inputs.minus("template_id") + ("mode" to "cmd"))
        }
        val clean = JSONObject(row.toString()).put("settings",JSONObject().put("key_id",7))
        val item = ServerSource(target,clean)
        val cmd = ServerChange(server,ServerAction.SSH,item,item.inputs + ("template_id" to "draft"))
        assertFalse(cmd.body(clean)!!.has("template_id"))
        for (field in listOf("template_id","shell","stdin")) {
            val changed = JSONObject(clean.toString()).apply { getJSONObject("settings").put(field,"custom") }
            assertThrows(ConnectionIssue.Failure::class.java) { cmd.body(changed) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerChange(server,ServerAction.SSH,item,item.inputs.minus("key_id"))
        }
    }

    @Test fun emptyArrayOnlyConfirmsMailSubmission() {
        assertEquals(0,serverReply(Endpoint.MAIL_TEST," [ ]\n").length())
        assertEquals("error",serverReply(Endpoint.MAIL_TEST,"""{"error":"error"}""").getString("error"))
        for (invalid in listOf("","[1]","[]error","null"))
            assertThrows(org.json.JSONException::class.java) { serverReply(Endpoint.MAIL_TEST,invalid) }
        assertThrows(org.json.JSONException::class.java) { serverReply(Endpoint.SSH_TEST,"[]") }
    }
}

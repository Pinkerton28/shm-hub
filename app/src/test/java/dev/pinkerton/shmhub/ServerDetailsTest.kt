package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServerDetailsTest {
    private val target = ServerTarget(ServerKind.SERVER, 5)
    private fun reply(vararg rows: JSONObject) = JSONObject().put("data", JSONArray(rows.toList()))
    private fun server(transport: String, settings: JSONObject) = JSONObject()
        .put("server_id",5).put("server_gid",7).put("transport",transport)
        .put("name","Тест").put("host","host.example.org").put("settings",settings)
    private fun ServerDetails.field(label: String) = fields.single { it.label == label }.text

    @Test fun mailUsesSettingsAndMasksPassword() {
        val options = JSONObject().put("password","private-example").put("user","demo")
            .put("max_services",0).put("from","demo@example.org").put("bcc","test@example.org")
            .put("template_id","mail")
        val row = server("mail", options).put("max_services",88)
        val data = loadServerDetails(target) { endpoint, _ ->
            when (endpoint) {
                Endpoint.SERVERS -> reply(row)
                Endpoint.SERVER_GROUPS -> reply(JSONObject().put("group_id",7).put("name","Почта"))
                else -> error("Непредусмотренный маршрут")
            }
        }
        assertEquals("0", data.field("Огр. кол-ва услуг"))
        assertEquals("Задан",data.field("Пароль"))
        assertEquals("demo@example.org",data.field("Отправитель (FROM)"))
        assertEquals("test@example.org",data.field("Скрытая Копия (Bcc)"))
        assertFalse(data.settings!!.contains("private-example"))
        assertEquals("mail", data.template)
        assertEquals("server-group:7",data.links.single().route)
    }

    @Test fun sshCanOpenBoundKeyAndKeepsServerWhenRelatedAccessIsDenied() {
        val row = server("ssh", JSONObject().put("cmd","example").put("template_id","unused").put("key_id",12))
        val data = loadServerDetails(target) { endpoint, _ ->
            if (endpoint == Endpoint.SERVERS) reply(row) else throw ConnectionIssue.Failure("Нет прав")
        }
        assertEquals("example",data.command)
        assertTrue(data.template.isEmpty())
        assertEquals("Команду", data.field("Использовать"))
        assertEquals("identity:12",data.links.single { it.label=="Ключ" }.route)
        assertEquals("https://host.example.org:443",visibleHost("https://demo:test@host.example.org:443/path?code=x"))
        assertEquals(target,ServerTarget.parse(target.route))
        assertNull(ServerTarget.parse("server:-1"))
        assertNull(ServerTarget.parse("identity:2:1"))
    }

    @Test fun keyDetailsUseOnlyPublicFieldsAndKeepFullLength() {
        val key = ServerTarget(ServerKind.KEY, 18)
        val public = "ssh-ed25519 " + "x".repeat(780)
        val row = JSONObject().put("id",18).put("name","example").put("public_key",public)
            .put("private_key","hidden-example").put("fingerprint","example")
        val data = loadServerDetails(key) { endpoint, params ->
            assertEquals(Endpoint.IDENTITIES, endpoint)
            assertEquals(18,JSONObject(params.getValue("filter")).getInt("id"))
            reply(row)
        }
        assertEquals(public,data.publicKey)
        assertEquals("example",data.fingerprint)
        assertNull(data.settings)
        assertTrue(loadServerDetails(key) { _, _ ->
            reply(row.put("public_key","-----BEGIN OPENSSH PRIVATE KEY-----"))
        }.publicKey.isEmpty())
    }

    @Test fun exactRelationsAndFilters() {
        val params = ReadQuery(ReadSection.SERVERS, "key_id", "9", status="0").parameters()
        val filter = JSONObject(params.getValue("filter"))
        assertEquals(9,filter.getJSONObject("settings").getInt("key_id"))
        assertEquals("0",filter.getString("enabled"))
        assertEquals("По одному (где больше услуг)",distributionName("by-one"))
        assertEquals("Равномерно (где меньше услуг)",distributionName("evenly"))
        assertEquals("Случайно",distributionName("random"))
        val group = loadServerDetails(ServerTarget(ServerKind.GROUP,7)) { _, _ ->
            reply(JSONObject().put("group_id",7).put("type","evenly").put("transport","local"))
        }
        assertEquals(setOf("group:7>Сервера/Список", "group:7>Услуги/События"), group.links.map { it.route }.toSet())
        assertThrows(ConnectionIssue.Failure::class.java) {
            loadServerDetails(target) { _, _ -> reply(JSONObject().put("server_id",23)) }
        }
    }
}

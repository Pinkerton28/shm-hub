package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdminSettingsTest {
    private fun data(vararg rows: JSONObject) = JSONObject().put("data", JSONArray(rows.toList()))
    private fun config(key: String, raw: String) = JSONObject().put("key",key).put("value",JSONObject(raw))
    private fun read(tab: SettingsTab, vararg rows: JSONObject) = settingsBlocks(tab,data(*rows)) { _,_ ->
        error("Лишний сетевой запрос")
    }
    private fun List<SettingsBlock>.value(label: String) = flatMap { it.items }.single { it.label==label }.value

    @Test fun billingAndMailKeepZerosAndCheckRequiredVariables() {
        val sections = settingsBlocks(SettingsTab.GENERAL,data(
            config("billing","""{"partner":{"income_percent":0},"payment_mode":"invoice","cleanup":{"ApiLogs":0},
                "auto_payments":{"enabled":true,"withdraw":{"period":"7d","max_amount":0}}}"""),
            config("mail","""{"server_gid":7,"email_verify":{"message":"{{ code }}"},"reset_password":{"message":"текст"}}""")
        )) { endpoint,_ ->
            assertEquals(Endpoint.SERVER_GROUPS,endpoint)
            data(JSONObject().put("group_id",7).put("name","Test"))
        }
        assertEquals("Никогда",sections.value("Удалять логи API через"))
        assertEquals("Через выставление счета",sections.value("Режим списания средств клиента"))
        assertEquals("0",sections.value("Максимальная сумма автоплатежа"))
        assertEquals("Раз в неделю",sections.value("Не списывать чаще чем"))
        assertTrue(sections.value("Проверка переменных").contains("link"))
    }

    @Test fun telegramProfileDoesNotContainCredentials() {
        val entry = config("telegram","""{"webhook_url":"https://example.org","xtr_exchange_rate":100,
            "first":{"token":"hidden-test","secret":"hidden-test","client_secret":"hidden-test",
            "template_id":"demo","chat_id":123,"webhook_set":1,"allowed_updates":["message","callback_query"]}}""")
        val bots = read(SettingsTab.BOTS,entry)
        assertEquals("first",bots.single().title)
        assertEquals("Установлен",bots.value("Статус вебхука"))
        assertEquals("message, callback_query",bots.value("Типы обновлений (allowed_updates)"))
        assertTrue(bots.single().items.single { it.template }.value=="demo")
        assertFalse(bots.single().items.any { it.value.contains("hidden-test") })
        assertFalse(read(SettingsTab.ALL,entry).single().json!!.contains("hidden-test"))
    }

    @Test fun separateReadEndpointsAndNoKeyMaterial() {
        val visited = mutableListOf<Endpoint>()
        val blocks = settingsBlocks(SettingsTab.SECURITY,data()) { endpoint,query ->
            assertTrue(query.isEmpty())
            visited += endpoint
            when (endpoint) {
                Endpoint.OTP_STATUS -> throw ConnectionIssue.Failure("Нет прав")
                Endpoint.PASSKEYS -> data(JSONObject("""{"enabled":true,"credentials":[{"name":"Phone","id":"hidden-test","created_at":"2026"}]}"""))
                Endpoint.PASSWORD_STATUS -> data(JSONObject().put("password_auth_disabled",1))
                else -> error("Неожиданный маршрут")
            }
        }
        assertEquals(3,visited.size)
        assertEquals("Нет данных",blocks.value("OTP"))
        assertEquals("Включен",blocks.value("Passkey"))
        assertEquals("Выключен",blocks.value("Вход по паролю"))
        assertEquals("2026",blocks.value("Phone"))
        assertFalse(blocks.flatMap { it.items }.any { it.value.contains("hidden-test") })
    }

    @Test fun authUrlsExcludeQueryAndEmbeddedLogin() {
        val blocks = read(SettingsTab.AUTH,config("api","""{"url":"https://user:hidden-test@example.org/base/?token=hidden-test"}"""),
            config("oauth2","""{"keycloak":{"enabled":1,"client_secret":"hidden-test","fields":["email","phone"]}}"""))
        val realm = listOf(blocks.single { it.title=="Keycloak" })
        assertEquals("https://example.org/base/shm/v1/oauth2/callback/keycloak",realm.value("Callback URL"))
        assertEquals("email, phone",realm.value("Запрашиваемые данные у провайдера"))
        assertFalse(realm.single().items.any { it.value.contains("hidden-test") })
    }

    @Test fun newestLogRecordsComeFirstIncludingFilteredPages() {
        for (page in listOf(ReadQuery(ReadSection.LOGS), ReadQuery(ReadSection.LOGS,"method","GET",25))) {
            val params = page.parameters()
            assertEquals("date",params["sort_field"])
            assertEquals("desc",params["sort_direction"])
        }
    }

    @Test fun logDetailsCopyAndStatisticsShareRedaction() {
        val first = JSONObject("""{"url":"/admin/user?token=hidden-test","user_id":4,"method":"GET","duration":12,
            "args":{"password":"hidden-test","nested":[{"authorization":"hidden-test"}],"limit":25},
            "response_error":"Bearer hidden-test","extra":{"cookie":"hidden-test"}}""")
        val log = first.apiLog()
        assertFalse(log.copyText().contains("hidden-test"))
        assertTrue(log.copyText().contains("limit"))
        assertEquals(4L,log.owner)
        val rows = data(first,first,JSONObject().put("url","/admin/other").put("duration",6))
        val stats = logStats(rows.getJSONArray("data"),400).toMap()
        assertEquals("400",stats["Всего запросов"])
        assertEquals("2",stats["Отслеживаемых URL"])
        assertEquals("1.5",stats["В среднем на URL"])
        assertEquals("10 мс",stats["Среднее время ответа"])
        assertFalse(stats.toString().contains("hidden-test"))
    }
}

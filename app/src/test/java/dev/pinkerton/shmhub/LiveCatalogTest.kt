package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveCatalogTest {
    private fun reply(vararg rows: JSONObject) = JSONObject().put("data", JSONArray(rows.toList()))
    private fun plan(id: Int) = JSONObject().put("service_id", id).put("name", "Тариф $id").put("cost", 99)
        .put("category", "demo").put("period", "1.0102")
    private fun event() = JSONObject().put("id", 4).put("title", "Тест").put("name", "create")
        .put("server_gid", 0).put("kind", "UserService")
    private fun BillingCard.field(label: String) = fields.single { it.label == label }.text
    private fun BillingCard.flag(label: String) = catalog!!.flags.single { it.label == label }.text

    @Test fun billingFlagsUseWebRulesAndKeepZero() {
        val config = JSONObject().put("limit_bonus_percent",0).put("order_only_once", true)
            .put("allow_partial_period",1).put("api_key","private-test")
        val item = plan(3).put("period","0.0000").put("next",-1).put("config",config.toString())
        val card = tariffCard(item) { endpoint, _ ->
            assertEquals(Endpoint.CATALOG_CHILDREN, endpoint)
            reply()
        }
        assertEquals("Да", card.flag("Мгновенная услуга"))
        assertEquals("Да", card.flag("Можно заказать только один раз"))
        assertEquals("Да", card.flag("Ограничение оплаты бонусами"))
        assertEquals("0", card.flag("Процент оплаты бонусами"))
        assertEquals("Да", card.flag("Разрешить частичное продление"))
        assertFalse(card.json!!.contains("private-test"))
        val other = tariffCard(plan(5)) { _, _ -> reply() }
        assertEquals("Нет", other.flag("Ограничение оплаты бонусами"))
        assertEquals("Нет", other.flag("Мгновенная услуга"))
        assertEquals("Не изменять (продлить текущую)", other.field("Следующая услуга"))
    }

    @Test fun archivedPlanAndNextUseExactId() {
        val target = BillingTarget(CardKind.TARIFF, 3, 0)
        val card = loadBillingCard(target) { endpoint, params ->
            if (endpoint == Endpoint.CATALOG_CHILDREN) reply() else {
                val where = JSONObject(params.getValue("filter"))
                when {
                    where.getInt("service_id") == 6 -> reply(plan(6))
                    where.optInt("deleted") == 1 -> reply(plan(3).put("next",6).put("deleted",1))
                    else -> reply()
                }
            }
        }
        assertEquals("Да", card.field("Удалена"))
        val next = card.links.single { it.label == "Следующая услуга" }
        assertEquals("tariff:6:0", next.route)
        assertTrue(next.text.contains("Тариф 6"))
        assertEquals("1.0102",card.field("Период услуги"))
    }

    @Test fun childPlansKeepOrderQuantityAndNestedPaths() {
        val nested = plan(8).put("qnt",3).put("children",JSONArray().put(7))
        val root = plan(2).put("children",JSONArray().put(nested).put(4))
        val result = readResponse(ReadQuery(ReadSection.CATALOG),reply(root))
        assertTrue(result.rows.single().hasChildren)
        val children = catalogChildren(2,reply(nested,plan(4),root))
        assertEquals(listOf(8L,4L), children.map { it.billing!!.id })
        assertTrue(children.first().hasChildren)
        assertTrue(children.first().note.contains("Кол-во: 3"))
        assertTrue(catalogChildren(2,reply()).isEmpty())
    }

    @Test fun eventPreservesCommandAndProtectsSettings() {
        val item = event().put("server_gid",2).put("settings",JSONObject().put("cmd","example")
            .put("category","demo").put("prio",0).put("secret","hidden-test"))
        val card = eventCard(item) { endpoint, params ->
            assertEquals(Endpoint.SERVER_GROUPS, endpoint)
            assertEquals(2, JSONObject(params.getValue("filter")).getInt("group_id"))
            reply(JSONObject().put("group_id",2).put("name","Группа").put("transport","ssh"))
        }
        assertEquals("Команду",card.field("Использовать"))
        assertEquals("example",card.catalog!!.command)
        assertEquals("0",card.field("Приоритет"))
        assertTrue(card.links.single().text.contains("ssh"))
        assertFalse(card.json!!.contains("hidden-test"))
    }

    @Test fun autoGroupTemplateAndSubject() {
        val item = event().put("settings",JSONObject().put("template_id","folder/mail").put("subject","Тема"))
        val card = eventCard(item) { _, _ -> error("Запрос для автоматической группы") }
        assertEquals("<AUTO>",card.field("Группа серверов"))
        assertEquals("folder/mail",card.catalog!!.template)
        assertEquals("Тема",card.field("Тема письма"))
        assertEquals("Шаблон",card.field("Использовать"))
        assertEquals("Настройки сервера", eventCard(event()) { _, _ -> reply() }.field("Использовать"))
        assertEquals("USER_REGISTERED (Новый пользователь создан)",eventLabel("registered"))
    }
}

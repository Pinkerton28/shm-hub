package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BillingCardTest {
    private val service = BillingTarget(CardKind.SERVICE, 91, 4)
    private fun data(vararg rows: JSONObject) = JSONObject().put("data", JSONArray(rows.toList()))
    private fun BillingCard.field(label: String) = fields.single { it.label == label }.text
    private fun BillingCard.link(label: String) = links.single { it.label == label }.route
    private fun record() = JSONObject("""{"user_id":4,"user_service_id":91,"service_id":8,"name":"Пример",
        "status":"ACTIVE","status_before":"BLOCK","auto_bill":1,"next":5,"parent":90,"cost":500,
        "withdraw_id":77,"withdraws":{"total":"275.50"},"settings":{"api_key":"secret-example","quota":10}}""")

    @Test fun serviceUsesLinkedWithdrawalAndExactIdentifiers() {
        val card = loadBillingCard(service) { endpoint, params ->
            assertEquals(Endpoint.SERVICES, endpoint)
            assertEquals(91, JSONObject(params.getValue("filter")).getInt("user_service_id"))
            data(record())
        }
        assertEquals("275,50 ₽", card.field("Стоимость"))
        assertEquals("Включен", card.field("Биллинг"))
        assertEquals("service:90:4", card.link("Родитель"))
        assertEquals("tariff:5:4", card.link("След. услуга"))
        assertEquals("withdrawal:77:4", card.link("Списание"))
        assertTrue(card.json!!.contains("quota"))
        assertFalse(card.json.contains("secret-example"))
        assertEquals(service, BillingTarget.parse(service.route))
        assertNull(BillingTarget.parse("service:91"))
    }

    @Test fun doesNotInventCostOrNextTariff() {
        val card = loadBillingCard(service) { _, _ ->
            data(record().put("withdraws", JSONObject.NULL).put("next", -1))
        }
        assertEquals("Нет данных", card.field("Стоимость"))
        assertEquals("Удалить по истечению", card.field("След. услуга"))
    }

    @Test fun progressRequestsOnlyTasksOfTheSameService() {
        val card = loadBillingCard(service) { endpoint, params ->
            when (endpoint) {
                Endpoint.SERVICES -> data(record().put("status","PROGRESS"))
                Endpoint.SERVICE_TASKS -> {
                    assertEquals(mapOf("user_id" to "4", "user_service_id" to "91"), params)
                    data(record().put("id", 1), record().put("id", 2).put("user_id", 5),
                        record().put("id", 3).put("user_service_id", 90))
                }
                else -> error("Лишний запрос")
            }
        }
        assertEquals("#1 · Активна", card.field("Задачи спула"))
    }

    @Test fun paymentPreservesZeroRefundAndLongComment() {
        for (sum in listOf("0", "-12.50")) {
            val text = "длинный комментарий ".repeat(60)
            val card = loadBillingCard(BillingTarget(CardKind.PAYMENT, 10, 4)) { endpoint, _ ->
                assertEquals(Endpoint.PAYMENTS, endpoint)
                data(JSONObject().put("id",10).put("user_id",4).put("money",sum)
                    .put("comment",text).put("uniq_key","example"))
            }
            assertEquals(sum.asMoney(), card.amount)
            assertEquals(text, card.field("Комментарий"))
            assertEquals("example", card.field("Уникальный ключ"))
            assertEquals("user:4>$withdrawalsPage", card.link("Списания пользователя"))
        }
    }

    @Test fun withdrawalKeepsServerTotalAndUnpaidState() {
        val item = record().put("withdraw_date","0000-00-00").put("total",0).put("months","0.0102")
        val card = loadBillingCard(BillingTarget(CardKind.WITHDRAWAL, 77, 4)) { _, _ -> data(item) }
        assertEquals("0 ₽", card.amount)
        assertEquals("Не списано", card.field("Дата списания"))
        assertEquals("0.0102", card.field("Период (мес.)"))
        assertEquals(service.route, card.link("Услуга пользователя"))
    }

    @Test fun rejectsWrongIdentityAndUnrelatedChildren() {
        for (response in listOf(data(), data(record(), record()), data(record().put("user_id", 3)),
            data(record().put("user_service_id", 4)))) {
            assertThrows(ConnectionIssue.Failure::class.java) { loadBillingCard(service) { _, _ -> response } }
        }
        val child = initialQuery(ReadSection.SERVICES, 4, service)
        assertEquals("91", child.parameters()["parent"])
        assertThrows(ConnectionIssue.Failure::class.java) { readResponse(child, data(record())) }
        val charges = initialQuery(ReadSection.WITHDRAWALS, 4, service)
        val filter = JSONObject(charges.parameters().getValue("filter"))
        assertEquals(4, filter.getInt("user_id"))
        assertEquals(91, filter.getInt("user_service_id"))
    }
}

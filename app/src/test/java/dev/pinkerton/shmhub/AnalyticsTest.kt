package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AnalyticsTest {
    @Test fun monthlyFallbackOrdersBothSeriesAndIncludesBonuses() {
        val raw = JSONObject("""{"overview":{},"revenue_by_month":[
            {"month":"2026-02","revenue":30},{"month":"2026-01","revenue":"10.12"}],
            "charges":{"charges_by_month":[{"month":"2026-02","net_charged":8},{"month":"2026-01","net_charged":4}],
            "revenue_vs_charges":[{"month":"2026-02","revenue":30,"total_charged":10,"bonuses_used":2,"charges":8,"difference":22}]}}""")
        val response=analyticsRows(raw)
        val charts=response.analytics!!
        assertEquals(listOf("2026-01","2026-02"),charts.revenue.points.map { it.label })
        assertEquals("20.06",charts.revenue.average.toString())
        assertEquals(listOf("4","8"),charts.charges.points.map { it.amount.toString() })
        assertEquals(2,response.rows.count { it.filter=="Списания" })
        assertEquals(2.toBigDecimal().rubles(),charts.months.single()[3])
        assertEquals(22.toBigDecimal().rubles(),charts.months.single().last())
    }

    @Test fun useDailyAndWeekLabelsWithoutDuplicatingMonthlyValues() {
        val report=Analytics(JSONObject("""{"revenue_timeline":[{"day":"2026-12-01","revenue":22}],
            "revenue_by_month":[{"month":"2026-12","revenue":500}],
            "charges_timeline":[{"week":42,"week_start":"2026-10-12","net_charged":17}]}"""))
        assertEquals("2026-12-01",report.revenue.points.single().label)
        assertEquals("2026-10-12",report.charges.points.single().label)
    }

    @Test fun paymentsExcludeManualAndUseSundayFirst() {
        val report=Analytics(JSONObject("""{"payment_metrics":{
            "by_weekday":[{"weekday":2,"total":4},{"weekday":1,"total":9}],
            "by_paysystem":[{"pay_system":"manual","total":25},{"pay_system":"test","total":"40.2"}]}}"""))
        assertEquals("Воскресенье",report.weekday.points.first().label)
        assertEquals("test",report.systems.points.single().label)
        assertEquals("40.2",report.systems.points.single().amount.toString())
    }

    @Test fun topFiveAndLinks() {
        val rows=(0..7).joinToString(",") { """{"service_id":${it+1},"active_subscriptions":$it}""" }
        val report=Analytics(JSONObject("""{"popular_services":[$rows],"top_clients":[{"user_id":42,"full_name":"Тест"}]}"""))
        assertEquals(5,report.popular.points.size)
        assertEquals(BillingTarget(CardKind.TARIFF,8,0).route,report.popular.points.first().route)
        assertEquals("user:42",report.ranks.first().entries.single().route)
    }

    @Test fun emptyAndZeroHaveNoInvalidCoordinates() {
        val empty=Analytics(JSONObject())
        assertNull(empty.revenue.average)
        assertTrue(empty.weekday.points.isEmpty())
        val z=ChartSeries("Тест",listOf(ChartPoint("a",0.toBigDecimal())),"")
        assertEquals(0f,z.fraction(0.toBigDecimal()))
        assertEquals(0,pointAt(90f,0,1))
        assertEquals(2,pointAt(500f,100,3))
        assertEquals(1,pointAt(50f,100,3))
    }
}

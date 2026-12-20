package dev.pinkerton.shmhub

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

internal data class ChartPoint(val label:String,val amount:BigDecimal,val route:String?=null,val count:String="")
internal data class ChartSeries(val title:String,val points:List<ChartPoint>,val help:String) {
    val average = if (points.isEmpty()) null else points.sumOf { it.amount }
        .divide(points.size.toBigDecimal(),2,RoundingMode.HALF_UP)
    val high = points.maxOfOrNull { it.amount }?.max(BigDecimal.ZERO) ?: BigDecimal.ZERO
    val low = points.minOfOrNull { it.amount }?.min(BigDecimal.ZERO) ?: BigDecimal.ZERO
    fun fraction(value:BigDecimal):Float {
        if (high==low) return 0f
        return (value-low).divide(high-low,8,RoundingMode.HALF_UP).toFloat().coerceIn(0f,1f)
    }
}

internal data class ReportTile(val title:String,val value:String,val note:String,val route:String,val help:String)
internal data class RankEntry(val title:String,val value:String,val description:String,val route:String?)
internal data class Ranking(val title:String,val entries:List<RankEntry>,val help:String)
internal val monthLabels=listOf("Месяц","Пополнение","Стоимость услуг","Бонусами","С баланса","Разница")
internal val weekdays=listOf("","Воскресенье","Понедельник","Вторник","Среда","Четверг","Пятница","Суббота")

private fun JSONObject.moneyLabel(name:String) = field(name).asMoney().ifBlank { "Нет данных" }
private fun JSONObject.totalLabel(name:String) = field(name).ifBlank { "Нет данных" }
private fun JSONObject.tariffRoute() = taskId("service_id")?.let { BillingTarget(CardKind.TARIFF,it,0).route }
internal fun JSONObject.reportDate() = listOf("day","week_start","month","week").firstNotNullOfOrNull {
    field(it).takeIf(String::isNotBlank)
}.orEmpty()

internal fun JSONObject.timeline(credit:Boolean):List<JSONObject> {
    val list = objects(if (credit) "revenue_timeline" else "charges_timeline")
    return list.ifEmpty {
        if (credit) objects("revenue_by_month") else child("charges").objects("charges_by_month")
    }.sortedBy { it.reportDate() }
}

internal class Analytics(report:JSONObject) {
    private val overview=report.child("overview")
    private val income=report.child("revenue")
    private val payments=report.child("payment_metrics")
    private val debt=report.child("receivables")
    val tiles = listOf(
        ReportTile("Всего пользователей",overview.totalLabel("total_users"),"Активных: "+overview.totalLabel("active_users"),
            profilesPage,"Число пользователей и активных профилей на момент формирования отчета."),
        ReportTile("Платящих клиентов",overview.totalLabel("active_paying_users"),"С активными услугами",profilesPage,
            "Пользователи с активными услугами, датой окончания и положительным списанием или бонусами."),
        ReportTile("Выручка за период",income.moneyLabel("total_revenue"),"Платежей: "+income.totalLabel("payments_count"),
            payPage,"Сумма положительных платежей без ручных зачислений. Период выбирается сверху."),
        ReportTile("Активных услуг",overview.totalLabel("active_services"),"Всего: "+overview.totalLabel("total_services"),
            servicesPage,"Действующие экземпляры услуг пользователей на момент расчета.")
    )
    private fun JSONObject.series(credit:Boolean):ChartSeries {
        val rows=timeline(credit)
        val points=rows.mapNotNull { row ->
            val value=row.field(if (credit) "revenue" else "net_charged").toBigDecimalOrNull()
            if (value==null || row.reportDate().isBlank()) null else ChartPoint(row.reportDate(),value,
                count=row.field("count").ifBlank { row.field("transactions") })
        }
        val period=when {
            rows.any { it.has("day") } -> "По дням"
            rows.any { it.has("week_start") || it.has("week") } -> "По неделям"
            else -> "По месяцам"
        }
        return ChartSeries((if (credit) "Динамика выручки" else "Списания (нетто)")+" · "+period,points,
            if (credit) "Выручка без ручных пополнений. Пунктир показывает среднюю сумму по точкам, которые вернул SHM. Для одного месяца ядро запрашивает 35 дней."
            else "Стоимость услуг за вычетом списанных бонусов. Учитываются проведенные списания.")
    }
    val revenue=report.series(true)
    val charges=report.series(false)
    val weekday=ChartSeries("Платежи по дням недели",payments.objects("by_weekday").sortedBy { it.optInt("weekday") }.mapNotNull { row ->
        val label=weekdays.getOrNull(row.optInt("weekday"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        row.field("total").toBigDecimalOrNull()?.let { ChartPoint(label,it,count=row.field("count")) }
    },"Суммы за каждый день недели без ручных платежей. В отчете SHM неделя начинается с воскресенья.")
    val systems=ChartSeries("Платежи по системам",payments.objects("by_paysystem").filterNot {
        it.field("pay_system").equals("manual",true)
    }.mapNotNull { row -> row.field("total").toBigDecimalOrNull()?.let {
        ChartPoint(row.field("pay_system").ifBlank { "Не указана" },it,count=row.field("count"))
    } },"Положительные платежи по системам. Ручные зачисления исключены из диаграммы.")
    val popular=ChartSeries("Активные услуги",report.objects("popular_services").mapNotNull { row ->
        row.field("active_subscriptions").toBigDecimalOrNull()?.takeIf { it.signum()>0 }?.let {
            ChartPoint(row.field("service_name").ifBlank { "Услуга #"+row.field("service_id") },it,row.tariffRoute())
        }
    }.sortedByDescending { it.amount }.take(5),"Пять услуг с наибольшим количеством активных подписок. Нажмите на услугу для перехода в каталог.")
    val ranks=listOf(
        Ranking("Топ клиентов",report.objects("top_clients").map { row ->
            RankEntry(row.displayClient(),row.moneyLabel("total_payments"),
                "Платежей: ${row.field("payments_count")} · Активных услуг: ${row.field("active_services")} · Баланс: ${row.moneyLabel("balance")}",
                row.taskId("user_id")?.let { "user:$it" })
        },"Клиенты по сумме платежей. Рейтинг ядра охватывает всю историю."),
        Ranking("Топ партнеров",report.objects("top_partners").map { row ->
            RankEntry(row.displayClient(),row.field("total_earned_bonuses"),
                "Рефералов: ${row.field("referrals_count")} · Платящих: ${row.field("paying_referrals")} · Оборот: ${row.moneyLabel("referrals_revenue")}",
                row.taskId("user_id")?.let { "user:$it" })
        },"По заработанным партнерским бонусам за всю историю. Оборот относится к платежам рефералов."),
        Ranking("Прибыльность услуг",report.objects("service_profitability").map { row ->
            RankEntry(row.field("service_name"),row.moneyLabel("total_revenue"),
                "Продаж: ${row.field("sales_count")} · Клиентов: ${row.field("unique_buyers")} · Нетто: ${row.moneyLabel("net_revenue")}",row.tariffRoute())
        },"Показатели продаж и нетто по тарифам за период. Нетто учитывает бонусы.")
    )
    val aging = debt.objects("debt_aging").map { row ->
        row.field("age_bucket").replace("days","дн.") to joinInfo(row.field("users_count")+" чел.",row.moneyLabel("total_debt"))
    }
    val months=report.child("charges").objects("revenue_vs_charges").map { row ->
        listOf(row.field("month"))+listOf("revenue","total_charged","bonuses_used","charges","difference").map { row.moneyLabel(it) }
    }
    private fun JSONObject.displayClient() = field("full_name").ifBlank { field("login") }.ifBlank { "Пользователь #"+field("user_id") }
}

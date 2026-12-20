package dev.pinkerton.shmhub

import org.json.JSONObject
import org.json.JSONTokener
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean

internal enum class LedgerAction(val title: String, val submit: String, val endpoint: Endpoint, val method: String) {
    ORDER("Новая услуга пользователя","Создать",Endpoint.ORDER,"PUT"),
    EDIT("Изменить услугу","Сохранить",Endpoint.SERVICES,"POST"),
    STOP("Блокировка услуги","Заблокировать",Endpoint.STOP,"POST"),
    ACTIVATE("Активация услуги","Активировать",Endpoint.ACTIVATE,"POST"),
    CHANGE("Смена тарифа услуги","Сменить тариф",Endpoint.CHANGE,"POST"),
    DELETE("Удаление услуги","Удалить",Endpoint.SERVICES,"DELETE"),
    WITHDRAW("Редактирование списания","Сохранить",Endpoint.WITHDRAWALS,"POST")
}

internal class PlanOption(val id: Long, val name: String, val cost: String, val period: String,
                          val partial: Boolean, val version: String) {
    val label get() = joinInfo("#$id",name,cost.asMoney())
}

internal fun JSONObject.planOption(): PlanOption {
    val id = field("service_id").toLongOrNull()?.takeIf { it > 0 } ?: throw ConnectionIssue.Failure("Нет ID тарифа")
    return PlanOption(id,field("name"),field("cost"),field("period"),
        parsedSettings("config")?.field("allow_partial_period")?.yesNo()=="Да",configVersion(this))
}

internal class LedgerSnapshot(val target: BillingTarget, val values: Map<String,String>,
                              val json: String?, val version: String) {
    val status get() = values["status"].orEmpty()
    val next get() = values["next"]?.toLongOrNull() ?: 0L
    val enabled get() = values["auto_bill"]?.yesNo() == "Да"
    fun actions(): List<LedgerAction> = when {
        target.kind == CardKind.WITHDRAWAL -> listOf(LedgerAction.WITHDRAW)
        target.kind != CardKind.SERVICE || status == "REMOVED" -> emptyList()
        else -> buildList {
            add(LedgerAction.EDIT)
            if (status in setOf("ACTIVE","BLOCK","NOT PAID")) add(LedgerAction.CHANGE)
            if (status == "ACTIVE") add(LedgerAction.STOP)
            if (status == "BLOCK") add(LedgerAction.ACTIVATE)
            if (status == "BLOCK" || status == "NOT PAID") add(LedgerAction.DELETE)
        }
    }
}

internal fun ledgerSnapshot(target: BillingTarget, row: JSONObject): LedgerSnapshot {
    if (row.field(target.kind.field).toLongOrNull() != target.id || row.field("user_id").toLongOrNull() != target.owner)
        throw ConnectionIssue.Failure("Пользователь или запись не совпадает")
    val keys = if (target.kind == CardKind.SERVICE) listOf("service_id","auto_bill","status","expire","next","parent","withdraw_id")
        else listOf("service_id","user_service_id","withdraw_date","end_date","cost","qnt","bonus","discount","months","total")
    val data = keys.associateWith { row.field(it) }
    val version = JSONObject()
    for (key in keys) version.put(key,row.opt(key))
    if (target.kind == CardKind.SERVICE) version.put("settings", row.opt("settings"))
    return LedgerSnapshot(target,data,if (target.kind == CardKind.SERVICE) row.maskedSettings() else null,configVersion(version))
}

private fun priceValue(text: String): BigDecimal {
    val num = text.trim().replace(',','.')
    require(num.matches(Regex("""[0-9]{1,8}(?:\.[0-9]{1,2})?"""))) { "Проверьте сумму. Допустимо до двух знаков после запятой." }
    return num.toBigDecimal()
}

private fun periodValue(text: String, order: Boolean): BigDecimal {
    val value = text.trim().replace(',','.')
    require(validPeriod(value)) { "Проверьте период в формате M.DDHH" }
    val period = value.toBigDecimal()
    require(!order || period >= BigDecimal("0.001")) { "Для заказа SHM принимает период от 0.001" }
    return period
}

private fun objectInput(text: String): JSONObject = try {
    val parser = JSONTokener(text)
    val result = parser.nextValue() as JSONObject
    require(parser.nextClean() == 0.toChar())
    result
} catch (_: Exception) { throw IllegalArgumentException("Проверьте JSON в Settings") }

internal class LedgerDraft(
    val plan: PlanOption? = null, val cost: String = "", val months: String = "",
    val quantity: String = "", val discount: String = "", val bonus: String = "",
    val autoBill: Boolean = false, val next: Long = 0, val json: String = "{}",
    val mode: ChangeMode = ChangeMode.LATER
)

internal class LedgerCommand(
    val action: LedgerAction, val owner: Long, val snapshot: LedgerSnapshot?, val draft: LedgerDraft,
    val login: String? = null
) {
    private val sent = AtomicBoolean()
    fun claim() {
        if (!sent.compareAndSet(false,true)) throw ConnectionIssue.Failure("Запрос уже отправлен. Обновите данные.")
    }

    fun query() = if (action == LedgerAction.DELETE) mapOf("user_id" to owner.toString(),
        "user_service_id" to requireNotNull(snapshot).target.id.toString()) else emptyMap()

    fun payload(current: JSONObject? = null, preview: Boolean = false): JSONObject? {
        require(owner > 0 && (!preview || action == LedgerAction.WITHDRAW))
        val body = JSONObject().put("user_id",owner)
        if (action == LedgerAction.ORDER) {
            val plan = requireNotNull(draft.plan) { "Выберите услугу" }
            require(snapshot == null && plan.id > 0)
            body.put("service_id",plan.id).put("settings",objectInput(draft.json))
            if (draft.cost.isNotBlank()) body.put("cost",priceValue(draft.cost))
            if (draft.months.isNotBlank()) body.put("months",periodValue(draft.months,true))
            return body
        }
        val state = requireNotNull(snapshot)
        require(state.target.owner == owner && action in state.actions()) { "Действие недоступно для этого статуса" }
        if (current != null && ledgerSnapshot(state.target,current).version != state.version)
            throw ConnectionIssue.Failure("Запись изменилась в SHM. Обновите карточку.")
        body.put(state.target.kind.field,state.target.id)
        when (action) {
            LedgerAction.STOP -> body.put("auto_bill",0)
            LedgerAction.ACTIVATE -> body.put("auto_bill",1)
            LedgerAction.DELETE -> return null
            LedgerAction.CHANGE -> {
                val plan = requireNotNull(draft.plan) { "Выберите новую услугу" }
                require(plan.id > 0 && plan.id.toString() != state.values["service_id"]) { "Выберите другой тариф" }
                require(draft.mode != ChangeMode.PARTIAL || plan.partial) { "Тариф не поддерживает частичный период" }
                require(draft.mode != ChangeMode.LATER || state.status == "ACTIVE") { "Смена доступна только сразу" }
                body.put("service_id",plan.id)
                body.put("finish_active",if (draft.mode == ChangeMode.LATER) 0 else 1)
                body.put("allow_partial_period",if (draft.mode == ChangeMode.PARTIAL) 1 else 0)
            }
            LedgerAction.EDIT -> {
                if (state.enabled != draft.autoBill) body.put("auto_bill",if (draft.autoBill) 1 else 0)
                if (draft.next != state.next) {
                    require(draft.next in -1L..0L || draft.next == draft.plan?.id) { "Проверьте следующую услугу" }
                    body.put("next",draft.next)
                }
                if (state.json != null && draft.json != state.json) {
                    val patch = jsonChanges(JSONObject(state.json),objectInput(draft.json),mutableListOf(),removals=mutableSetOf())
                    if (patch.length() > 0) {
                        val raw = if (current == null) JSONObject() else current.parsedSettings()
                            ?: throw ConnectionIssue.Failure("Не удалось прочитать Settings")
                        mergeUserSettings(raw,patch)
                        body.put("settings",raw)
                    }
                }
                require(body.length() > 2) { "Нет изменений" }
            }
            LedgerAction.WITHDRAW -> {
                val qnt = draft.quantity.toIntOrNull()
                val discount = draft.discount.toIntOrNull()
                require(qnt != null && qnt > 0) { "Количество должно быть целым и больше нуля" }
                require(discount != null && discount in 0..100) { "Скидка должна быть от 0 до 100" }
                body.put("service_id",state.values.getValue("service_id").toLong())
                body.put("user_service_id",state.values.getValue("user_service_id").toLong())
                body.put("cost",priceValue(draft.cost)).put("months",periodValue(draft.months,false))
                    .put("qnt",qnt).put("discount",discount).put("bonus",priceValue(draft.bonus))
                if (preview) body.put("dry_run",1)
            }
            LedgerAction.ORDER -> error("Заказ обрабатывается отдельно")
        }
        return body
    }
}

internal class ChargePreview(val total: BigDecimal, val end: String, val discount: String, val version: String)
internal class LedgerResult(val message: String, val service: BillingTarget? = null)

internal class LedgerGateway(
    private val get: (Endpoint, Map<String,String>) -> JSONObject,
    private val send: (LedgerCommand, JSONObject?) -> JSONObject
) {
    private fun record(target: BillingTarget): JSONObject {
        val filter = JSONObject().put(target.kind.field,target.id)
        val row = get(target.kind.endpoint,mapOf("filter" to filter.toString(),"limit" to "2"))
            .objects("data").singleOrNull() ?: throw ConnectionIssue.Failure("Запись не найдена")
        ledgerSnapshot(target,row)
        return row
    }

    private fun freshBody(command: LedgerCommand, preview: Boolean): JSONObject? {
        val before = command.snapshot?.let { record(it.target) }
        if (command.action == LedgerAction.ORDER) {
            val user = userRow(command.owner,get)
            if (user.field("login") != command.login) throw ConnectionIssue.Failure("Пользователь изменился")
        }
        if (command.action in listOf(LedgerAction.ORDER,LedgerAction.CHANGE) ||
            command.action == LedgerAction.EDIT && command.draft.next != command.snapshot?.next && command.draft.next > 0) {
            val plan = requireNotNull(command.draft.plan)
            val actual = get(Endpoint.CATALOG,ReadQuery(ReadSection.CATALOG,"service_id",plan.id.toString()).parameters())
                .objects("data").singleOrNull()
            if (actual == null || actual.planOption().version != plan.version)
                throw ConnectionIssue.Failure("Тариф изменился или удален. Обновите список.")
        }
        if (command.action == LedgerAction.WITHDRAW) {
            val charge = requireNotNull(before)
            val service = record(BillingTarget(CardKind.SERVICE,charge.getLong("user_service_id"),command.owner))
            if (service.field("withdraw_id") != charge.field("withdraw_id") && service.field("expire").isNotBlank())
                throw ConnectionIssue.Failure("Списание за прошлый период нельзя изменить.")
        }
        return command.payload(before,preview)
    }

    private fun submit(command: LedgerCommand, body: JSONObject?): JSONObject {
        val response = send(command,body)
        if (response.optInt("status",200) !in 200..299 || !response.isNull("error") && response.optString("error").isNotBlank())
            throw ConnectionIssue.Failure("SHM отклонил запрос.")
        return response
    }

    fun calculate(command: LedgerCommand): ChargePreview {
        require(command.action == LedgerAction.WITHDRAW)
        val row = submit(command,freshBody(command,true)).objects("data").singleOrNull()
            ?: throw ConnectionIssue.Failure("SHM не вернул расчет")
        val target = requireNotNull(command.snapshot).target
        val total = row.field("total").toBigDecimalOrNull()
            ?: throw ConnectionIssue.Failure("SHM не вернул итоговую сумму")
        if (total.signum() < 0) throw ConnectionIssue.Failure("Бонусы превышают стоимость списания.")
        return ChargePreview(total,row.field("end_date"),row.field("discount"),ledgerSnapshot(target,row).version)
    }

    fun apply(command: LedgerCommand, preview: ChargePreview? = null): LedgerResult {
        val action = command.action
        command.claim()
        if (action == LedgerAction.WITHDRAW) {
            requireNotNull(preview)
            val check = calculate(command)
            if (check.version != preview.version)
                throw ConnectionIssue.Failure("Расчет изменился. Проверьте сумму заново.")
        }
        val expected = freshBody(command,false)
        val reply = submit(command,expected)
        val row = reply.objects("data").singleOrNull()
        if (action == LedgerAction.ORDER) {
            val id = row?.taskId("user_service_id")
            if (row == null || id == null || row.taskId("user_id") != command.owner ||
                row.taskId("service_id") != command.draft.plan?.id)
                throw ConnectionIssue.Failure("SHM не подтвердил заказ. Проверьте список услуг перед повтором.")
            return LedgerResult("Услуга создана", BillingTarget(CardKind.SERVICE,id,command.owner))
        }
        val target = requireNotNull(command.snapshot).target
        if (row != null) ledgerSnapshot(target,row)
        val after = record(target)
        val status = after.field("status")
        val ok = when (action) {
            LedgerAction.EDIT -> {
                (expected?.has("auto_bill") != true || (after.field("auto_bill").yesNo()=="Да") == command.draft.autoBill) &&
                    (expected?.has("next") != true || (after.field("next").toLongOrNull() ?: 0L) == command.draft.next) &&
                    (expected?.has("settings") != true || expected.getJSONObject("settings").let(::configVersion) == after.parsedSettings()?.let(::configVersion))
            }
            LedgerAction.STOP -> status in listOf("BLOCK","PROGRESS")
            LedgerAction.ACTIVATE -> status in listOf("ACTIVE","PROGRESS")
            LedgerAction.DELETE -> status in listOf("REMOVED","PROGRESS")
            LedgerAction.CHANGE -> (after.taskId("service_id") == command.draft.plan?.id ||
                after.taskId("next") == command.draft.plan?.id || status == "PROGRESS")
            LedgerAction.WITHDRAW -> ledgerSnapshot(target,after).version == requireNotNull(preview).version
            else -> false
        }
        if (!ok) throw ConnectionIssue.Failure("SHM не подтвердил результат. Обновите карточку перед повтором.")
        return LedgerResult(when {
            status == "PROGRESS" -> "В обработке"
            action == LedgerAction.WITHDRAW -> "Списание обновлено"
            action == LedgerAction.DELETE -> "Услуга удалена"
            action == LedgerAction.CHANGE && command.draft.mode == ChangeMode.LATER -> "Смена тарифа запланирована"
            action == LedgerAction.CHANGE -> "Тариф изменен"
            else -> "Услуга сохранена"
        })
    }
}

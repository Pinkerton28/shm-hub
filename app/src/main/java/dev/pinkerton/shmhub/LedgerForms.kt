package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun StartBillingAction(connection: ShmConnection, owner: Long?, payment: Boolean,
                               close: () -> Unit, done: (LedgerResult) -> Unit) {
    var selected by remember(owner) { mutableStateOf(owner) }
    val id = selected
    val title = if (payment) "Начисление платежа" else "Новая услуга пользователя"
    if (id == null) {
        SelectRecordUser(connection,title,close) { selected = it }
        return
    }
    var user by remember(id) { mutableStateOf<UserProfile?>(null) }
    val current = user
    if (current == null) {
        HubOverlay(title,close,bottom = true,secure = true) {
            CardData(connection,id,0,fetch = { it.profile(id) }) { loaded ->
                LaunchedEffect(loaded) { user = loaded }
            }
        }
    } else if (payment) {
        UserActionForm(connection,current,ProfileAction.PAY,close) { result,_ -> done(LedgerResult(result.message)) }
    } else LedgerForm(connection,LedgerAction.ORDER,null,current,close,done)
}

@Composable
internal fun LedgerForm(
    connection: ShmConnection, action: LedgerAction, card: BillingCard?, customer: UserProfile?,
    close: () -> Unit, done: (LedgerResult) -> Unit
) {
    val state = card?.snapshot
    val owner = state?.target?.owner ?: requireNotNull(customer).id
    val values = state?.values.orEmpty()
    val isOrder = action == LedgerAction.ORDER
    val isCharge = action == LedgerAction.WITHDRAW
    val removing = action == LedgerAction.DELETE
    val changing = action == LedgerAction.CHANGE
    val editing = action == LedgerAction.EDIT
    val needsPlans = isOrder || changing || editing
    val title = if (state == null) action.title else "${action.title} #${state.target.id}"
    var plans by remember { mutableStateOf<List<PlanOption>?>(null) }
    var planId by remember { mutableLongStateOf(if (editing) state?.next ?: 0 else 0) }
    val plan = plans?.find { it.id == planId }
    var mode by remember { mutableStateOf(if (state?.status == "ACTIVE") ChangeMode.LATER else ChangeMode.NOW) }
    var autoBill by remember { mutableStateOf(state?.enabled ?: true) }
    var cost by remember { mutableStateOf(values["cost"].orEmpty()) }
    var quantity by remember { mutableStateOf(values["qnt"].orEmpty()) }
    var months by remember { mutableStateOf(values["months"].orEmpty()) }
    var bonus by remember { mutableStateOf(values["bonus"].orEmpty().ifBlank { "0" }) }
    var discount by remember { mutableStateOf(values["discount"].orEmpty().ifBlank { "0" }) }
    var json by remember { mutableStateOf(state?.json ?: "{}") }
    var review by remember { mutableStateOf<LedgerCommand?>(null) }
    var calculation by remember { mutableStateOf<ChargePreview?>(null) }
    var error by remember { mutableStateOf("") }
    var previewing by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val busy = connection.busy
    val issue = if (!busy && (previewing || submitted)) connection.error else error
    fun leave() {
        if (busy && (previewing || submitted)) return
        if (review == null || submitted) close() else {
            review = null
            calculation = null
            previewing = false
        }
    }
    fun prepare() {
        val draft = LedgerDraft(plan,cost,months,quantity,discount,bonus,autoBill,planId,json,mode)
        val command = LedgerCommand(action,owner,state,draft,customer?.login)
        command.payload(preview = isCharge)
        error = ""
        if (isCharge) {
            previewing = true
            connection.readCard({ it.ledger().calculate(command) }) { calculation = it; review = command }
        } else review = command
    }
    val ready = (!needsPlans || plans != null) && (!(isOrder || changing) || plan != null)
    HubOverlay(title, ::leave, bottom = false, secure = true, footer = {
        HorizontalDivider(color = colors.surfaceVariant)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (issue.isNotBlank()) Text(issue,Modifier.padding(12.dp),color = colors.error)
        Row(Modifier.fillMaxWidth().padding(14.dp),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubAction(::leave,Modifier.weight(1f),secondary = true,enabled = !busy || !previewing && !submitted) {
                Text(if (submitted) "Закрыть" else if (review == null) "Отмена" else "Назад")
            }
            if (!submitted || busy) HubAction({
                val command = review
                if (command == null) {
                    try {
                        prepare()
                    } catch (e: IllegalArgumentException) {
                        error = e.message?.takeIf { it.any { c -> c in 'А'..'я' } } ?: "Проверьте значения полей"
                    }
                } else if (!submitted) {
                    submitted = true
                    connection.updateLedger(command,calculation,done)
                }
            },Modifier.weight(1.45f),danger = removing || action == LedgerAction.STOP,
                enabled = ready && !busy && !submitted) {
                Text(when {
                    submitted -> "Отправка…"
                    review != null -> action.submit
                    isCharge -> "Рассчитать"
                    else -> "Проверить"
                })
            }
        }
    }) {
        Caption(connection.server?.origin().orEmpty())
        Group {
            Item("Пользователь #$owner",customer?.name.orEmpty())
            if (customer != null) FieldRow("Баланс",customer.balance)
            if (state != null) {
                FieldRow(if (isCharge) "Списание" else "Услуга пользователя","#${state.target.id}")
                if (!isCharge) Item("Текущая услуга",card.heading,state.status.statusTitle())
                else {
                    FieldRow("Услуга пользователя","#${values["user_service_id"]}")
                    FieldRow("Дата списания",values["withdraw_date"].orEmpty().ifBlank { "Не списано" })
                    FieldRow("Дата окончания",values["end_date"].orEmpty())
                    FieldRow("Итого",card.amount)
                }
            }
        }
        if (review == null) {
            if (needsPlans) CardData(connection,owner,0,fetch = { it.availablePlans() }) { choices ->
                LaunchedEffect(choices) { plans = choices }
                val options = choices.filter { !changing || it.id.toString() != values["service_id"] }
                val ids = if (editing) listOf(0L,-1L) + options.map { it.id } else options.map { it.id }
                Pick(when { editing -> "След. услуга"; changing -> "Новая услуга"; else -> "Услуга *" },
                    planId,ids,{ id ->
                        when {
                            id == -1L -> "Удалить по истечению"
                            id == 0L -> if (editing) "Не изменять" else "Выберите услугу"
                            else -> options.find { it.id == id }?.label ?: "#$id"
                        }
                    }) { id ->
                    if (planId != id && isOrder) { cost = ""; months = "" }
                    planId = id
                    if (mode == ChangeMode.PARTIAL && choices.none { it.id == id && it.partial }) mode = ChangeMode.NOW
                }
            }
            if (editing) Flag("Биллинг",autoBill) { autoBill = it }
            if (changing && plan != null) {
                val modes = ChangeMode.entries.filter {
                    when (it) {
                        ChangeMode.LATER -> state?.status == "ACTIVE"
                        ChangeMode.PARTIAL -> plan.partial
                        else -> true
                    }
                }
                Pick("Тип смены тарифа",mode,modes,{ it.title }) { mode = it }
                if (!plan.partial) Caption("Выбранная услуга не поддерживает частичный период")
            }
            if (isCharge || isOrder) {
                fun options(number: Boolean = false) = KeyboardOptions(
                    keyboardType = if (number) KeyboardType.Number else KeyboardType.Decimal)
                HubField(cost,{ cost = it },label = if (isOrder) "Стоимость" else "Цена",
                    placeholder = { Text(plan?.cost ?: "0.00") },keyboardOptions = options())
                if (isCharge) {
                    HubField(quantity,{ quantity = it },label = "Количество",keyboardOptions = options(true))
                    HubField(bonus,{ bonus = it },label = "Бонусы",keyboardOptions = options())
                    HubField(discount,{ discount = it },label = "Скидка (%)",keyboardOptions = options(true))
                }
                HubField(months,{ months = it },label = "Период (мес.)",
                    placeholder = { Text(plan?.period ?: "M.DDHH") },keyboardOptions = options())
                Caption("M.DDHH · месяцы, дни, часы")
            }
            if (isOrder || editing && state?.json != null)
                HubField(json,{ json = it },label = "Settings",code = true,singleLine = false)
        } else {
            Label("Изменения")
            Group {
                if (isOrder || changing) Item(if (isOrder) "Услуга" else "Новая услуга",plan?.label.orEmpty())
                if (changing) Item("Тип смены тарифа",mode.title)
                if (isOrder) {
                    FieldRow("Стоимость",cost.ifBlank { plan?.cost.orEmpty() })
                    FieldRow("Период (мес.)",months.ifBlank { plan?.period.orEmpty() })
                }
                if (editing) {
                    FieldRow("Биллинг",if (autoBill) "Включен" else "Выключен")
                    Item("След. услуга",when (planId) {
                        -1L -> "Удалить по истечению"
                        0L -> "Не изменять"
                        else -> plan?.label ?: "#$planId"
                    })
                }
                if (isOrder && json != "{}" || editing && state?.json != json) Item("Settings","Изменены")
                if (isCharge) {
                    FieldRow("Цена",cost)
                    FieldRow("Количество",quantity)
                    FieldRow("Бонусы",bonus)
                    FieldRow("Скидка (%)",calculation?.discount.orEmpty())
                    FieldRow("Итого",calculation?.total?.rubles().orEmpty())
                    FieldRow("Дата окончания",calculation?.end.orEmpty())
                }
                if (action == LedgerAction.STOP) Item("Заблокировать","Автобиллинг будет выключен")
                if (action == LedgerAction.ACTIVATE) Item("Активировать","Автобиллинг будет включен")
                if (removing) Item("Удалить услугу #${state?.target?.id}?", "Это действие необратимо.")
            }
            if (isCharge || isOrder || changing || action == LedgerAction.ACTIVATE)
                Caption("SHM может изменить баланс, бонусы и срок действия услуги.")
            if (removing || changing || action == LedgerAction.STOP)
                Caption("Изменение может затронуть дочерние услуги.")
        }
    }
}


@Composable
internal fun SelectRecordUser(connection: ShmConnection, title: String, close: () -> Unit, select: (Long) -> Unit) {
    var term by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var offset by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    HubOverlay(title,close,bottom = false,secure = true) {
        val focus = LocalFocusManager.current
        fun search() {
            focus.clearFocus()
            offset = 0
            query = term.trim().removePrefix("#")
            attempt++
        }
        HubField(term,{ term = it.take(128) },label = "Пользователь *",
            placeholder = { Text("ID, логин или имя") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search,autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { search() }))
        HubAction(::search,Modifier.fillMaxWidth(),enabled = !connection.busy) { Text("Искать") }
        if (term.trim().removePrefix("#") == query) {
            CardData(connection,0L,attempt,offset,fetch = { it.users(query,offset) }) { batch ->
                if (batch.rows.isEmpty()) Caption("Нет данных")
                else Group {
                    for (row in batch.rows) Item("Пользователь #${row.id}",row.name,row.balance?.rubles().orEmpty()) {
                        select(row.id)
                    }
                }
                Row {
                    TextButton(onClick = { offset -= pageSize },enabled = offset > 0) { Text("Назад") }
                    TextButton(onClick = { offset += pageSize },enabled = offset + batch.rows.size < batch.total) {
                        Text("Далее")
                    }
                }
            }
        }
    }
}

package dev.pinkerton.shmhub

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal class CloudData(val user:JSONObject?,val subscription:JSONObject?=null,
    val plans:List<JSONObject> = emptyList(),val providers:List<PaymentProvider> = emptyList(),
    val rates:List<JSONObject> = emptyList(),val warning:String="") {
    val login get() = user?.field("login").orEmpty()
}

private fun loadCloud(api:ShmApi,section:ReadSection,context:android.content.Context):CloudData {
    if (section==ReadSection.CURRENCIES) return CloudData(null,rates=api.cloudRead(Endpoint.CURRENCIES).cloudRates())
    val cloud = api.cloud()
    var warning = ""
    val user = try { cloud.user() } catch (e:ConnectionIssue.Failure) { warning=e.reason; null }
    return when(section) {
        ReadSection.SUBSCRIPTION -> {
            val current = cloud.subscription()
            val plans = try { api.cloudRead(Endpoint.SUB_LIST).cloudList() }
                catch (_:ConnectionIssue.Failure) { warning="Не удалось загрузить периоды"; emptyList() }
            CloudData(user,current,plans,warning=warning)
        }
        ReadSection.PROVIDERS -> {
            val config = cloud.config()
            val list = try { api.cloudRead(Endpoint.PROVIDERS).cloudList() } catch (_:ConnectionIssue.Failure) { emptyList() }
            if (list.isEmpty()) warning="Облачный каталог недоступен. Показаны настройки панели."
            val schemas = context.assets.open("payment-fields.json").bufferedReader().use { JSONArray(it.readText()).objects() }
            CloudData(user,providers=paymentCatalog(list,config,schemas),warning=warning)
        }
        else -> CloudData(user,warning=warning)
    }
}

@Composable
internal fun LiveCloudScreen(connection:ShmConnection,section:ReadSection,open:Open,
                             searchRequested:Boolean,onFocused:()->Unit) {
    var revision by remember(section) { mutableIntStateOf(0) }
    var notice by remember(section) { mutableStateOf("") }
    var query by remember(section) { mutableStateOf("") }
    val context = LocalContext.current.applicationContext
    val requester = remember { FocusRequester() }
    val searchable = section==ReadSection.CURRENCIES || section==ReadSection.PROVIDERS
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            if (searchable) requester.requestFocus()
            onFocused()
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
        SectionTabs(section,section,open) { if (section!=it.section) open(it.section.route) }
        if (searchable) HubField(query,{ query=it },Modifier.focusRequester(requester),placeholder={ Text("Поиск по названию") })
        if (notice.isNotBlank()) Text(notice,Modifier.padding(vertical=8.dp),color=colors.primary)
        CardData(connection,section.ordinal.toLong(),revision,fetch={ loadCloud(it,section,context) }) { data ->
            val saved:(String)->Unit = { notice=it; revision++ }
            if (data.warning.isNotBlank()) Caption(data.warning)
            key(data) {
                when (section) {
                    ReadSection.SUBSCRIPTION -> CloudSubscription(connection,data,saved)
                    ReadSection.PROVIDERS -> PaymentList(connection,data,query,saved)
                    ReadSection.CURRENCIES -> CurrencyList(connection,data.rates,query,saved)
                    else -> CloudAccount(connection,data,open,saved)
                }
            }
        }
    }
}

@Composable
private fun CloudAccount(connection:ShmConnection,data:CloudData,open:Open,done:(String)->Unit) {
    var action by remember { mutableStateOf<CloudAction?>(null) }
    var pay by remember { mutableStateOf(false) }
    val email = data.user?.child("email")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if (data.login.isBlank()) {
            Label("SHM Cloud")
            Group {
                for (a in listOf(CloudAction.LOGIN,CloudAction.REGISTER,CloudAction.REQUEST,CloudAction.RESET_IP))
                    Item(a.title) { action=a }
            }
        } else {
            val user = requireNotNull(data.user)
            Label(data.login)
            Group {
                FieldRow("Баланс",user.field("balance").asMoney())
                user.optJSONObject("sub")?.let {
                    FieldRow("Подписка SHM",joinInfo(it.field("status").statusTitle(),it.field("expire")))
                }
                FieldRow("Email",email?.field("name").orEmpty())
                if (email?.yes("is_verified")==true) FieldRow("Email подтвержден","Да")
                else {
                    val a = if (email?.field("name").isNullOrBlank()) CloudAction.BIND else CloudAction.VERIFY
                    Item(a.title) { action=a }
                }
            }
            HubAction({ pay=true },Modifier.fillMaxWidth()) { Text("Пополнить баланс") }
        }
        Group {
            for (s in listOf(ReadSection.SUBSCRIPTION,ReadSection.PROVIDERS,ReadSection.CURRENCIES))
                Item(s.title) { open(s.route) }
            Item("Библиотека шаблонов") { open(libraryPage) }
        }
        if (data.login.isNotBlank()) TextButton(onClick={ action=CloudAction.LOGOUT }) { Text("Выйти из SHM Cloud") }
    }
    action?.let { a -> CloudAuthForm(connection,a,email?.field("name").orEmpty().ifBlank { data.login },data.login,
        { action=null },done) }
    if (pay) TopUp(connection,data.login) { pay=false }
}

@Composable
private fun CloudAuthForm(connection:ShmConnection,initial:CloudAction,email:String,login:String,
                          close:()->Unit,done:(String)->Unit) {
    var action by remember { mutableStateOf(initial) }
    var address by remember { mutableStateOf(if (initial==CloudAction.LOGOUT) login else email) }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var step by remember { mutableIntStateOf(0) }
    var command by remember { mutableStateOf<CloudChange?>(null) }
    val auth = action==CloudAction.LOGIN || action==CloudAction.RESET_IP
    key(step) {
        RecordForm(connection,action.title,false,false,close,{ text ->
            val next = command?.follow
            if (next==null) done(text)
            else { message=text; action=next; step++; code="" }
        },{
            val operation = if (action==CloudAction.RESET && code.isBlank()) CloudAction.REQUEST else action
            CloudChange.account(operation,address,password,code.trim()).also { command=it }
        }) {
            if (message.isNotBlank()) Caption(message)
            if (action==CloudAction.LOGOUT) FieldRow("SHM Cloud",login)
            else {
                if (step==0 && action!=CloudAction.VERIFY)
                    HubField(address,{ address=it },label=if (auth) "Логин" else "Email",
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email,autoCorrectEnabled=false))
                else FieldRow("Email",address)
                if (step>0 || action==CloudAction.VERIFY) {
                    HubField(code,{ code=it.take(16) },label="Код подтверждения",
                        keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,keyboardType=KeyboardType.NumberPassword))
                    if (code.isBlank()) Caption("Для повторного запроса оставьте код пустым.")
                }
                if (auth || action==CloudAction.REGISTER || action==CloudAction.RESET) {
                    HubField(password,{ password=it },label="Пароль",
                        keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,keyboardType=KeyboardType.Password),
                        visualTransformation=if (visible) VisualTransformation.None else PasswordVisualTransformation())
                    Flag("Показать пароль",visible) { visible=it }
                    if (!auth) TextButton(onClick={
                        password=generateSequence { generateUserPassword() }.first(::cloudPassword)
                        visible=true
                    }) { Text("Сгенерировать пароль") }
                }
            }
        }
    }
}

@Composable
private fun TopUp(connection:ShmConnection,login:String,close:()->Unit) {
    val context = LocalContext.current
    var index by remember { mutableIntStateOf(-1) }
    var amount by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    HubOverlay("Пополнение баланса",close,false,secure=true) {
        FieldRow("SHM Cloud",login)
        CardData(connection,0,0,fetch={ api ->
            if (api.cloud().user().field("login")!=login) throw ConnectionIssue.Failure("Облачный аккаунт изменился")
            api.cloudRead(Endpoint.CLOUD_PAY).cloudList().sortedByDescending { it.optInt("weight") }
        }) { methods ->
            if (methods.isEmpty()) Caption("Нет доступных платежных систем")
            else {
                Group {
                    methods.forEachIndexed { i,m ->
                        Item(m.field("name").ifBlank { m.field("paysystem") },
                            if (m.yes("recurring")) "Сохраненный способ" else "",if (index==i) "Выбрано" else "") { index=i }
                    }
                }
                if (methods.any { it.yes("recurring") }) Caption("В API SHM 3.10.0 отвязка способа оплаты недоступна.")
                HubField(amount,{ amount=it },label="Сумма, ₽",keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
                val prefix=methods.getOrNull(index)?.rawValue("shm_url").orEmpty()
                val link=runCatching { cloudPaymentUrl(prefix,amount) }.getOrNull()
                if (link!=null) FieldRow("Сайт оплаты",link.toHttpUrlOrNull()!!.host)
                if (error.isNotEmpty()) Text(error,color=colors.error)
                HubAction({
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,requireNotNull(link).toUri())) }
                        .onFailure { error="Не удалось открыть сайт оплаты" }.onSuccess { close() }
                },Modifier.fillMaxWidth(),enabled=link!=null) { Text("Перейти к оплате") }
            }
        }
    }
}

private val subscriptionBenefits = listOf(
    "Техническую поддержку от интеграторов и разработчиков SHM",
    "Доступ в закрытую группу Telegram для получения поддержки в режиме online",
    "Скидку 10% и бесплатные обновления для Платежных систем и Шаблонов",
    "Работу с промокодами",
    "Конвертер валют для проведения операций в иностранных валютах и приема платежей Telegram (Звезды)"
)

@Composable
private fun CloudSubscription(connection:ShmConnection,data:CloudData,done:(String)->Unit) {
    val sub = data.subscription
    val status = sub?.field("status")
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    var change by remember { mutableStateOf<CloudChange?>(null) }
    var error by remember { mutableStateOf("") }
    if (status=="PROGRESS") LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(1000)
                if (!connection.busy) connection.readCard({ it.cloud().subscription()?.field("status").orEmpty() }) {
                    if (it!="PROGRESS") done("Статус подписки изменился")
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Label("Подписка SHM")
        var benefits by remember { mutableStateOf(false) }
        TextButton(onClick={ benefits=!benefits }) { Text("Преимущества подписки") }
        if (benefits) Group {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Приобретая подписку Вы получаете:", style = MaterialTheme.typography.titleSmall)
                for (benefit in subscriptionBenefits) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.CheckCircle, contentDescription = null,
                            modifier = Modifier.size(20.dp), tint = Color(0xFF009B72))
                        Caption(benefit)
                    }
                }
            }
        }
        Group {
            FieldRow("Статус",when (status) {
                "ACTIVE" -> "Активно"
                "PROGRESS" -> "В процессе"
                "NOT PAID" -> "Не оплачено"
                else -> status ?: "Не оформлена"
            })
            if (sub!=null) {
                FieldRow("Подписка оплачена до",sub.field("expire"))
                val link = sub.rawValue("tg_url").toHttpUrlOrNull()
                if (link!=null && link.isHttps && link.host=="t.me") Item("Вступить в группу") {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,link.toString().toUri())) }
                        .onFailure { error="Не удалось открыть ссылку" }
                }
            }
        }
        if (status=="PROGRESS") LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error,color=colors.error)
        if (status!="PROGRESS") {
            val renewal = sub!=null
            Label(if (renewal) "Период продления" else "Оформить подписку")
            val plans = if (renewal) data.plans+JSONObject().put("service_id",-1).put("name","Не продлевать") else data.plans
            Group {
                for (plan in plans) {
                    val id = if (renewal && !plan.isNull("next")) plan.field("next") else plan.field("service_id")
                    val price = (if (renewal) plan.field("price_next").ifBlank { plan.field("price") } else plan.field("price")).asMoney()
                    val note = if (!renewal && plan.has("price_next")) "Далее "+plan.field("price_next").asMoney()+"/мес" else ""
                    Item(plan.field("name"),note,joinInfo(if (id==sub?.field("next")) "Выбрано" else "",price)) {
                        try {
                            change=CloudChange.purchase(if (renewal) CloudAction.RENEW else CloudAction.SUBSCRIBE,data.login,plan,sub)
                        } catch (_:IllegalArgumentException) { error="Проверьте вход в SHM Cloud и стоимость периода" }
                    }
                }
            }
        }
    }
    change?.let { ConfirmCloud(connection,it,{ change=null },done) }
}

@Composable
internal fun ConfirmCloud(connection:ShmConnection,cmd:CloudChange,close:()->Unit,done:(String)->Unit) {
    RecordForm(connection,cmd.action.title,cmd.action==CloudAction.REMOVE,false,close,done,{ cmd }) {
        Group { cmd.summary.forEach { (key,value) -> FieldRow(key,value) } }
        if (cmd.action in listOf(CloudAction.BUY,CloudAction.SUBSCRIBE))
            Text("При подтверждении возможно списание с баланса SHM Cloud.",color=colors.error)
    }
}

@Composable
private fun CurrencyList(connection:ShmConnection,rates:List<JSONObject>,query:String,done:(String)->Unit) {
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    var reload by remember { mutableStateOf(false) }
    val shown = rates.filter { it.field("name").contains(query,true) || it.field("currency").contains(query,true) }
    TextButton(onClick={ reload=true }) { Text("Обновить курсы") }
    LazyColumn(Modifier.fillMaxSize()) {
        if (shown.isEmpty()) item { Caption("Нет данных") }
        items(shown) { row ->
            val mode = row.field("addition_type")
            val value = runCatching { adjusted(row,mode,row.field("addition_value")).toPlainString() }.getOrDefault("Нет данных")
            Item(joinInfo(row.field("currency"),row.field("name")),joinInfo("Номинал "+row.field("nominal"),
                row.field("updated")),value) { selected=row }
        }
    }
    if (reload) ConfirmCloud(connection,CloudChange.reload(),{ reload=false },done)
    selected?.let { row ->
        var mode by remember { mutableStateOf(row.field("addition_type")) }
        var input by remember { mutableStateOf(row.field("addition_value").ifBlank { "0" }) }
        RecordForm(connection,row.field("currency"),false,false,{ selected=null },done,{ CloudChange.rate(row,mode,input) }) {
            Group {
                FieldRow("Валюта",row.field("name"))
                FieldRow("Номинал",row.field("nominal"))
                FieldRow("Базовый курс",row.field("value"))
                FieldRow("Дата",row.field("updated"))
            }
            Pick("Модификатор",mode,rateModes.keys.toList(),{ rateModes[it] ?: it }) { mode=it }
            if (mode.isNotBlank()) HubField(input,{ input=it },label="Значение")
            FieldRow("Итоговый курс",runCatching { adjusted(row,mode,input).toPlainString() }.getOrDefault("Проверьте значение"))
        }
    }
}

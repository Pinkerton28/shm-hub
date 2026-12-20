package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal fun createRecordTitle(section: ReadSection) = when (section) {
    ReadSection.BONUSES -> "Начисление бонуса"
    ReadSection.STORAGE -> "Добавить в хранилище"
    ReadSection.PROMO -> "Создание промокода"
    else -> null
}

@Composable
internal fun CreateRecord(connection: ShmConnection, section: ReadSection, owner: Long?,
                          close: () -> Unit, done: (String) -> Unit) {
    val title = requireNotNull(createRecordTitle(section))
    var selected by remember { mutableStateOf(owner) }
    val id = selected
    when {
        section == ReadSection.PROMO -> PromoForm(connection,null,false,close,done)
        id == null -> SelectRecordUser(connection,title,close) { selected = it }
        section == ReadSection.STORAGE -> StorageForm(connection,id,null,null,false,close,done)
        else -> {
            var profile by remember { mutableStateOf<UserProfile?>(null) }
            val user = profile
            if (user == null) HubOverlay(title,close,bottom = true,secure = true) {
                CardData(connection,id,0,fetch = { it.profile(id) }) { loaded ->
                    LaunchedEffect(loaded) { profile = loaded }
                }
            } else UserActionForm(connection,user,ProfileAction.BONUS,close) { result,_ -> done(result.message) }
        }
    }
}

@Composable
internal fun RecordActions(connection: ShmConnection, item: ClientRecord, file: StorageContent?, done: (String) -> Unit) {
    var deleting by remember { mutableStateOf<Boolean?>(null) }
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (item !is ClientRecord.Storage || item.json && file!=null)
            HubAction({ deleting = false },Modifier.weight(1f),enabled = !connection.busy) { Text("Изменить") }
        HubAction({ deleting = true },Modifier.weight(1f),danger = true,enabled = !connection.busy) { Text("Удалить") }
    }
    deleting?.let { delete ->
        val close = { deleting = null }
        when (item) {
            is ClientRecord.Storage -> StorageForm(connection,requireNotNull(item.owner),item,file,delete,close,done)
            is ClientRecord.Promo -> PromoForm(connection,item,delete,close,done)
            else -> Unit
        }
    }
}

@Composable
internal fun RecordForm(connection: ShmConnection, title: String, delete: Boolean, creating: Boolean,
                       close: () -> Unit, done: (String) -> Unit, prepare: () -> ReviewedChange,
                       fields: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var review by remember { mutableStateOf<ReviewedChange?>(null) }
    var error by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    val busy = connection.busy
    val focus = LocalFocusManager.current
    val backToJson = sent && !busy && (review as? StorageChange)?.let { it.json && it.method!="DELETE" } == true
    fun leave() {
        if (sent && busy) return
        if (backToJson) {
            error=connection.error
            sent=false
            review=null
            return
        }
        if (review == null || sent) close() else review = null
    }
    HubOverlay(title,::leave,bottom = delete,secure = true,footer = {
        val issue = if (sent) connection.error else error
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (issue.isNotBlank()) Text(issue,Modifier.padding(12.dp),color = colors.error)
        Row(Modifier.fillMaxWidth().padding(14.dp),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubAction(::leave,Modifier.weight(1f),secondary = true,enabled = !sent || !busy) {
                Text(if (backToJson) "К тексту" else if (sent) "Закрыть" else if (review == null) "Отмена" else "Назад")
            }
            if (!sent) HubAction({
                focus.clearFocus()
                val change = review
                if (change == null) {
                    error = ""
                    try { review = prepare() }
                    catch (e: IllegalArgumentException) {
                        error = e.message?.takeIf { it.any { c -> c in 'А'..'я' } } ?: "Проверьте поля формы"
                    }
                } else if (!sent && !connection.busy) {
                    sent = true
                    when (change) {
                        is ConfigKeyChange -> connection.changeConfigKey(change,done)
                        is CloudChange -> connection.updateCloud(change,done)
                        is DiagramChange -> connection.updateDiagram(change,done)
                        is TemplateChange -> connection.updateTemplate(change,done)
                        is AdminChange -> connection.updateAdmin(change,{ createPasskey(context,it,change.name) },done)
                        is PeopleChange -> connection.updatePeople(change,done)
                        is TaskChange -> connection.updateTask(change,done)
                        is ServerChange -> connection.updateServer(change,done)
                        is RecordChange -> connection.updateRecord(change,done)
                        is CatalogChange -> connection.updateCatalog(change,done)
                    }
                }
            },Modifier.weight(1.3f),danger = delete,enabled = !busy) {
                Text(when {
                    review == null -> "Проверить"
                    delete -> "Удалить"
                    review is CloudChange -> when ((review as CloudChange).action) {
                        CloudAction.LOGIN -> "Войти"
                        CloudAction.LOGOUT -> "Выйти"
                        CloudAction.BUY -> "Купить"
                        CloudAction.SUBSCRIBE -> "Оформить"
                        CloudAction.RELOAD -> "Обновить"
                        CloudAction.RESET_IP -> "Сбросить IP"
                        CloudAction.SAVE,CloudAction.RATE,CloudAction.RENEW,CloudAction.RESET -> "Сохранить"
                        else -> "Отправить"
                    }
                    review is DiagramChange -> when ((review as DiagramChange).action) {
                        DiagramAction.SAVE -> "Сохранить"
                        DiagramAction.CLEAR -> "Сбросить"
                        DiagramAction.REFRESH -> "Обновить"
                    }
                    review is TemplateChange -> when ((review as TemplateChange).action) {
                        TemplateAction.RUN,TemplateAction.RUN_SERVICE -> "Выполнить"
                        TemplateAction.CREATE,TemplateAction.CLONE -> "Создать"
                        TemplateAction.RENAME -> "Переименовать"
                        TemplateAction.SHARE -> "Применить"
                        else -> "Сохранить"
                    }
                    review is AdminChange -> when ((review as AdminChange).action) {
                        AdminAction.SEND -> "Отправить"
                        AdminAction.SET_HOOK -> "Установить"
                        AdminAction.UPDATES -> "Получить"
                        AdminAction.DISABLE,AdminAction.PASSWORD_OFF -> "Отключить"
                        AdminAction.ENABLE,AdminAction.PASSWORD_ON -> "Включить"
                        AdminAction.SETUP -> "Настроить"
                        AdminAction.REGISTER -> "Добавить"
                        AdminAction.ADD_BOT -> "Создать"
                        else -> "Сохранить"
                    }
                    (review as? TaskChange)?.everyone == true -> "Создать для всех"
                    review is TaskChange && !creating -> when (val action = (review as TaskChange).action) {
                        TaskAction.EDIT,TaskAction.RATE -> "Сохранить"
                        else -> action.title
                    }
                    (review as? ServerChange)?.action == ServerAction.INIT -> "Выполнить"
                    (review as? ServerChange)?.action == ServerAction.MAIL -> "Отправить"
                    (review as? ServerChange)?.action == ServerAction.SSH -> "TEST SSH"
                    (review as? CatalogChange)?.action == CatalogAction.RESTORE -> "Восстановить"
                    creating -> "Создать"
                    else -> "Сохранить"
                })
            }
        }
    }) {
        Caption(connection.server?.origin().orEmpty())
        val change = review
        if (change == null) fields() else {
            Group { change.summary.forEach { (key,value) -> FieldRow(key,value) } }
            if (delete && change is CatalogChange) Text(if (change.kind == CardKind.EVENT)
                "Событие будет удалено без возможности восстановления." else "Услуга перейдет в удаленные.",color = colors.error)
            else if (delete) Text(if (change is PromoChange) "Удаление затронет и историю использования этого кода."
                else "Это действие нельзя отменить.",color = colors.error)
            else if (change is StorageChange && change.largeJson) FieldRow("JSON","Сохранить весь документ · ${change.content.length} симв.")
            else if (change is StorageChange) Group {
                DocumentRow(change.key,"Данные",change.content,if (change.json) "JSON" else "Текст")
            }
        }
    }
}

@Composable
internal fun ContentField(label: String, text: String, json: Boolean, editorText: String = text, change: (String) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Group { Item(label,text.take(140).ifBlank { "Ввести данные" }) { editing = true } }
    if (editing) RecordEditor(label,editorText,json,{ editing = false }) {
        change(it)
        editing = false
    }
}

@Composable
private fun StorageForm(connection: ShmConnection, owner: Long, item: ClientRecord.Storage?, file: StorageContent?,
                        delete: Boolean, close: () -> Unit, done: (String) -> Unit) {
    var name by remember { mutableStateOf(item?.name.orEmpty()) }
    var json by remember { mutableStateOf(item?.json ?: false) }
    var text by remember { mutableStateOf(when {
        file==null || delete -> ""
        file.singlePage -> file.text
        else -> file.bytes.toString(Charsets.UTF_8)
    }) }
    var confirmation by remember { mutableStateOf("") }
    val title = when {
        delete -> "Удалить запись?"
        item == null -> "Добавить в хранилище"
        else -> "Хранилище"
    }
    RecordForm(connection,title,delete,item == null,close,done,{
        StorageChange(owner,if (item == null) name.trim() else name,json,text,item,file,delete,confirmation)
    }) {
        Group {
            FieldRow("Пользователь","#$owner")
            if (item != null) FieldRow("Название",item.name)
        }
        if (item == null) {
            HubField(name,{ name = it },label = "Название *")
            Pick("Тип данных",json,listOf(false,true),{ if (it) "JSON" else "Текст" }) { json = it }
        }
        if (delete) HubField(confirmation,{ confirmation = it },label = "Введите delete",
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
        else if (json && text.length>chunkThreshold) LargeJsonField(text) { text=it }
        else ContentField(if (json) "JSON данные" else "Данные",text,json) { text = it }
    }
}

@Composable
private fun PromoForm(connection: ShmConnection, item: ClientRecord.Promo?, delete: Boolean,
                      close: () -> Unit, done: (String) -> Unit) {
    var code by remember { mutableStateOf(item?.code.orEmpty()) }
    var reusable by remember { mutableStateOf(item?.reusable ?: false) }
    var active by remember { mutableStateOf(item?.enabled ?: true) }
    var quantity by remember { mutableStateOf(if (item == null) "1" else item.remaining?.toString().orEmpty()) }
    var count by remember { mutableStateOf("1") }
    var length by remember { mutableStateOf("10") }
    var prefix by remember { mutableStateOf("PROMO_") }
    var template by remember { mutableStateOf(item?.template.orEmpty()) }
    var expiry by remember { mutableStateOf(item?.expire.orEmpty()) }
    var extra by remember { mutableStateOf(JSONObject(item?.settings ?: "{}").apply {
        promoFields.forEach { remove(it) }
    }.toString(2)) }
    val title = when {
        delete -> "Удаление промокода"
        item == null -> "Создание промокода"
        else -> "Промокод #$code"
    }
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
    RecordForm(connection,title,delete,item == null,close,done,{
        PromoChange(item,if (reusable || item != null) code else "",template,reusable,active,
            expiry,quantity,count,length,prefix,extra,delete)
    }) {
        if (item != null) Group {
            FieldRow("Промокод",code)
            FieldRow("Тип",if (reusable) "Многоразовый" else "Одноразовый")
            FieldRow("Создатель","#${item.owner}")
            FieldRow("Шаблон",template)
        }
        if (!delete) {
            if (item == null) Pick("Тип *",reusable,listOf(false,true),{
                if (it) "Многоразовый" else "Одноразовый"
            }) { reusable = it }
            Label("Статус")
            Flag("Активен",active) { active = it }
            HubField(expiry,{ expiry = it },label = "Срок действия",placeholder = { Text("ГГГГ-ММ-ДД ЧЧ:ММ") })
            if (reusable) {
                if (item == null) HubField(code,{ code = it },label = "Код *",
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                HubField(quantity,{ quantity = it },label = "Кол-во исп.",keyboardOptions = numbers)
            } else if (item == null) {
                HubField(count,{ count = it },label = "Кол-во кодов *",keyboardOptions = numbers)
                HubField(length,{ length = it },label = "Длина кода *",keyboardOptions = numbers)
                HubField(prefix,{ prefix = it },label = "Префикс")
            }
            if (item == null) TemplatePicker(connection,"Шаблон *",template) { template = it }
            ContentField("Настройки",extra,true) { extra = it }
        }
    }
}

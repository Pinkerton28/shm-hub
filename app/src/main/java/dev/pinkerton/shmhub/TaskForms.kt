package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

private val rateOptions = linkedMapOf(
    "" to "Без ограничений", "1" to "1 в секунду", "2" to "2 в секунду",
    "5" to "5 в секунду", "10" to "10 в секунду", "0.2" to "1 в 5 секунд",
    "0.1" to "1 в 10 секунд", "0.0333" to "1 в 30 секунд", "0.0167" to "1 в минуту",
    "custom" to "Свое значение..."
)

@Composable
private fun TaskRateInput(rate: String, custom: Boolean, change: (String,Boolean) -> Unit) {
    Pick("Rate limit",if (custom) "custom" else rate,rateOptions.keys.toList(),{ rateOptions[it].orEmpty() }) {
        change(if (it == "custom") "" else it,it == "custom")
    }
    if (custom) HubField(rate,{ change(it,true) },label = "Задач/сек",keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
internal fun TaskForm(connection: ShmConnection, action: TaskAction, source: TaskSource?, owner: Long?,
                     close: () -> Unit, done: (String,Boolean) -> Unit) {
    var title by remember { mutableStateOf("Пользовательская задача") }
    var selected by remember { mutableStateOf(owner) }
    var selecting by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var group by remember { mutableLongStateOf(0) }
    var addGroup by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var template by remember { mutableStateOf("") }
    var priority by remember { mutableStateOf("1000") }
    var period by remember { mutableStateOf("0") }
    var rate by remember { mutableStateOf(source?.rate.orEmpty()) }
    var custom by remember { mutableStateOf(rate !in rateOptions) }
    var delayed by remember { mutableStateOf(source?.delayed.orEmpty()) }
    var extra by remember { mutableStateOf("{}") }
    val documents = remember { mutableStateMapOf<String,String>().apply { putAll(source?.documents.orEmpty()) } }
    var request by remember { mutableStateOf<TaskChange?>(null) }
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
    val creating = action == TaskAction.CREATE
    RecordForm(connection,action.title,action.removing,creating,close,
        { done(it,request?.closed == true) },{
            require(!(all || action == TaskAction.RATE) || !custom || rate.isNotBlank()) { "Введите скорость" }
            TaskChange(action,source,title,if (all) null else selected,all,group,template,priority,period,
                rate,extra,delayed,documents).also { request = it }
        }) {
        if (source != null) Group {
            FieldRow(source.target.title,source.title)
            FieldRow("Статус",source.status)
        }
        when (action) {
            TaskAction.CREATE -> {
                HubField(title,{ title = it },label = "Название *")
                Pick("Выполнить для *",all,listOf(false,true),
                    { if (it) "Всех пользователей" else "Указанного пользователя" }) { all = it }
                if (!all) {
                    if (owner == null) Group {
                        Item("Пользователь *",selected?.let { "#$it" } ?: "Выберите пользователя") { selecting = true }
                    } else Group { FieldRow("Пользователь","#$owner") }
                } else Text("Задача затронет всех пользователей.",color = colors.error)
                if (selecting) SelectRecordUser(connection,action.title,{ selecting = false }) {
                    selected = it
                    selecting = false
                }
                CardData(connection,0,revision,fetch = { it.catalogGroups() }) { groups ->
                    Pick("Группа серверов *",group,groups.map { it.id.toLong() },{ id ->
                        groups.find { it.id.toLong() == id }?.display ?: "Выберите группу"
                    }) { group = it }
                }
                TextButton(onClick = { addGroup = true }) { Text(ServerKind.GROUP.createTitle) }
                if (addGroup) ServerForm(connection,ServerKind.GROUP,null,ServerAction.CREATE,{ addGroup = false }) { _,id ->
                    group = requireNotNull(id)
                    revision++
                    addGroup = false
                }
                CardData(connection,0,0,fetch = { it.templateNames() }) { names ->
                    Pick("Шаблон",template,listOf("") + names,{ it.ifBlank { "Не указан" } }) { template = it }
                }
                HubField(priority,{ priority = it },label = "Приоритет *",keyboardOptions = numbers)
                HubField(period,{ period = it },label = "Периодичность (сек)",keyboardOptions = numbers)
                if (all) TaskRateInput(rate,custom) { value,manual -> rate = value; custom = manual }
                ContentField("Settings",extra,true) { extra = it }
            }
            TaskAction.RATE -> TaskRateInput(rate,custom) { value,manual -> rate = value; custom = manual }
            TaskAction.EDIT -> {
                HubField(delayed,{ delayed = it },label = "Отложена",keyboardOptions = numbers)
                for (key in listOf("response","event","settings")) documents[key]?.let { value ->
                    ContentField(key.replaceFirstChar { it.uppercase() },value,true) { documents[key] = it }
                }
            }
            TaskAction.DELETE_QUEUE -> Text("Все текущие задачи очереди перейдут в архив со статусом DELETED.",color = colors.error)
            TaskAction.SUCCESS -> Text("Считать задачу успешной без выполнения? Это может изменить статус услуги.")
            else -> Unit
        }
    }
}

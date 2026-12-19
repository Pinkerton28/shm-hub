package dev.pinkerton.shmhub

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun TemplatePicker(connection:ShmConnection,label:String,value:String,choose:(String)->Unit) {
    var edit by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    CardData(connection,0,revision,fetch = { it.templateNames() }) { names ->
        Pick(label,value,listOf("") + names,{ it.ifBlank { "Выберите шаблон" } },choose)
    }
    Row {
        TextButton(onClick = { edit = "" }) { Text("Новый шаблон") }
        if (value.isNotEmpty()) TextButton(onClick = { edit = value }) { Text("Изменить шаблон") }
    }
    edit?.let { path ->
        LiveEditor(connection,path,{ edit = null }) {
            edit = null
            revision++
            choose(it)
        }
    }
}

@Composable
internal fun LiveEditor(connection:ShmConnection,path:String,close:()->Unit,saved:(String)->Unit) {
    if (path.isEmpty()) {
        var chosen by remember { mutableStateOf(if (connection.newDrafts.isEmpty()) java.util.UUID.randomUUID().toString() else "") }
        if (chosen.isEmpty()) HubOverlay("Новый шаблон",close,true,secure=true) {
            HubAction({ chosen=java.util.UUID.randomUUID().toString() },Modifier.fillMaxWidth()) { Text("Создать новый") }
            Label("Продолжить черновик")
            Group {
                connection.newDrafts.entries.forEachIndexed { index,(id,entry) ->
                    Item(entry.first.ifBlank { "Без имени · ${index+1}" },entry.second.language,
                        "${entry.second.text.length} симв.") { chosen=id }
                }
            }
        } else CodeSession(connection,null,close,saved,chosen)
    }
    else HubOverlay(path,close,false,secure=true) {
        CardData(connection,0,0,fetch = { it.templates().find(path) ?: throw ConnectionIssue.Failure("Шаблон не найден") }) {
            CodeSession(connection,it,close,saved)
        }
    }
}

@Composable
private fun CodeSession(connection:ShmConnection,original:LiveTemplate?,close:()->Unit,saved:(String)->Unit,newId:String="") {
    val path = original?.id.orEmpty()
    val draft = if (original==null) connection.newDrafts[newId] else connection.templateDrafts[path]
    var review by remember { mutableStateOf<LiveTemplate?>(null) }
    var stale by remember { mutableStateOf(original!=null && draft != null && draft.first != original.version) }
    if (stale) {
        HubOverlay("Шаблон изменился",close,false,secure = true) {
            Caption("Сравните последнюю версию с черновиком перед продолжением.")
            Changes(Document(original?.text.orEmpty()),requireNotNull(draft).second)
            HubAction({ stale = false },Modifier.fillMaxWidth()) { Text("Продолжить с черновиком") }
            TextButton(onClick = { connection.templateDrafts.remove(path); stale = false }) { Text("Открыть с сервера") }
        }
        return
    }
    TemplateCode(path,original?.text.orEmpty(),original?.language ?: defaultSyntax,draft?.second,close,true,{ name,doc ->
        if (original==null) {
            if (doc==null) connection.newDrafts.remove(newId) else connection.newDrafts[newId]=name to doc
        } else if (doc == null) connection.templateDrafts.remove(path)
        else connection.templateDrafts[path] = original.version to doc
    },if (original==null) draft?.first.orEmpty() else path) { id,doc ->
        val meta = original?.meta?.copyJson() ?: JSONObject()
        meta.put("editor_language",syntaxNames.entries.first { it.value == doc.language }.key)
        review = LiveTemplate(id,doc.text,original?.settings ?: JSONObject(),meta)
    }
    review?.let { next ->
        val action = if (original == null) TemplateAction.CREATE else TemplateAction.SAVE
        RecordForm(connection,"Сохранить код",false,original == null,{ review = null },{
            if (original==null) connection.newDrafts.remove(newId) else connection.templateDrafts.remove(path)
            saved(next.id)
        },{ TemplateChange(action,original,next) }) {
            FieldRow("Шаблон",next.id)
            Changes(Document(original?.text.orEmpty()),Document(next.text))
        }
    }
}

@Composable
private fun DownloadTemplate(item:LiveTemplate) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri?.scheme == "content") scope.launch {
            status = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { it.write(item.text.toByteArray()) }
                    "Файл сохранен"
                }.getOrDefault("Ошибка сохранения файла")
            }
        }
    }
    Item("Скачать",status) { picker.launch(item.id.substringAfterLast('/') + ".tt") }
}

@Composable
internal fun LocalTemplateActions(connection:ShmConnection,id:String,favorites:Set<String>?,
                                  history:(ReadQuery)->Unit,done:(String)->Unit) {
    CardData(connection,0,0,fetch = { it.templates().find(id) ?: throw ConnectionIssue.Failure("Шаблон не найден") }) { item ->
        var mode by remember { mutableStateOf("") }
        val close = { mode = "" }
        val draft = connection.templateDrafts.containsKey(id)
        val linked = item.origin?.field("template_id") ?: item.cloudId
        val owner = item.origin?.taskId("owner_id")
        LaunchedEffect(id) { if (id !in connection.openTemplates) connection.openTemplates.add(id) }
        Group {
            Item("Редактировать код",if (draft) "Есть черновик" else item.language) { mode = "edit" }
            Item("Настройки") { mode = "settings" }
            Item("Форма выполнения",value = item.fields.size.toString()) { mode = "fields" }
            Item("Выполнить","Сохраненная версия") { mode = "run" }
            if (favorites != null) Item(if (id in favorites) "Убрать из избранного" else "В избранное") { mode = "star" }
            DownloadTemplate(item)
            Item("Переименовать или переместить") { mode = "move" }
            Item("Клонировать") { mode = "clone" }
            Item("Сохранить версию","SHM Cloud") { mode = "version" }
            if (linked.matches(cloudPattern)) {
                Item("Версии",item.meta.field("version")) { history(ReadQuery(ReadSection.VERSIONS,value=linked,owner=owner,localTemplate=item.id,
                    author=item.origin?.field("owner_login").orEmpty(),catalogOrigin=when(item.origin?.field("source")) {
                        "marketplace" -> ReadSection.MARKET
                        "shared" -> ReadSection.SHARED
                        else -> ReadSection.OWN
                    })) }
                Item("Отвязать источник") { mode = "unlink" }
            }
            Item("Удалить локальный шаблон",error = true) { mode = "delete" }
        }
        when (mode) {
            "edit" -> CodeSession(connection,item,close,{ done("Сохранено · $it") })
            "fields","run" -> LaunchFields(connection,item,mode=="run",close,done)
            "version" -> SaveCloudVersion(connection,item,close,done)
            "" -> Unit
            else -> LocalChangeForm(connection,item,mode,favorites?.contains(id)==true,close,done)
        }
    }
}

@Composable
private fun LocalChangeForm(connection:ShmConnection,item:LiveTemplate,mode:String,star:Boolean,
                            close:()->Unit,done:(String)->Unit) {
    val action = when (mode) {
        "move" -> TemplateAction.RENAME
        "clone" -> TemplateAction.CLONE
        "delete" -> TemplateAction.DELETE
        "star" -> TemplateAction.FAVORITE
        else -> TemplateAction.SAVE
    }
    var target by remember { mutableStateOf(if (mode=="clone") item.id+"_copy" else item.id) }
    var description by remember { mutableStateOf(item.meta.optString("description","")) }
    var tags by remember { mutableStateOf(item.tags.joinToString(", ")) }
    var format by remember { mutableStateOf(item.format) }
    var public by remember { mutableStateOf(item.settings.field("allow_public").yesNo()=="Да") }
    val initial = remember { (protect(item.settings) as JSONObject).apply { remove("allow_public"); remove("format") } }
    var raw by remember { mutableStateOf(initial.toString(2)) }
    val title = when (mode) { "settings" -> "Настройки"; "unlink" -> "Отвязать источник"; else -> action.title }
    RecordForm(connection,title,mode=="delete",mode=="clone",close,{ message ->
        if (mode=="delete") {
            connection.openTemplates.remove(item.id)
            connection.templateDrafts.remove(item.id)
        }
        done(message)
    },{
        if (mode=="move") require(target.trim() !in connection.templateDrafts) { "Под этим именем уже есть черновик. Выберите другое имя." }
        val meta = item.meta.copyJson()
        val settings = item.settings.copyJson()
        val changes = mutableListOf<String>()
        val next = when (mode) {
            "settings" -> {
                val json = recordJson(raw) as? JSONObject ?: throw IllegalArgumentException("Нужен объект JSON")
                require(!json.has("format") && !json.has("allow_public")) { "Используйте переключатели формы" }
                mergeUserSettings(settings,jsonChanges(initial,json,changes,removals=mutableSetOf()))
                settings.put("format",format).put("allow_public",public)
                meta.put("description",description).put("tags",org.json.JSONArray(splitValues(tags)))
                LiveTemplate(item.id,item.text,settings,meta)
            }
            "unlink" -> LiveTemplate(item.id,item.text,settings,meta.unlinked())
            "clone" -> LiveTemplate(target.trim(),item.text,settings,meta.unlinked())
            else -> null
        }
        TemplateChange(action,item,next,if (mode=="move") target.trim() else "",favorite=!star,
            details = if (changes.isEmpty()) mapOf("Операция" to title) else mapOf("Настройки" to changes.joinToString()))
    }) {
        FieldRow("Шаблон",item.id)
        when (mode) {
            "settings" -> {
                HubField(description,{ description = it },label="Описание",singleLine=false)
                HubField(tags,{ tags = it },label="Теги")
                Flag("Публичный шаблон (allow_public)",public) { public = it }
                if (public) Text("Запуск без авторизации в SHM",color=colors.error)
                Pick("Формат ответа",format,outputFormats,{ it }) { format = it }
                ContentField("Настройки",raw,true) { raw = it }
            }
            "clone","move" -> HubField(target,{ target = it },label="Каталог/имя")
            "unlink" -> Caption("Локальная копия останется. Облачные версии не удалятся.")
            "delete" -> Caption("Облачные версии не удалятся.")
        }
        if (mode == "move") Caption("Ссылки на прежнее имя в событиях и шаблонах автоматически не изменятся.")
        if (mode=="delete" && connection.templateDrafts.containsKey(item.id))
            Text("Несохраненный черновик будет удален.",color=colors.error)
    }
}

@Composable
private fun LaunchFields(connection:ShmConnection,item:LiveTemplate,run:Boolean,close:()->Unit,done:(String)->Unit) {
    var fields by remember { mutableStateOf(item.fields) }
    val values = remember { mutableStateMapOf<String,String>() }
    var index by remember { mutableStateOf<Int?>(null) }
    var selecting by remember { mutableStateOf<String?>(null) }
    var owner by remember { mutableStateOf<Long?>(null) }
    var dry by remember { mutableStateOf(true) }
    var byService by remember { mutableStateOf(false) }
    var usi by remember { mutableStateOf("") }
    var cmd by remember { mutableStateOf<TemplateChange?>(null) }
    var output by remember { mutableStateOf<String?>(null) }
    if (output != null) {
        HubOverlay("Результат выполнения",close,false,secure=true) {
            Caption(joinInfo(item.id,"#$owner",if (byService) "US ID $usi" else ""))
            TemplateOutput(output.orEmpty(),item.format)
        }
        return
    }
    RecordForm(connection,if (run) "Выполнить" else "Форма выполнения",false,false,close,{
        if (run) output = cmd?.result else done(it)
    },{
        if (run && byService) TemplateChange(TemplateAction.RUN_SERVICE,item,user=owner,dry=dry,
            service=usi.toLongOrNull()).also { cmd=it }
        else if (run) TemplateChange(TemplateAction.RUN,item,user=owner,dry=dry,arguments=item.arguments(values)).also { cmd = it }
        else TemplateChange(TemplateAction.SAVE,item,item.withForm(fields,values),details=mapOf("Параметры" to fields.joinToString { it.key }))
    }) {
        if (run) {
            Group { Item("Выполнить для",owner?.let { "#$it" } ?: "Выберите пользователя") { selecting = "" } }
            Flag("Выполнить для услуги",byService) { byService=it }
            if (byService) {
                HubField(usi,{ usi=it.filter(Char::isDigit).take(18) },label="ID услуги пользователя (usi)",
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                Caption("Запуск с usi использует настройки сохраненного шаблона без параметров формы.")
            }
            Flag("Тестовый запуск (dry_run)",dry) { dry = it }
            Caption("Даже при dry_run шаблон может обращаться к внешним сервисам.")
        } else TextButton(onClick = { index = -1 }) { Text("Добавить параметр") }
        if (!byService) fields.forEachIndexed { pos,f ->
            val value = values[f.key] ?: if (f in item.fields) item.initial(f) else f.initial
            val label = f.label + if (f.required) " *" else ""
            if (!run) Group {
                Item(f.key,f.kind.title) { index = pos }
                Row {
                    if (pos > 0) TextButton(onClick = { fields = fields.toMutableList().apply { add(pos-1,removeAt(pos)) } }) { Text("Выше") }
                    TextButton(onClick = { fields = fields - f; values.remove(f.key) }) { Text("Удалить параметр") }
                }
            }
            when (f.kind) {
                InputKind.FLAG -> Flag(label,value=="true" || value=="1") { values[f.key]=it.toString() }
                InputKind.USER -> Group { Item(label,value.ifBlank { "Выберите пользователя" }) { selecting=f.key } }
                InputKind.LIST -> Pick(label,value,f.options,{ it }) { values[f.key]=it }
                else -> HubField(value,{ values[f.key]=it },label=label,singleLine=f.kind!=InputKind.AREA,
                    keyboardOptions=KeyboardOptions(keyboardType=if(f.kind==InputKind.NUMBER) KeyboardType.Decimal else KeyboardType.Text))
            }
            if (f.hint.isNotBlank()) Caption(f.hint)
        }
        index?.let { i ->
            ParameterForm(fields.getOrNull(i),{ index=null }) { field ->
                require(fields.withIndex().none { it.index!=i && it.value.key==field.key }) { "Ключ уже используется" }
                fields = if (i<0) fields + field else fields.toMutableList().apply { set(i,field) }
                values.remove(field.key)
                index=null
            }
        }
        selecting?.let { key ->
            SelectRecordUser(connection,"Пользователь",{ selecting=null }) {
                if (key.isEmpty()) { if (owner!=it) usi=""; owner=it } else values[key]=it.toString()
                selecting=null
            }
        }
    }
}

package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import org.json.JSONArray
import org.json.JSONObject

internal fun versionChange(item:LiveTemplate,version:String,note:String,path:String,copy:Boolean):TemplateChange {
    require(version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+"""))) { "Укажите версию в формате 1.0.0" }
    val meta = (if (copy) item.meta.unlinked() else item.meta.copyJson())
        .put("version",version).put("version_description",note)
    val payload = JSONObject().put("template",item.text).put("settings",item.settings).put("meta",meta).put("version",version)
    val ref = item.origin?.field("template_id") ?: item.cloudId
    if (copy || ref.isBlank()) {
        require(validTemplatePath(path)) { "Проверьте путь в облаке" }
        payload.put("path",path)
        if (copy) payload.put("create_new",1)
    } else {
        require(ref.matches(cloudPattern))
        payload.put("template_id",ref)
    }
    return TemplateChange(TemplateAction.VERSION,item,remote=payload,details=mapOf(
        "Версия" to version,"Описание изменений" to note,"Назначение" to if (payload.has("path")) path else ref,
        "Отправка" to "Исходный код, метаданные и настройки будут отправлены в SHM Cloud"))
}

@Composable
internal fun SaveCloudVersion(connection:ShmConnection,item:LiveTemplate,close:()->Unit,done:(String)->Unit) {
    var version by remember { mutableStateOf(runCatching { bump(item.meta.field("version")) }.getOrDefault("1.0.0")) }
    var note by remember { mutableStateOf("") }
    var path by remember { mutableStateOf(item.id) }
    var copy by remember { mutableStateOf(item.origin != null) }
    RecordForm(connection,"Сохранить версию",false,false,close,done,{
        versionChange(item,version.trim(),note,path.trim(),copy)
    }) {
        FieldRow("Шаблон",item.id)
        Flag("Создать новую копию в облаке",copy) { copy=it }
        if (copy || item.cloudId.isBlank() && item.origin == null) HubField(path,{ path=it },label="Путь в облаке")
        if (item.origin != null && !copy) Caption("Запись в источник требует права редактирования")
        HubField(version,{ version=it },label="Версия")
        HubField(note,{ note=it },label="Описание изменений",singleLine=false)
        Caption("Проверьте код и настройки на наличие секретов перед отправкой.")
    }
}

internal fun importedTemplate(query:ReadQuery,revision:CloudRevision,result:JSONObject,
                              path:String,local:LiveTemplate?):LiveTemplate {
    require(validTemplatePath(path) && query.value == result.field("template_id") && revision == result.revision())
    val meta = result.getJSONObject("meta").unlinked()
    for (field in listOf("rating","installs","owner")) {
        meta.remove(field)
        if (local?.meta?.has(field)==true) meta.put(field,local.meta.get(field))
    }
    meta.put("version",revision.version)
    if (query.catalogOrigin == ReadSection.OWN || query.owner == null) meta.put("cloud_template_id",query.value)
    else {
        val link = JSONObject().put("template_id",query.value).put("content_hash",revision.hash)
            .put("version",revision.version).put("owner_id",query.owner.toString()).put("owner_login",query.author)
            .put("source",if (query.catalogOrigin == ReadSection.MARKET) "marketplace" else "shared")
        if (local?.origin?.has("check_updates")==true) link.put("check_updates",local.origin.get("check_updates"))
        meta.put("import_source",link)
    }
    return LiveTemplate(path,result.getString("template"),result.getJSONObject("settings"),meta)
}

internal val ReadQuery.canManageCloudTemplate: Boolean
    get() = catalogOrigin == ReadSection.OWN || (catalogOrigin == null && owner == null && localTemplate.isNotEmpty())

@Composable
internal fun CloudTemplateActions(connection:ShmConnection,row:ReadRow,ref:SourceRef.Cloud,section:ReadSection,done:(String)->Unit) {
    val query = ref.history
    var mode by remember { mutableStateOf("") }
    val close = { mode="" }
    val own = query.canManageCloudTemplate
    Group {
        Item("Сравнить и импортировать") { mode="import" }
        if (!own && query.owner != null) {
            Item("Проверять обновления") { mode="track" }
            if (query.catalogOrigin == ReadSection.MARKET || section == ReadSection.MARKET)
                Item("Оценить") { mode="vote" }
        }
        if (own) {
            Item("Логин автора") { mode="author" }
            Item("Поделиться") { mode="share" }
            Item("Снять с публикации") { mode="unpublish" }
            if (ref.revision != null) Item("Удалить версию",error=true) { mode="remove" }
            else Item("Удалить все версии",error=true) { mode="all" }
        }
    }
    if (mode.isNotBlank()) HubOverlay(row.title,close,false,secure=true) {
        CardData(connection,0,0,fetch = { api -> api.cloudInfo(query) }) { info ->
            when (mode) {
                "import" -> ImportTemplate(connection,query,ref.revision,info,close,done)
                "share" -> ShareTemplate(connection,query,info,close,done)
                "author" -> CardData(connection,1,0,fetch={ it.cloudAuthor() }) { login ->
                    if (login.isNotBlank()) FieldRow("Логин автора",login)
                    else CloudCommand(connection,query,ref.revision,mode,close,done)
                }
                "track" -> CardData(connection,2,0,fetch={ it.tracking(query) }) { tracking ->
                    CloudCommand(connection,query,ref.revision,mode,close,done,tracking.field("subscribed").yesNo()=="Да")
                }
                else -> CloudCommand(connection,query,ref.revision,mode,close,done)
            }
        }
    }
}

@Composable
private fun ImportTemplate(connection:ShmConnection,query:ReadQuery,chosen:CloudRevision?,info:JSONObject,
                           close:()->Unit,done:(String)->Unit) {
    val revisions = info.objects("versions").map { it.revision() }
    var revision by remember { mutableStateOf(chosen ?: revisions.firstOrNull()) }
    val selected = revision
    if (selected == null || selected !in revisions) { Caption("Обновите список версий"); return }
    val restore = query.localTemplate.isNotEmpty()
    var path by remember { mutableStateOf(query.localTemplate.ifBlank { info.field("path") }) }
    var compare by remember { mutableStateOf("") }
    var otherVersion by remember { mutableStateOf<CloudRevision?>(null) }
    Pick("Версия",selected,revisions,{ it.version }) { revision=it }
    if (!restore) HubField(path,{ path=it },label="Имя локальной копии")
    CardData(connection,1,0,fetch={ it.templateNames() }) { names ->
        Pick("Сравнить с локальным шаблоном",compare,listOf("")+names,{ it.ifBlank { "По имени" } }) { compare=it }
    }
    if (revisions.size > 1) Pick("Сравнить с версией",otherVersion,listOf(null) + revisions,
        { it?.version ?: "Локальный шаблон" }) { otherVersion=it }
    var preview by remember(path,selected,compare,otherVersion) { mutableStateOf(false) }
    HubAction({ preview=true },Modifier.fillMaxWidth(),enabled=validTemplatePath(path)) { Text("Сравнить") }
    if (preview) key(path,selected,compare,otherVersion) {
        CardData(connection,2,0,fetch={ api ->
            val current = api.templates().find(path)
            val before = otherVersion?.let { revision ->
                val row = api.cloudCopy(query,revision)
                LiveTemplate(path,row.getString("template"),row.getJSONObject("settings"),row.getJSONObject("meta"))
            } ?: if (compare.isBlank()) current else api.templates().find(compare)
            Triple(current,before,api.cloudCopy(query,selected))
        }) { (current,before,result) ->
            val next = importedTemplate(query,selected,result,path,current)
            Changes(Document(before?.text.orEmpty()),Document(next.text))
            if (before != null && configVersion(before.settings) != configVersion(next.settings)) Caption("Настройки отличаются")
            if (before != null && configVersion(before.meta) != configVersion(next.meta)) Caption("Метаданные отличаются")
            if (current != null && !restore) Caption("Такой шаблон уже существует. Выберите другое имя.")
            else if (restore && (current == null || (current.origin?.field("template_id") ?: current.cloudId) != query.value))
                Caption("Связь с облаком изменилась. Обновите список.")
            else {
                var confirm by remember { mutableStateOf(false) }
                val title = if (restore) "Восстановить версию" else "Импортировать"
                HubAction({ confirm=true },Modifier.fillMaxWidth()) { Text(title) }
                if (confirm) RecordForm(connection,title,false,false,{ confirm=false },done,{
                    TemplateChange(if (restore) TemplateAction.SAVE else TemplateAction.CREATE,current,next,
                        details=mapOf("Версия" to selected.version,"Локальный путь" to path))
                }) {
                    Text("Будут записаны код, настройки и метаданные версии ${selected.version}.")
                    if (!restore && next.origin != null) Caption("SHM Cloud получит отметку о скачивании и запрос на подписку на обновления.")
                    if (restore) {
                        Text("Текущая версия будет заменена.",color=colors.error)
                        Changes(Document(requireNotNull(current).text),Document(next.text))
                    }
                    DocumentRow(title,"Настройки",(protect(next.settings) as JSONObject).toString(2))
                    TextButton(onClick=close) { Text("Закрыть") }
                }
            }
        }
    }
}

@Composable
private fun CloudCommand(connection:ShmConnection,query:ReadQuery,revision:CloudRevision?,mode:String,
                         close:()->Unit,done:(String)->Unit,subscribed:Boolean=false) {
    val action = when(mode) {
        "vote" -> TemplateAction.VOTE
        "author" -> TemplateAction.AUTHOR
        "track" -> TemplateAction.TRACK
        "remove" -> TemplateAction.REMOVE_VERSION
        "all" -> TemplateAction.REMOVE_ALL
        else -> TemplateAction.UNPUBLISH
    }
    var login by remember { mutableStateOf("") }
    var rating by remember { mutableIntStateOf(5) }
    var enabled by remember { mutableStateOf(subscribed) }
    val delete = mode in listOf("remove","all")
    RecordForm(connection,action.title,delete,false,close,done,{
        val payload = JSONObject().put("template_id",query.value)
        val details = linkedMapOf("ID" to query.value)
        when(mode) {
            "vote" -> {
                payload.put("owner_id",query.owner).put("rating",rating)
                details["Оценка"] = rating.toString()
            }
            "track" -> {
                payload.put("owner_id",query.owner).put("mode","subscribe").put("enabled",if(enabled) 1 else 0)
                details["Проверять обновления"] = if (enabled) "Да" else "Нет"
            }
            "author" -> {
                require(login.matches(Regex("[A-Za-z][A-Za-z0-9_-]{2,15}"))) { "Введите логин от 3 до 16 символов" }
                payload.remove("template_id")
                payload.put("login",login)
                details["Логин"] = login
            }
            "all" -> {
                payload.put("confirmed",1)
                details["Последствие"] = "Все облачные версии будут удалены, локальные копии отвязаны"
            }
            "remove" -> {
                payload.put("version",requireNotNull(revision).version)
                details["Версия"] = revision.version
            }
        }
        TemplateChange(action,remote=payload,details=details)
    }) {
        FieldRow("ID",query.value)
        when(mode) {
            "author" -> HubField(login,{ login=it },label="Логин автора")
            "vote" -> Pick("Оценка",rating,(1..5).toList(),{ "$it / 5" }) { rating=it }
            "track" -> Flag("Проверять обновления",enabled) { enabled=it }
            "remove" -> FieldRow("Версия",revision?.version.orEmpty())
            "all" -> Text("Все версии в SHM Cloud будут удалены. Локальные копии останутся без привязки.",color=colors.error)
            else -> Caption("Выборочный доступ сохранится.")
        }
    }
}

@Composable
private fun ShareTemplate(connection:ShmConnection,query:ReadQuery,info:JSONObject,close:()->Unit,done:(String)->Unit) {
    val revision = info.field("access_revision")
    if (!revision.matches(Regex("[a-f0-9]{64}")) || info.optJSONArray("recipients")==null) {
        Caption("Не удалось подтвердить актуальный список доступов")
        return
    }
    var path by remember { mutableStateOf(info.field("path")) }
    var description by remember { mutableStateOf(info.child("meta").optString("description","")) }
    var tags by remember { mutableStateOf(info.child("meta").optJSONArray("tags")?.strings()?.joinToString().orEmpty()) }
    var visibility by remember { mutableStateOf("") }
    val recipients = remember { info.objects("recipients").map { recipient ->
        recipient.field("recipient_id") to recipient.field("permission")
    }.toMutableStateList() }
    var identifier by remember { mutableStateOf("") }
    RecordForm(connection,"Поделиться",false,false,close,done,{
        require(validTemplatePath(path) && description.isNotBlank()) { "Проверьте путь и описание" }
        require(visibility in setOf("public","selective")) { "Выберите видимость" }
        require(recipients.map { it.first }.distinct().size == recipients.size) { "Повторяются получатели" }
        require(identifier.isBlank()) { "Добавьте получателя или очистите поле" }
        val list = JSONArray()
        for ((key,permission) in recipients) {
            require(key.isNotBlank() && permission in setOf("read","edit")) { "Проверьте получателей" }
            val field = when { key.toLongOrNull()!=null -> "recipient_id"; '@' in key -> "email"; else -> "login" }
            list.put(JSONObject().put(field,key).put("permission",permission))
        }
        val meta = JSONObject().put("description",description)
        if (visibility=="public") meta.put("tags",JSONArray(splitValues(tags)))
        val request = JSONObject().put("template_id",query.value).put("new_path",path).put("visibility",visibility)
            .put("emails",JSONArray()).put("recipients",list).put("access_revision",revision).put("meta",meta)
        TemplateChange(TemplateAction.SHARE,remote=request,details=mapOf("Путь" to path,
            "Видимость" to if (visibility=="public") "Всем" else "Выборочно",
            "Получатели" to recipients.joinToString { "${it.first} · ${it.second}" }.ifBlank { "Нет" }))
    }) {
        HubField(path,{ path=it },label="Путь")
        HubField(description,{ description=it },label="Описание",singleLine=false)
        Pick("Видимость",visibility,listOf("selective","public"),{
            when(it) { "public" -> "Всем"; "selective" -> "Выборочно"; else -> "Выберите" }
        }) { visibility=it }
        if (visibility=="public") {
            Text("Все версии будут опубликованы бесплатно.",color=colors.error)
            HubField(tags,{ tags=it },label="Теги")
        } else if (visibility=="selective") Caption("Снимает публичный доступ.")
        recipients.toList().forEachIndexed { index,(user,permission) ->
            Pick(user,permission,listOf("read","edit"),{ if (it=="read") "Чтение" else "Редактирование" }) {
                recipients[index]=user to it
            }
            TextButton(onClick={ recipients.removeAt(index) }) { Text("Убрать") }
        }
        HubField(identifier,{ identifier=it.trim().lowercase() },label="Логин или email")
        TextButton(onClick={ recipients.add(identifier to "read"); identifier="" },
            enabled=identifier.isNotBlank() && identifier.toLongOrNull()==null && recipients.none { it.first==identifier }) {
            Text("Добавить получателя")
        }
    }
}

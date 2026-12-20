package dev.pinkerton.shmhub

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ConfigurationScreen(connection: ShmConnection, open: Open, searchRequested: Boolean, onFocused: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(SettingsTab.GENERAL) }
    var revision by remember { mutableIntStateOf(0) }
    var operation by remember { mutableStateOf<AdminDialog?>(null) }
    var creating by remember { mutableStateOf(false) }
    var arrayEditor by remember { mutableStateOf<SettingsBlock?>(null) }
    var removing by remember { mutableStateOf<SettingsBlock?>(null) }
    var editor by remember { mutableStateOf<ConfigEdit?>(null) }
    var saved by remember { mutableStateOf("") }
    var picker by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    fun select(next: SettingsTab) {
        focus.clearFocus()
        saved = ""
        if (next == SettingsTab.PAYMENTS) open(ReadSection.PROVIDERS.route)
        else if (next != tab) {
            tab = next
            query = ""
            search = false
        }
    }
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            search = true
            onFocused()
        }
    }
    LaunchedEffect(search) { if (search) requester.requestFocus() }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        SectionTabs(ReadSection.CONFIG, ReadSection.CONFIG, open) {}
        TextButton(onClick={ connection.downloads.dialog=true }) { Text("Загрузка данных") }
        HorizontalDivider(color = colors.surfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { picker = true }) { Icon(Icons.AutoMirrored.Filled.List, "Разделы конфигурации") }
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                for (entry in SettingsTab.entries) {
                    val locator = remember(entry) { BringIntoViewRequester() }
                    if (entry == tab) LaunchedEffect(tab) { locator.bringIntoView() }
                    Box(Modifier.bringIntoViewRequester(locator)) {
                        HubTab(entry == tab, { select(entry) }, { Text(entry.title) })
                    }
                }
            }
            IconButton(onClick = { revision++ }, enabled = !connection.busy) {
                Icon(Icons.Default.Refresh, "Обновить")
            }
        }
        if (search || tab == SettingsTab.ALL) {
            HubField(query, { query = it.take(128) }, Modifier.focusRequester(requester),
                placeholder = { Text(if (tab == SettingsTab.ALL) "Ключ" else "Поиск в разделе") },
                trailingIcon = { IconButton(onClick = {
                    query = ""
                    search = false
                    focus.clearFocus()
                }) { Icon(Icons.Default.Close,"Очистить") } })
        }
        if (saved.isNotBlank()) Text(saved, Modifier.padding(vertical = 8.dp), color = colors.primary)
        key(tab) {
            CardData(connection, tab.ordinal.toLong(), revision, fetch = { it.configuration(tab) }) { data ->
                val term = query.trim()
                val filtered = data.filter { section ->
                    section.title.contains(term,true) || section.items.any {
                        it.label.contains(term,true) || it.value.contains(term,true)
                    }
                }
                key(term) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 26.dp)) {
                        if (tab == SettingsTab.BOTS) item {
                            Caption("Статус вебхука по данным SHM")
                            TextButton(onClick = { operation = AdminDialog(AdminAction.ADD_BOT) },
                                enabled = !connection.busy) { Text("Новый Telegram бот") }
                        }
                        if (tab == SettingsTab.ALL) item {
                            Row {
                                TextButton(onClick={ creating=true },enabled=!connection.busy) { Text("Создать конфигурацию") }
                                TableButton(connection,TableSource(Endpoint.CONFIG),open) { key ->
                                    query=key
                                    revision++
                                }
                            }
                            Caption("Показано: ${filtered.size}")
                        }
                        if (filtered.isEmpty()) item { Item("Нет данных") }
                        items(filtered) { section ->
                            SettingsSection(section, open, connection,{ removing=section },{ arrayEditor=section }) {
                                saved = ""
                                editor = it
                            }
                            AdminButtons(section,connection.busy) { operation = it }
                        }
                    }
                }
            }
        }
    }
    arrayEditor?.let { section ->
        var json by remember(section) { mutableStateOf(markArray(requireNotNull(section.json)).toString(2)) }
        RecordForm(connection,"Изменить массив",false,false,{ arrayEditor=null },{
            saved=it
            arrayEditor=null
            revision++
        },{
            ConfigKeyChange(section.title,section.keyVersion,json,arrayEdit=true)
        }) {
            FieldRow("Ключ",section.title)
            Caption("Не перемещайте и не удаляйте скрытые значения. Они сохраняются на прежних местах.")
            ContentField("Значение",json,true) { json=it }
        }
    }
    if (creating || removing!=null) {
        fun dismiss() { creating=false; removing=null }
        ConfigKeyForm(connection,removing,::dismiss) {
            dismiss()
            saved=it
            query=""
            revision++
        }
    }
    operation?.let { dialog ->
        AdminActionForm(connection,dialog,{ operation = null }) {
            operation = null
            saved = it
            revision++
        }
    }
    editor?.let { form ->
        SettingsEditor(form, connection, { editor = null }) {
            editor = null
            saved = "Сохранено · ${form.title}"
            revision++
        }
    }
    if (picker) ChoiceSheet("Конфигурация", tab, SettingsTab.entries, { it.title },
        { picker = false }) { select(it) }
}

@Composable
private fun SettingsSection(section: SettingsBlock, open: Open, connection: ShmConnection, remove:()->Unit, editArray:()->Unit, edit: (ConfigEdit) -> Unit) {
    var source by remember(section) { mutableStateOf<String?>(null) }
    var document by remember(section) { mutableStateOf<Setting?>(null) }
    val json = section.json
    if (json != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Item(section.title, if (json == "Скрыто") "Значение скрыто" else "JSON") {
                    document = Setting("Значение",json)
                }
            }
            section.editors.singleOrNull()?.let { form ->
                IconButton(onClick = { edit(form) }) { Icon(Icons.Default.Edit, "Изменить ${form.title}") }
            }
            if (json.startsWith("[") && section.keyVersion!=null && !section.title.startsWith("_"))
                IconButton(onClick=editArray,enabled=!connection.busy) {
                    Icon(Icons.Default.Edit,"Изменить массив ${section.title}")
                }
            if (section.keyVersion!=null && !section.title.startsWith("_"))
                IconButton(onClick=remove,enabled=!connection.busy) {
                    Icon(Icons.Default.Delete,"Удалить ${section.title}",tint=colors.error)
                }
        }
        HorizontalDivider(color = colors.surfaceVariant)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Text(section.title, Modifier.weight(1f),fontSize = 18.sp,fontWeight = FontWeight.Bold)
            section.editors.singleOrNull()?.let { form ->
                TextButton(onClick = { edit(form) }) { Text("Изменить") }
            }
        }
        if (section.editors.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            section.editors.forEach { form ->
                HubAction({ edit(form) }, secondary = true) { Text(form.title) }
            }
        }
        Group {
            for ((index, field) in section.items.withIndex()) {
                if (index > 0) HorizontalDivider(color = colors.surfaceVariant)
                val form = section.editors.firstOrNull { candidate -> candidate.fields.any { it.label == field.label } }
                    ?: section.editors.singleOrNull()
                when {
                    field.route != null -> Item(field.label,field.value) { open(field.route) }
                    field.template && field.value.isNotBlank() ->
                        Item(field.label,field.value,icon = pageIcon(libraryPage)) { source = field.value }
                    field.value.length > 120 || field.label.startsWith("Текст письма") && field.value.isNotBlank() ->
                        Item(field.label, field.value.take(110) + if (field.value.length > 110) "…" else "") { document = field }
                    form != null -> Box(Modifier.fillMaxWidth().clickable { edit(form) }) {
                        if (field.label.length > 22 || field.value.length > 22) Item(field.label,field.value.ifBlank { "Не задано" })
                        else FieldRow(field.label,field.value.ifBlank { "Не задано" })
                    }
                    field.label.length > 22 || field.value.length > 22 -> Item(field.label,field.value.ifBlank { "Не задано" })
                    else -> FieldRow(field.label,field.value.ifBlank { "Не задано" })
                }
            }
        }
    }
    source?.let { SourceViewer(it, SourceRef.Local(it), connection) { source = null } }
    document?.let { doc ->
        val language = if (json != null) "JSON" else if (doc.label.startsWith("Текст письма")) defaultSyntax else "Текст"
        ReadOnlyCode(section.title,doc.label,remember(doc) { doc.value.lines() },language,{ document = null })
    }
}

@Composable
internal fun LogStatistics(stats: List<Pair<String,String>>) {
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(14.dp), color = colors.surfaceVariant) {
        Row(Modifier.fillMaxWidth().clickable { expanded = true }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            for ((label,value) in listOf(stats.first(),stats.last())) {
                Column(Modifier.weight(1f)) {
                    Text(label, fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Text(value, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Icons.Default.KeyboardArrowDown, "Статистика запросов")
        }
    }
    if (expanded) HubOverlay("Логи API", { expanded = false }, true, secure = true) {
        FieldRow(stats.first().first,stats.first().second)
        Label("На этой странице")
        Group {
            for ((label,value) in stats.drop(1)) {
                if (value.length > 18) Item(label,value) else FieldRow(label,value)
            }
        }
    }
}

@Composable
internal fun LogDetails(entry: ApiLog, open: Open) {
    val context = LocalContext.current
    var notice by remember { mutableStateOf("") }
    Label("Запрос")
    Group {
        FieldRow("Метод",entry.method)
        FieldRow("Код ответа",entry.code)
        FieldRow("Время ответа",entry.time)
        FieldRow("Дата",entry.date)
        Item("URL",entry.route)
        if (entry.description.isNotBlank()) Item("Описание",entry.description)
    }
    Label("Контекст")
    Group {
        FieldRow("IP",entry.ip)
        OwnerRow("Пользователь", entry.owner, open)
    }
    if (entry.documents.isNotEmpty()) {
        Label("Данные")
        Group {
            for ((label,body) in entry.documents) {
                val syntax = if (body.startsWith("{") || body.startsWith("[")) "JSON" else "Текст"
                DocumentRow("Запись лога", label, body, syntax)
            }
        }
    }
    HubAction(onClick = {
        notice = runCatching {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Запись лога",entry.copyText()))
            "Скопировано"
        }.getOrDefault("Ошибка копирования")
    }, modifier = Modifier.fillMaxWidth(), secondary = true) { Text("Скопировать") }
    if (notice.isNotBlank()) Caption(notice)
}

@Composable
private fun ConfigKeyForm(connection:ShmConnection,section:SettingsBlock?,close:()->Unit,done:(String)->Unit) {
    var name by remember { mutableStateOf(section?.title.orEmpty()) }
    var json by remember { mutableStateOf("{}") }
    val delete = section!=null
    RecordForm(connection,if (delete) "Удаление конфигурации" else "Создание конфигурации",
        delete,!delete,close,done,{
            ConfigKeyChange(name.trim(),section?.keyVersion,json)
        }) {
        if (section==null) {
            HubField(name,{ name=it },label="Ключ *")
            Caption("До 32 символов")
            ContentField("Значение",json,true) { json=it }
        } else {
            FieldRow("Ключ",section.title)
            Text("Будет удален весь раздел, включая скрытые значения. Это может повлиять на вход или работу сервисов.",color=colors.error)
        }
    }
}

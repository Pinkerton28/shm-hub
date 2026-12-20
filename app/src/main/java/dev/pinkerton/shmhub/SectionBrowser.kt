package dev.pinkerton.shmhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

@Composable
internal fun UserSectionLinks(open: Open) {
    val items = sections.first { it.title == usersPage }.children
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        items.forEach { child ->
            HubTab(child == "Профили", { if (child != "Профили") open("$usersPage/$child") }, { Text(child) })
        }
    }
}

private val cloudLibrary = listOf(ReadSection.TEMPLATES, ReadSection.OWN, ReadSection.SHARED, ReadSection.MARKET)
private val cloudViews = listOf(ReadSection.CLOUD, ReadSection.SUBSCRIPTION, ReadSection.PROVIDERS, ReadSection.CURRENCIES)
private val periods = listOf(-1 to "Текущий месяц", 1 to "1 месяц", 3 to "3 месяца", 6 to "6 месяцев", 12 to "12 месяцев")

@Composable
internal fun SectionTabs(root: ReadSection, section: ReadSection, open: Open, replace: (ReadQuery) -> Unit) {
    val group = sections.find { root.route.startsWith(it.title + "/") }
    val localTabs = when (root) {
        in cloudLibrary -> cloudLibrary
        in cloudViews -> cloudViews
        else -> emptyList()
    }
    val scroll = rememberScrollState()
    Row(Modifier.horizontalScroll(scroll)) {
        if (localTabs.isNotEmpty()) {
            localTabs.forEach { item ->
                val requester = remember(item) { BringIntoViewRequester() }
                if (item == section) LaunchedEffect(item) { requester.bringIntoView() }
                Box(Modifier.bringIntoViewRequester(requester)) {
                    HubTab(item == section, { replace(ReadQuery(item)) }, {
                        Text(if (item == ReadSection.TEMPLATES) "Локальные" else item.title)
                    })
                }
            }
        } else if (group != null) {
            group.children.forEach { name ->
                val path = "${group.title}/$name"
                HubTab(section.route == path, { if (path != section.route) open(path) }, { Text(name) })
            }
        }
    }
}

@Composable
internal fun SectionBrowser(
    connection: ShmConnection, root: ReadSection, open: Open,
    searchRequested: Boolean, onFocused: () -> Unit, profileId: Long?, path: SectionNavigation?
) {
    if (root == ReadSection.TOPOLOGY) {
        TopologyScreen(connection,open,searchRequested,onFocused)
        return
    }
    if (root == ReadSection.CONFIG) {
        ConfigurationScreen(connection, open, searchRequested, onFocused)
        return
    }
    val navigation = path ?: connection.library
    if (navigation.current.query.section in cloudViews) {
        LiveCloudScreen(connection,navigation.current.query.section,open,searchRequested,onFocused)
        return
    }
    val stack = navigation.stack
    val current = navigation.current
    val query = current.query
    val section = query.section
    var newTemplate by remember(current) { mutableStateOf(false) }
    var folder by remember(current) { mutableStateOf("") }
    var mode by remember(current) { mutableStateOf("Все") }
    var descending by remember(current) { mutableStateOf(false) }
    val local = section == ReadSection.TEMPLATES
    var newPerson by remember(current) { mutableStateOf<PeopleKind?>(null) }
    var newTask by remember(current) { mutableStateOf(false) }
    var newServer by remember(current) { mutableStateOf<ServerKind?>(null) }
    var newCatalog by remember(current) { mutableStateOf<CardKind?>(null) }
    var creating by remember(current) { mutableStateOf(false) }
    var notice by remember(current) { mutableStateOf("") }
    var ordering by remember(query) { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var refreshReport by remember { mutableStateOf(false) }
    var charts by rememberSaveable { mutableStateOf(true) }
    val dashboard=section==ReadSection.ANALYTICS && charts && !searchRequested
    var result by remember(query) { mutableStateOf<ReadResult?>(null) }
    var selected by remember(query, reload) { mutableStateOf<ReadRow?>(null) }
    val term = current.term
    var field by remember(query) { mutableStateOf(query.field) }
    val category by current.category
    var choosing by remember { mutableStateOf(false) }
    var loading by remember(query, reload) { mutableStateOf(true) }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun load(target: ReadQuery, nested: Boolean = false) {
        focus.clearFocus()
        if (target == query) reload++ else navigation.open(target, nested)
        selected = null
    }
    fun previous() {
        focus.clearFocus()
        navigation.back()
    }
    BackHandler(stack.isNotEmpty() && selected == null, ::previous)
    val part=DownloadPart.entries.firstOrNull { it.section==section }
    val copyTime=connection.downloads.saved[part]?.time
    LaunchedEffect(query, reload, copyTime) {
        snapshotFlow { connection.busy }.first { !it }
        if (copyTime==null && result?.savedAt!=null) result=null
        val destination = query
        val attempt = reload
        val force = refreshReport && section==ReadSection.ANALYTICS
        refreshReport=false
        loading=true
        connection.loadSection(destination,force) { data ->
            if (navigation.current === current && attempt == reload) result = data
        }
        snapshotFlow { connection.busy }.first { !it }
        loading = false
    }
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            if (section==ReadSection.ANALYTICS) charts=false
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }

    val data = result
    val statuses = section.statuses
    val categories = if (statuses.isNotEmpty()) statuses else
        data?.rows.orEmpty().map { it.filter }.filter(String::isNotBlank).distinct()
    val chosen = if (statuses.isEmpty()) category else query.status
    fun categoryLabel(value: String) = when {
        value.isEmpty() -> "Все"
        section == ReadSection.GROUPS -> if (value == "1") "Администратор" else "Пользователь"
        section == ReadSection.SERVERS -> serverState(value)
        section == ReadSection.SERVER_GROUPS -> distributionName(value)
        statuses.isNotEmpty() -> value.statusTitle()
        else -> value
    }
    val matches = data?.rows.orEmpty().filter {
        (category.isBlank() || category == it.filter) && it.matchesSearch(section, term)
    }
    val shown = if (!local) matches else matches.filter {
        when (mode) {
            "Избранное" -> it.title in data?.favorites.orEmpty()
            "Открытые" -> it.title in connection.openTemplates
            "Каталоги" -> it.title.substringBeforeLast('/',"") == folder
            else -> true
        }
    }.sortedBy { it.title.lowercase() }.let { if (descending) it.reversed() else it }
    val folders = if (local && mode == "Каталоги") matches.mapNotNull {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val rest = it.title.removePrefix(prefix)
        if (it.title.startsWith(prefix) && '/' in rest) prefix + rest.substringBefore('/') else null
    }.distinct().sorted() else emptyList()
    val numeric = section.paged && section.numeric(field)
    fun search() {
        if (section.paged) load(query.copy(field = field, value = current.term.trim(), offset = 0)) else focus.clearFocus()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (stack.isNotEmpty()) {
            TextButton(onClick = ::previous) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null)
                Text(stack.last().query.section.title)
            }
            Text(section.title, style = MaterialTheme.typography.titleLarge)
        } else if (profileId != null) {
            Label("Пользователь #$profileId")
            if (query.subject != null) Caption("Услуга пользователя #${query.value}")
        } else SectionTabs(root, section, open) { load(it) }

        if (local) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { newTemplate = true },enabled = !connection.busy) { Text("Новый шаблон") }
                for (option in listOf("Все","Избранное","Открытые","Каталоги")) HubTab(mode == option,{
                    mode = option
                    folder = ""
                },{ Text(option) })
                TextButton(onClick = { descending = !descending }) { Text(if (descending) "Я → А" else "А → Я") }
            }
            if (mode == "Избранное" && data != null && data.favorites == null) Caption("Не удалось получить избранное")
            if (mode == "Каталоги" && folder.isNotEmpty()) TextButton(onClick = { folder = folder.substringBeforeLast('/',"") }) {
                Text("↑ $folder")
            }
        }
        if (section == ReadSection.JOBS && !data?.counts.isNullOrEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for ((status, count) in data.counts) {
                    HubTab(query.status == status, {
                        load(query.copy(status = if (query.status == status) "" else status, offset = 0))
                    }, { Text("${currentStatusNames[status] ?: status.statusTitle()} · $count") })
                }
            }
        }
        if (section == ReadSection.ANALYTICS) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                periods.forEach { (months, label) ->
                    HubTab(query.months == months, { load(query.copy(months = months)) }, { Text(label) })
                }
            }
        }
        if (section==ReadSection.ANALYTICS) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                HubTab(dashboard,{ charts=true; focus.clearFocus() },{ Text("Графики") })
                HubTab(!dashboard,{ charts=false },{ Text("Все показатели") })
                TextButton(onClick={ refreshReport=true; reload++ },enabled=!connection.busy) { Text("Обновить") }
            }
            if (dashboard) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (data?.analytics==null) {
                    Text(connection.error.ifBlank { "SHM не вернул отчет" },color=colors.error)
                    TextButton(onClick={ reload++ }) { Text("Повторить") }
                } else AnalyticsDashboard(data,current.position,open)
                return@Column
            }
        }
        PeopleKind.entries.find { it.endpoint == section.endpoint && it != PeopleKind.USER }?.let { kind ->
            TextButton(onClick = { newPerson = kind },enabled = !connection.busy) { Text(kind.title) }
        }
        if (section == ReadSection.JOBS) {
            TextButton(onClick = { newTask = true },enabled = !connection.busy) { Text(TaskAction.CREATE.title) }
        }
        ServerKind.entries.find { it.section == section }?.let { kind ->
            TextButton(onClick = { newServer = kind },enabled = !connection.busy) { Text(kind.createTitle) }
        }
        if (section == ReadSection.EVENTS || section == ReadSection.CATALOG && !query.archived) {
            val event = section == ReadSection.EVENTS
            TextButton(onClick = { newCatalog = if (event) CardKind.EVENT else CardKind.TARIFF },
                enabled = !connection.busy) { Text(if (event) "Создание события" else "Новая услуга") }
        }
        createRecordTitle(section)?.let { title ->
            TextButton(onClick = { creating = true }, enabled = !connection.busy) { Text(title) }
        }
        if (section == ReadSection.SERVICES && query.field != "parent") {
            TextButton(onClick = { ordering = true }, enabled = !connection.busy) { Text("Новая услуга пользователя") }
        }
        if (section == ReadSection.CATALOG) {
            Row {
                HubTab(!query.archived, { load(ReadQuery(section)) }, { Text("Услуги") })
                HubTab(query.archived, { load(ReadQuery(section, archived = true)) }, { Text("Удалена") })
            }
        }
        if (profileId == null || stack.isNotEmpty()) {
            if (section.filters.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    section.filters.forEach { (key, title) ->
                        HubTab(field == key, {
                            if (section.numeric(key) && term.any { !it.isDigit() }) current.changeTerm("")
                            field = key
                            search()
                        }, { Text(title) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    HubField(term, { input ->
                        val value = if (numeric) input.trim().removePrefix("#") else input
                        if (value.length <= 128 && (!numeric || value.isEmpty() || value.toLongOrNull() != null &&
                                value.all { it in '0'..'9' })) current.changeTerm(value)
                    }, modifier = Modifier.focusRequester(requester),
                        placeholder = { Text(section.filters[field] ?: "Фильтр...") },
                        leadingIcon = { IconButton(onClick = ::search) { Icon(Icons.Default.Search, "Искать") } },
                        trailingIcon = if (term.isEmpty()) null else {
                            { IconButton(onClick = { current.changeTerm(""); search() }) { Icon(Icons.Default.Close, "Очистить") } }
                        }, keyboardOptions = KeyboardOptions(
                            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                            imeAction = ImeAction.Search, autoCorrectEnabled = false
                        ), keyboardActions = KeyboardActions(onSearch = { search() }))
                }
                IconButton(onClick = {
                    if (part!=null && part in connection.downloads.options.parts && data?.savedAt!=null)
                        connection.downloads.refresh(setOf(part))
                    else load(query)
                }, enabled = !loading) { Icon(Icons.Default.Refresh, "Обновить") }
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!loading && data == null) {
            Caption(connection.error.ifBlank { "Не удалось получить данные" })
            TextButton(onClick = { reload++ }) { Text("Повторить") }
        }
        if (section == ReadSection.CLOUD) {
            TextButton(onClick = { open(libraryPage) }) { Text("Библиотека шаблонов") }
        }
        if (data != null) {
            if (data.statistics.isNotEmpty()) LogStatistics(data.statistics)
            data.savedAt?.let { Caption("На устройстве · "+savedTime(it)) }
            if (data.hint.isNotBlank()) Caption(data.hint)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (section.paged && section.endpoint in tableSchemas)
                    TableButton(connection,TableSource(section.endpoint,query.copy(offset=0)),open)
                val count = data.rows.size
                val range = if (section.paged && !section.fullList && count > 0) "${query.offset + 1}–${query.offset + count} из ${data.total}"
                    else "Показано: ${shown.size}"
                Caption(range)
                if (categories.size <= 1) Spacer(Modifier.weight(1f))
                if (categories.size > 1) {
                    TextButton(onClick = { choosing = true }, modifier = Modifier.weight(2f)) {
                        Text(categoryLabel(chosen), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
                if (section.paged && !section.fullList) {
                    IconButton(onClick = { load(query.copy(offset = query.offset - pageSize)) },
                        enabled = query.offset > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Предыдущая страница") }
                    IconButton(onClick = { load(query.copy(offset = query.offset + pageSize)) },
                        enabled = count > 0 && query.offset + count < data.total) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Следующая страница")
                    }
                } else if (section == ReadSection.MARKET && data.cursor.isNotEmpty()) {
                    TextButton(onClick = { load(query.copy(cursor = data.cursor), true) }) { Text("Далее") }
                }
            }
            if (choosing) ChoiceSheet("Фильтр", chosen, listOf("") + categories,
                ::categoryLabel, { choosing = false }) { selection ->
                if (statuses.isEmpty()) current.selectCategory(selection)
                else if (selection != query.status) load(query.copy(status = selection, offset = 0))
            }
            key(query, category, if (section.paged) "" else term) {
                Surface(shape = RoundedCornerShape(18.dp), color = colors.surface) {
                    LazyColumn(state = current.position) {
                        items(folders.size) { i -> Item("▸ " + folders[i].substringAfterLast('/'),"Каталог") { folder = folders[i] } }
                        if (shown.isEmpty() && folders.isEmpty()) item { Item("Нет данных") }
                        itemsIndexed(shown) { _, row ->
                            if (row.billing?.kind == CardKind.SERVICE || row.hasChildren) {
                                ServiceBranch(connection, row, current, emptyList()) { route ->
                                    focus.clearFocus()
                                    open(route)
                                }
                            } else if (local) {
                                Item((if (row.title in data.favorites.orEmpty()) "★ " else "") + row.title,
                                    joinInfo(row.note,row.tags.joinToString(", ")),if (row.title in connection.templateDrafts) "Черновик" else row.value) {
                                    focus.clearFocus()
                                    selected = row
                                }
                            } else Item(row.title, row.note, row.value.take(18), error = row.problem) {
                                focus.clearFocus()
                                when {
                                    row.groupId != null -> open("user-group:${row.groupId}")
                                    row.task != null -> open(row.task.route)
                                    row.server != null -> open(row.server.route)
                                    row.billing != null -> open(row.billing.route)
                                    row.record is ClientRecord.Promo && !row.record.redeemed && data.savedAt!=null -> {
                                        connection.readCard({ api ->
                                            api.uses(row.record.code).original
                                                ?: throw ConnectionIssue.Failure("Обновите список промокодов")
                                        }) { current.record=it }
                                    }
                                    row.record != null -> current.record = row.record
                                    else -> selected = row
                                }
                            }
                            HorizontalDivider(color = colors.surfaceVariant)
                        }
                    }
                }
            }
        }
    }
    if (ordering) {
        val owner = profileId ?: query.value.takeIf { query.field == "user_id" }?.toLongOrNull()?.takeIf { it > 0 }
        StartBillingAction(connection,owner,false,{ ordering = false }) { result ->
            ordering = false
            reload++
            result.service?.let { open(it.route) }
        }
    }
    fun changed(message: String) {
        creating = false
        current.record = null
        notice = message
        reload++
    }
    if (newTemplate) LiveEditor(connection,"",{ newTemplate = false }) {
        newTemplate = false
        changed("Создан шаблон · $it")
    }
    newPerson?.let { kind ->
        fun finish(message:String) {
            newPerson = null
            changed(message)
        }
        if (kind == PeopleKind.GROUP) GroupForm(connection,null,false,{ newPerson = null },::finish)
        else PeopleForm(connection,kind,profileId,null,false,{ newPerson = null },::finish)
    }
    if (newTask) TaskForm(connection,TaskAction.CREATE,null,profileId,{ newTask = false }) { message,_ ->
        newTask = false
        changed(message)
    }
    newServer?.let { kind ->
        ServerForm(connection,kind,null,ServerAction.CREATE,{ newServer = null }) { message,_ ->
            newServer = null
            changed(message)
        }
    }
    newCatalog?.let { kind ->
        LiveCatalogForm(connection,kind,null,CatalogAction.CREATE,{ newCatalog = null }) {
            newCatalog = null
            changed(it)
        }
    }
    if (creating) CreateRecord(connection,section,profileId,{ creating = false },::changed)
    if (notice.isNotBlank()) HubOverlay(section.title,{ notice = "" },bottom = true,secure = true) {
        androidx.compose.foundation.text.selection.SelectionContainer { Text(notice) }
        HubAction({ notice = "" },Modifier.fillMaxWidth()) { Text("Закрыть") }
    }
    current.record?.let { record ->
        ClientRecordScreen(connection, record, open, ::changed) { current.record = null }
    }
    selected?.let { row ->
        var viewing by remember(row) { mutableStateOf(false) }
        HubOverlay(row.title, { selected = null }, row.fields.size < 10 && row.source == null,secure = row.source != null) {
            when (val ref = row.source) {
                is SourceRef.Local -> {
                    LocalTemplateActions(connection,ref.id,data?.favorites,{ load(it,true) },::changed)
                    if (mode == "Открытые") TextButton(onClick = {
                        connection.openTemplates.remove(ref.id)
                        selected = null
                    }) { Text("Закрыть документ") }
                }
                is SourceRef.Cloud -> CloudTemplateActions(connection,row,ref,section,::changed)
                null -> Unit
            }
            if (row.source != null) {
                HubAction({ viewing = true }, Modifier.fillMaxWidth(), enabled = !connection.busy) {
                    Text("Посмотреть код")
                }
            }
            if (row.note.isNotBlank()) Caption(row.note)
            if (row.value.isNotBlank()) Text(row.value, style = MaterialTheme.typography.titleLarge)
            if (row.fields.isNotEmpty()) Group {
                row.fields.forEach { (label, text) -> Item(label, text) }
            }
            Group {
                row.links.filterNot { row.source is SourceRef.Local && it.first == "Версии" }.forEach { (label, target) ->
                    Item(label, icon = if (target.section.route in destinations) pageIcon(target.section.route) else null) {
                        load(target, nested = true)
                    }
                }
                row.userId?.takeIf { it > 0 }?.let { owner ->
                    Item("Пользователь #$owner", icon = pageIcon(usersPage)) {
                        selected = null
                        open("user:$owner")
                    }
                    Item("Платежи", icon = pageIcon(payPage)) {
                        selected = null
                        open("user:$owner>$payPage")
                    }
                }
            }
        }
        if (viewing && row.source != null) {
            SourceViewer(row.title, row.source, connection) { viewing = false }
        }
    }
}

internal fun ReadRow.matchesSearch(section: ReadSection, text: String): Boolean {
    val term = text.trim()
    if (section.paged || term.isEmpty()) return true
    if (title.contains(term, ignoreCase = true) || tags.any { it.contains(term,true) }) return true
    return section != ReadSection.TEMPLATES &&
        (note.contains(term, ignoreCase = true) || value.contains(term, ignoreCase = true))
}

internal class SectionLocation(val query: ReadQuery) {
    var record by mutableStateOf<ClientRecord?>(null)
    val expanded = mutableStateMapOf<Long, Boolean>()
    val category = mutableStateOf("")
    var position by mutableStateOf(LazyListState())
        private set
    var term by mutableStateOf(if (query.section.paged || query.section == ReadSection.TEMPLATES) query.value else "")
        private set

    fun selectCategory(value: String) {
        if (value != category.value) position = LazyListState()
        category.value = value
    }

    fun changeTerm(value: String) {
        if (term != value && !query.section.paged) position = LazyListState()
        term = value
    }
}

// История переходов не содержит исходников или загруженных списков.
internal class SectionNavigation(private val initial: ReadQuery) {
    val stack = mutableStateListOf<SectionLocation>()
    private val tabs = mutableMapOf<ReadSection, SectionLocation>()
    var current by mutableStateOf(SectionLocation(initial))
        private set

    fun open(target: ReadQuery, nested: Boolean) {
        if (target == current.query) return
        if (nested) stack += current
        else if (target.section != current.query.section) stack.clear()
        if (initial.section == ReadSection.TEMPLATES && !nested && target.section in cloudLibrary) {
            tabs[current.query.section] = current
            current = tabs[target.section] ?: SectionLocation(target)
        } else current = SectionLocation(target)
    }

    fun back(): Boolean {
        if (stack.isEmpty()) return false
        current = stack.removeAt(stack.lastIndex)
        return true
    }

    fun reset() {
        stack.clear()
        tabs.clear()
        current = SectionLocation(initial)
    }
}

package dev.pinkerton.shmhub

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast

@Composable
internal fun ProfileSwitch() {
    val cloud = demo.cloud
    var choose by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { choose = true }) {
        Icon(pageIcon(cloudPage), null, Modifier.size(19.dp))
        Spacer(Modifier.width(6.dp))
        Text("@${cloud.user}")
        Icon(Icons.Default.ArrowDropDown, "Сменить демоаккаунт")
    }
    if (choose) ChoiceSheet("Демоаккаунт", cloud.user, cloud.accounts.keys.toList(),
        { "@$it · ${cloud.accounts.getValue(it).email}" }, { choose = false }) {
        demo.cloud = cloud.select(it)
    }
}

@Composable
fun Library(open: Open, searchRequested: Boolean, onFocused: () -> Unit) {
    val cloud = demo.cloud
    val local = cloud.local
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var folder by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf("Название") }
    var modal by rememberSaveable { mutableStateOf("") }
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(searchRequested) {
        if (searchRequested) {
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
    val shared = cloud.entries.values.filter { cloud.user in it.recipients }
    val market = cloud.entries.values.filter { it.public }
    val sources = listOf("Локальные", "Доступные мне", "Маркетплейс")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        ProfileSwitch()
        HubAction(onClick = { modal = "new" }) { Text("Создать шаблон") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
        sources.forEachIndexed { index, title ->
            val count = listOf(local.templates.size, shared.size, market.size)[index]
            HubTab(tab == index, {
                tab = index; folder = ""; query = ""; favorites = false
            }, { Text(if (index == 0 || cloud.connected) "$title · $count" else title) })
        }
    }
    if (tab > 0 && !cloud.connected) {
        Group { Item("Войти", cloudPage) { open(cloudPage) } }
        return
    }
    HubField(query, { query = it }, Modifier.focusRequester(requester),
        placeholder = { Text("Поиск по названию, тегам...") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (query.isBlank()) null else {
            { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Очистить") } }
        })
    val roots = if (tab == 0) local.templates.keys.toList() else
        (if (tab == 1) shared else market).map { if (tab == 2) it.marketPath else it.path }
    val dirs = roots.flatMap { path ->
        val parts = path.split('/')
        (1 until parts.size).map { parts.take(it).joinToString("/") }
    }.distinct().sorted()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (tab == 0) IconButton(onClick = { favorites = !favorites; folder = "" }) {
            Icon(Icons.Default.Star, "Избранные", tint = if (favorites) colors.primary else colors.onSurfaceVariant)
        }
        TextButton(onClick = { modal = "dirs" }, modifier = Modifier.weight(1f)) {
            Text(if (favorites) "Избранные" else folder.ifBlank { "Каталоги" })
            Icon(Icons.Default.ArrowDropDown, null)
        }
        IconButton(onClick = { modal = "sort" }) { Icon(pageIcon("Настройки/Конфигурация"), "Сортировка") }
    }
    val term = query.trim()
    fun shown(path: String, meta: TemplateMeta) =
        (folder.isBlank() || path.startsWith("$folder/")) &&
        (listOf(path, meta.description) + meta.tags).any { it.contains(term, true) }
    val docs = local.templates.keys.filter { path ->
        (!favorites || path in local.favorites) && shown(path, local.doc(path).meta)
    }.let { paths ->
        if (order == "Название") paths.sorted() else if (order == "Популярные")
            paths.sortedByDescending { cloud.entries[local.links[it]?.id]?.downloads ?: 0 } else paths.reversed()
    }
    val entries = (if (tab == 1) shared else market).filter { shown(if (tab == 2) it.marketPath else it.path, TemplateMeta(it.description, it.tags)) }.let {
        when (order) {
            "Название" -> it.sortedBy { entry -> entry.path }
            "Популярные" -> it.sortedByDescending { entry -> entry.downloads }
            else -> it.sortedByDescending { entry -> entry.updated }
        }
    }
    if (tab == 0 && folder.isEmpty() && term.isBlank() && !favorites && dirs.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            dirs.filterNot { '/' in it }.forEach { dir ->
                TextButton(onClick = { folder = dir }) { Text("$dir/") }
            }
        }
    }
    Group {
        if (tab == 0) {
            if (docs.isEmpty()) Item("Нет данных")
            docs.forEach { path ->
                val link = local.links[path]
                val info = listOfNotNull(
                    if (path in local.drafts) "Черновик" else null,
                    link?.let { "v${it.version}" },
                    if (cloud.changed(path)) "Доступна новая версия" else null,
                    local.metadata[path]?.description?.takeIf { it.isNotBlank() } ?: local.syntax[path] ?: defaultSyntax
                ).joinToString(" · ")
                Item(path, info, icon = if (path in local.favorites) Icons.Default.Star else pageIcon(libraryPage)) {
                    open("local:$path")
                }
            }
        } else {
            if (entries.isEmpty()) Item("Нет данных")
            entries.forEach { entry ->
                val right = when {
                    tab == 1 -> entry.recipients[cloud.user]?.title.orEmpty()
                    entry.owner == cloud.user -> "Мой шаблон"
                    entry.price == 0 -> "Бесплатно"
                    cloud.user in entry.buyers -> "Куплено"
                    else -> entry.price.rubles()
                }
                Item(if (tab == 2) entry.marketPath else entry.path, "@${entry.owner} · v${entry.latest.version}\n${entry.description}", right) {
                    open("published:${entry.id}")
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    TextButton(onClick = { open(cloudPage) }) { Text("SHM Cloud") }
    when (modal) {
        "new" -> TemplateForm("", { modal = "" }) { name ->
            modal = ""; tab = 0; favorites = false; folder = ""; query = ""
            open("local:$name")
        }
        "dirs" -> ChoiceSheet("Каталоги", folder, listOf("") + dirs, { it.ifBlank { "Корень" } },
            { modal = "" }) { folder = it; favorites = false }
        "sort" -> ChoiceSheet("Сортировка", order, listOf("Название", "Популярные", "Недавно обновлены"),
            { it }, { modal = "" }) { order = it }
    }
}

@Composable
internal fun SourceBlock(doc: Document) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        color = androidx.compose.ui.graphics.Color(0xFF101A2D)) {
        Text(highlight(doc.text, doc.language),
            Modifier.horizontalScroll(rememberScrollState()).padding(14.dp),
            color = androidx.compose.ui.graphics.Color(0xFFE6EDF8), fontFamily = FontFamily.Monospace,
            fontSize = 13.sp, lineHeight = 20.sp)
    }
}

@Composable
internal fun Download(path: String, doc: Document) {
    val context = LocalContext.current
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val result = runCatching {
                requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(doc.text.toByteArray()) }
            }
            Toast.makeText(context, if (result.isSuccess) "Файл сохранен" else "Ошибка сохранения", Toast.LENGTH_SHORT).show()
        }
    }
    TextButton(onClick = { create.launch(path.substringAfterLast('/') + ".tt") }) {
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp))
        Text("Скачать")
    }
}

@Composable
fun LocalDocument(path: String, open: Open) {
    val cloud = demo.cloud
    val dir = cloud.local
    if (path !in dir.templates) {
        Item("Шаблон не найден", "К списку шаблонов") { open(libraryPage) }
        return
    }
    val doc = dir.doc(path)
    val favorite = path in dir.favorites
    val link = dir.links[path]
    val publication = link?.let { cloud.readable(it.id) }
    var modal by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf(true) }
    val close = { modal = "" }
    val canShare = cloud.connected && (link == null || publication?.owner == cloud.user)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { open(libraryPage) }) { Text("К списку шаблонов") }
        if (publication != null) TextButton(onClick = { modal = "versions" }) {
            Icon(pageIcon("Задачи/Архив задач"), null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp)); Text("Версии")
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOfNotNull("Локальный", if (publication?.public == true) "Публичный" else null,
            if (publication != null) "Сохранён в Cloud" else null).forEach { label ->
            Surface(color = colors.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                Text(label, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), color = colors.primary, fontSize = 12.sp)
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(path, Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        IconButton(onClick = {
            demo.directory = dir.copy(favorites = if (favorite) dir.favorites - path else dir.favorites + path)
        }) {
            Icon(Icons.Default.Star, if (favorite) "Убрать из избранного" else "Добавить в избранное",
                tint = if (favorite) colors.primary else colors.onSurfaceVariant.copy(alpha = .5f))
        }
    }
    TextButton(onClick = { modal = "settings" }) {
        Text(doc.meta.description.ifBlank { "Описание отсутствует." })
        Icon(Icons.Default.Edit, "Редактировать описание", Modifier.padding(start = 8.dp).size(16.dp))
    }
    if (doc.meta.tags.isNotEmpty()) Caption(doc.meta.tags.joinToString("  ") { "#$it" })
    if (publication != null) {
        val rating = if (publication.ratings.isEmpty()) "Пока нет оценок" else "Рейтинг · %.1f".format(publication.ratings.values.average())
        Caption("$rating   ·   Скачиваний: ${publication.downloads}   ·   v${link.version}")
    }
    if (path in dir.drafts) Caption("Есть несохраненный черновик")
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubAction({ modal = "settings" }, Modifier.weight(1f), secondary = true) {
            Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp)); Text("Настройки")
        }
        if (canShare) HubAction({ modal = if (link == null) "saveShare" else "share" },
            Modifier.weight(1f), secondary = true) {
            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp)); Text("Поделиться")
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Download(path, doc)
        TextButton(onClick = { modal = "rename" }) { Text("Переименовать") }
        TextButton(onClick = { code = !code }) { Text(if (code) "Скрыть код" else "Посмотреть код") }
    }
    if (code) SourceBlock(doc)
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubAction(onClick = { modal = "editor" }, modifier = Modifier.weight(1f), secondary = true) { Text("Редактировать код") }
        HubAction(onClick = { modal = "run" }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp)); Text("Выполнить")
        }
    }
    Label("SHM Cloud")
    Group {
        if (!cloud.connected) Item("Войти") { open(cloudPage) }
        else {
            if (publication != null) {
                val status = when {
                    cloud.changed(path) -> "Доступна новая версия · v${publication.latest.version}"
                    doc != publication.latest.doc -> "Локальные изменения"
                    else -> "v${link.version}"
                }
                Item("Версии и изменения", status, icon = pageIcon("Задачи/Архив задач")) { modal = "versions" }
                if (publication.owner == cloud.user) {
                    Item("Доступ", if (publication.public) publication.marketPath
                        else "Получателей: ${publication.recipients.size}") { modal = "share" }
                }
                Item("Настройки обновлений", if (link.tracking) "Включено" else "Выключено") { modal = "tracking" }
            } else if (link != null) Item("Облачный шаблон недоступен")
            Item("Сохранить версию в облако", "@${cloud.user} · демо", icon = pageIcon(cloudPage)) { modal = "save" }
        }
    }

    Label("Шаблон")
    Group {
        Item("Редактировать форму", "Параметров: ${doc.meta.fields.size}") { modal = "fields" }
        Item("Клонировать") { modal = "clone" }
        Item("Удалить шаблон", "Только локальная копия") { modal = "delete" }
    }
    when (modal) {
        "editor" -> TemplateForm(path, close) { close() }
        "settings" -> SettingsForm(path, close)
        "run" -> ExecuteForm(path, close)
        "fields" -> FieldsForm(path, close)
        "save", "saveShare" -> SaveVersion(path, close) {
            modal = if (modal == "saveShare") "share" else ""
        }
        "share" -> publication?.let { Share(it, close) }
        "tracking" -> link?.let {
            Form("Настройки обновлений", if (it.tracking) "Выключить" else "Включить", close, {
                demo.directory = dir.copy(links = dir.links + (path to it.copy(tracking = !it.tracking)))
                close()
            }, bottom = true) { Text("Получать информацию об обновлениях") }
        }
        "versions" -> publication?.let { Versions(it, path, open, close) }
        "rename", "clone" -> {
            val clone = modal == "clone"
            var target by rememberSaveable { mutableStateOf(if (clone) path + "_copy" else path) }
            Form(if (clone) "Клонировать" else "Переименовать", "Сохранить", close, {
                demo.directory = dir.moveLocal(path, target.trim(), clone)
                close()
                open("local:${target.trim()}")
            }, bottom = true) { Field("Каталог/имя", target, false) { target = it } }
        }
        "delete" -> {
            var word by rememberSaveable { mutableStateOf("") }
            Form("Удалить шаблон", "Удалить", close, {
                require(word == "delete") { "Введите delete" }
                demo.directory = dir.removeLocal(path)
                close(); open(libraryPage)
            }, bottom = true) {
                Text("Для удаления $path введите delete")
                Field("Подтверждение", word, false) { word = it }
            }
        }
    }
}

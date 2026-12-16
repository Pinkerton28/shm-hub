package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SaveVersion(path: String, close: () -> Unit, done: () -> Unit) {
    val cloud = demo.cloud
    val link = cloud.local.links[path]
    val entry = link?.let { cloud.readable(it.id) }
    val doc = cloud.local.doc(path)
    val canWrite = entry?.canEdit(cloud.user) == true
    var copy by rememberSaveable { mutableStateOf(link != null && !canWrite) }
    var number by rememberSaveable(copy) { mutableStateOf(if (copy || entry == null) "1.0.0" else bump(entry.latest.version)) }
    var note by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf(doc.meta.description) }
    var show by rememberSaveable { mutableStateOf(false) }
    Form("Сохранить версию в облако", "Сохранить", close, {
        val updated = cloud.withLocal(cloud.local.write(path, doc.copy(meta = doc.meta.copy(description = description.trim()))))
        demo.cloud = updated.publishVersion(path, number.trim(), note, copy)
        done()
    }) {
        Text(path)
        Caption("Демо · в версию войдут сохраненный код, настройки и форма.")
        if (path in cloud.local.drafts) Caption("Несохраненный черновик не войдет в версию.")
        if (entry != null && entry.owner != cloud.user && canWrite) {
            Pick("Куда сохранить версию", copy, listOf(false, true),
                { if (it) "В новый собственный шаблон" else "В общий шаблон" }) { copy = it }
        }
        if (copy) Caption("Новая копия будет в личном облаке. Связь с прежним источником заменится.")
        if (entry != null && !copy) {
            Caption("Текущая версия · ${entry.latest.version}")
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("Основная", "Дополнительная", "Исправление").forEachIndexed { index, label ->
                    TextButton(onClick = { number = bump(entry.latest.version, index) }) { Text(label) }
                }
            }
        }
        Field("Версия *", number, false) { number = it }
        Field("Описание", description, false) { description = it }
        Field("Описание изменений", note, false) { note = it }
        if (entry != null && !copy && doc != entry.latest.doc) {
            Text("Изменения кода")
            Changes(entry.latest.doc, doc)
        }
        Flag("Показать содержимое версии", show) { show = it }
        if (show) {
            SourceBlock(doc)
            Caption(doc.meta.settings)
            Caption("Публичный (allow_public) · ${if (doc.meta.allowPublic) "Да" else "Нет"}")
            doc.meta.fields.forEach { Caption("${it.key} · ${it.initial}") }
        }
    }
}

@Composable
fun Share(entry: Publication, close: () -> Unit) {
    val cloud = demo.cloud
    var public by rememberSaveable { mutableStateOf(entry.public) }
    var marketPath by rememberSaveable { mutableStateOf(entry.marketPath) }
    var grants by remember { mutableStateOf(entry.recipients) }
    val others = cloud.accounts.keys.filter { it != cloud.user }
    var recipient by rememberSaveable { mutableStateOf(others.first()) }
    var access by rememberSaveable { mutableStateOf(Access.READ) }
    var description by rememberSaveable { mutableStateOf(entry.description) }
    var tags by rememberSaveable { mutableStateOf(entry.tags.joinToString(", ")) }
    var confirm by remember { mutableStateOf(false) }
    var recipientForm by remember { mutableStateOf(false) }
    if (confirm) {
        Form("Снять с публикации", "Снять с публикации", { confirm = false }, {
            demo.cloud = cloud.unpublish(entry.id)
            close()
        }, bottom = true) {
            Text("«${entry.marketPath}» исчезнет из Маркетплейса. Выборочный доступ сохранится.")
        }
        return
    }
    if (recipientForm) {
        Form("Получатель", "Сохранить", { recipientForm = false }, {
            grants = grants + (recipient to access)
            recipientForm = false
        }, bottom = true) {
            Pick("Логин или email", recipient, others, { "@$it · ${cloud.accounts.getValue(it).email}" }) {
                recipient = it
                access = grants[it] ?: Access.READ
            }
            Pick("Права доступа", access, Access.entries, { it.title }) { access = it }
        }
        return
    }
    Form("Поделиться · ${entry.path}", "Сохранить доступ", close, {
        demo.cloud = cloud.share(entry.id, public, grants, description.trim(), splitValues(tags), marketPath.trim())
        close()
    }) {
        Caption("Демо · v${entry.latest.version} · @${entry.owner}")
        Field("Путь в Marketplace", marketPath, false) { marketPath = it }
        Caption("Путь в облаке останется прежним: ${entry.path}")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HubTab(public, { public = true }, { Text("Всем") })
            HubTab(!public, { public = false }, { Text("Выборочно") })
        }
        Field("Описание *", description, false) { description = it }
        Field("Теги", tags, false) { tags = it }
        Text("Выборочный доступ", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        grants.forEach { (login, permission) ->
            Group {
                Item("@$login", permission.title) { recipient = login; access = permission; recipientForm = true }
                TextButton(onClick = { grants = grants - login }) { Text("Отозвать доступ", color = colors.error) }
            }
        }
        TextButton(onClick = {
            recipient = others.firstOrNull { it !in grants } ?: others.first()
            access = grants[recipient] ?: Access.READ
            recipientForm = true
        }) { Text("Добавить получателя") }
        Caption(if (public) "Все демоаккаунты смогут читать все версии, даже после удаления из списка получателей."
            else "Доступ ко всем версиям останется только у выбранных получателей.")
        if (entry.public) TextButton(onClick = { confirm = true }) {
            Text("Снять с публикации", color = colors.error)
        }
    }
}


fun splitValues(text: String) = text.split(',').map(String::trim).filter(String::isNotBlank).distinct()

data class Difference(val mark: String, val line: String)

// Ограничиваем память при сравнении больших документов.
fun compareLines(before: String, after: String): List<Difference> {
    if (before == after) return emptyList()
    val a = before.lines()
    val b = after.lines()
    if (a.size.toLong() * b.size > 200_000 || a.size + b.size > 3000) {
        return a.map { Difference("-", it) } + b.map { Difference("+", it) }
    }
    val length = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
        length[i][j] = if (a[i] == b[j]) length[i + 1][j + 1] + 1 else maxOf(length[i + 1][j], length[i][j + 1])
    }
    var i = 0
    var j = 0
    return buildList {
        while (i < a.size || j < b.size) {
            when {
                i < a.size && j < b.size && a[i] == b[j] -> {
                    add(Difference(" ", a[i++])); j++
                }
                j == b.size || i < a.size && length[i + 1][j] >= length[i][j + 1] -> add(Difference("-", a[i++]))
                else -> add(Difference("+", b[j++]))
            }
        }
    }
}

@Composable
internal fun Changes(a: Document, b: Document) {
    val diff = remember(a, b) { compareLines(a.text, b.text) }
    if (diff.isEmpty()) Caption("Код совпадает")
    if (a.meta != b.meta) Caption("Отличаются настройки, описание или форма")
    if (a.language != b.language) Caption("Подсветка · ${a.language} → ${b.language}")
    if (diff.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().background(Color(0xFF101A2D))
            .horizontalScroll(rememberScrollState()).padding(12.dp)) {
            diff.forEach { d ->
                Text("${d.mark} ${d.line}", fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    color = when (d.mark) {
                        "-" -> Color(0xFFFFA897)
                        "+" -> Color(0xFF72E7B5)
                        else -> Color(0xFFC6D1E6)
                    })
            }
        }
    }
}

@Composable
fun Versions(entry: Publication, localPath: String?, open: Open, close: () -> Unit) {
    val cloud = demo.cloud
    val list = entry.history.map { it.version }
    var selected by rememberSaveable(entry.id) { mutableStateOf(list.first()) }
    val version = entry.version(selected)
    val choices = list + if (localPath != null) listOf("Локальный") else emptyList()
    var other by rememberSaveable { mutableStateOf(choices.firstOrNull { it != selected } ?: selected) }
    var diff by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf("") }
    val owner = entry.owner == cloud.user
    when (confirm) {
        "import" -> ImportVersion(entry, version, localPath, { confirm = "" }) { target ->
            close()
            if (target != localPath) open("local:$target")
        }
        "delete", "all" -> Form(if (confirm == "all") "Удалить из облака" else "Удалить версию",
            "Удалить", { confirm = "" }, {
                demo.cloud = cloud.deleteVersion(entry.id, selected.takeUnless { confirm == "all" })
                close()
            }, bottom = true) {
            Text(if (confirm == "all" || list.size == 1) "Все версии и доступы будут удалены. Локальные копии сохранятся."
                else "Удалить v$selected из облака?")
        }
        else -> HubOverlay("Версии и изменения", close, false) {
            Text(entry.path)
            Caption("Автор · @${entry.owner}")
            Pick("Версия", selected, list, { "v$it" }) {
                selected = it
                if (other == it) other = choices.firstOrNull { name -> name != it } ?: it
            }
            Text(version.note.ifBlank { "Без описания изменений" })
            Caption("@${version.author} · ${version.doc.language}")
            if (choices.size > 1) {
                Pick("Сравнить с", other, choices.filterNot { it == selected }, { it }) { other = it }
                Flag("Показать diff", diff) { diff = it }
            }
            if (diff && other != selected) {
                val reference = if (other == "Локальный") cloud.local.doc(requireNotNull(localPath))
                    else entry.version(other).doc
                Caption("$other → $selected")
                Changes(reference, version.doc)
            } else SourceBlock(version.doc)
            HubAction(onClick = { confirm = "import" }, modifier = Modifier.fillMaxWidth()) {
                Text(if (localPath == null) "Импортировать" else "Восстановить")
            }
            Download(entry.path, version.doc)
            if (owner) {
                TextButton(onClick = { confirm = "delete" }) { Text("Удалить версию", color = colors.error) }
                TextButton(onClick = { confirm = "all" }) { Text("Удалить из облака", color = colors.error) }
            }
        }
    }
}

@Composable
private fun ImportVersion(
    entry: Publication, revision: Revision, path: String?, close: () -> Unit, done: (String) -> Unit
) {
    var target by rememberSaveable { mutableStateOf(path ?: entry.path) }
    var overwrite by rememberSaveable(target) { mutableStateOf(false) }
    val exists = target.trim() in demo.directory.templates
    Form(if (path == null) "Импортировать версию?" else "Восстановить версию?",
        if (path == null) "Импортировать" else "Восстановить", close, {
            demo.cloud = demo.cloud.importVersion(entry.id, revision.version, target.trim(), overwrite)
            done(target.trim())
        }) {
        Text("${entry.path} · v${revision.version}")
        Field("Каталог/имя", target, false) { target = it }
        Caption("Будут перенесены код, настройки и параметры формы.")
        if (revision.doc.meta.allowPublic) Text("Включен публичный запуск (allow_public)", color = colors.error)
        if (exists) {
            Flag("Заменить локальный шаблон и его черновик", overwrite) { overwrite = it }
            Changes(demo.directory.doc(target.trim()), revision.doc)
        }
    }
}

@Composable
fun RemoteDocument(id: Int, open: Open) {
    val cloud = demo.cloud
    val entry = cloud.entries[id]
    if (entry == null || !cloud.connected || !entry.public && !entry.canRead(cloud.user)) {
        Item("Шаблон недоступен", "К списку шаблонов") { open(libraryPage) }
        return
    }
    var modal by rememberSaveable { mutableStateOf("") }
    val close = { modal = "" }
    Text(if (entry.public) entry.marketPath else entry.path, fontSize = 21.sp)
    Caption("@${entry.owner} · v${entry.latest.version} · Скачиваний: ${entry.downloads}")
    Text(entry.description, Modifier.padding(vertical = 14.dp))
    if (entry.tags.isNotEmpty()) Caption(entry.tags.joinToString("  ") { "#$it" })
    if (entry.canRead(cloud.user)) {
        SourceBlock(entry.latest.doc)
        HubAction({ modal = "import" }, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text("Импортировать") }
        TextButton(onClick = { modal = "versions" }) { Text("Версии") }
    } else {
        Text("Шаблон скрыт до покупки")
        HubAction({ modal = "buy" }) { Text("Купить · ${entry.price.rubles()}") }
    }
    if (entry.owner == cloud.user) TextButton(onClick = { modal = "share" }) { Text("Поделиться") }
    if (entry.public && entry.canRead(cloud.user) && entry.owner != cloud.user) {
        Label("Оценка шаблона")
        Row {
            (1..5).forEach { stars ->
                IconButton(onClick = { demo.cloud = cloud.rate(entry.id, stars) }) {
                    Icon(Icons.Default.Star, "Оценить на $stars", tint =
                        if (stars <= (entry.ratings[cloud.user] ?: 0)) colors.primary else colors.onSurfaceVariant)
                }
            }
        }
    }
    if (entry.ratings.isNotEmpty()) Caption("Рейтинг · %.1f".format(entry.ratings.values.average()))
    when (modal) {
        "import" -> ImportVersion(entry, entry.latest, null, close) { target -> close(); open("local:$target") }
        "versions" -> Versions(entry, null, open, close)
        "share" -> Share(entry, close)
        "buy" -> Form("Купить шаблон", "Купить", close, {
            demo.cloud = cloud.buy(entry.id); close()
        }, bottom = true) { Text("С демобаланса спишется ${entry.price.rubles()}") }
    }
}

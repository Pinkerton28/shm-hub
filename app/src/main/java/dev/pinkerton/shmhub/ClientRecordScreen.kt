package dev.pinkerton.shmhub

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ClientRecordScreen(connection: ShmConnection, record: ClientRecord, open: Open,
                                changed: (String) -> Unit = {}, close: () -> Unit) {
    val title = when (record) {
        is ApiLog -> "Запись лога"
        is ProfileAccount -> "Аккаунт"
        is PersonalRecord -> "Персональные данные"
        is ClientRecord.Bonus -> "Просмотр бонуса"
        is ClientRecord.Storage -> "Хранилище"
        is ClientRecord.Promo -> "Промокод #${record.code}"
    }
    key(record) {
        HubOverlay(title, close, bottom = false, secure = true) {
            when (record) {
                is ApiLog -> LogDetails(record, open)
                is ProfileAccount -> {
                    AccountDetails(record, open)
                    PeopleActions(connection,record,changed)
                }
                is PersonalRecord -> {
                    PersonalDetails(record, open)
                    PeopleActions(connection,record,changed)
                }
                is ClientRecord.Bonus -> BonusDetails(record, open)
                is ClientRecord.Storage -> StorageDetails(record, connection, open, changed)
                is ClientRecord.Promo -> {
                    PromoDetails(record, connection, open)
                    if (!record.redeemed && record.owner != null) RecordActions(connection,record,null,changed)
                }
            }
        }
    }
}

@Composable
private fun RecordHeader(label: String, text: String, negative: Boolean = false) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surfaceVariant) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Caption(label)
            Text(text, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold,
                color = if (negative) colors.error else colors.onSurface)
        }
    }
}

@Composable
internal fun OwnerRow(title: String, id: Long?, open: Open) {
    if (id == null) FieldRow(title, "Нет")
    else Item(title, value = "#$id", icon = pageIcon(usersPage)) { open("user:$id") }
}

@Composable
internal fun DocumentRow(title: String, label: String, text: String?, syntax: String = "JSON") {
    var viewing by remember { mutableStateOf(false) }
    if (text.isNullOrBlank()) {
        FieldRow(label, "Нет данных")
        return
    }
    Item(label, if (text.length <= 160) text else text.take(157) + "…") { viewing = true }
    if (viewing) ReadOnlyCode(title, label, remember(text) { text.lines() }, syntax, { viewing = false })
}

@Composable
private fun BonusDetails(item: ClientRecord.Bonus, open: Open) {
    RecordHeader("Сумма", item.amount.ifBlank { "Нет данных" }, item.amount.startsWith("-"))
    Group {
        FieldRow("ID", item.id)
        OwnerRow("Пользователь", item.owner, open)
        FieldRow("Дата", item.date)
        if (item.from != null) OwnerRow("От пользователя", item.from, open)
    }
    Group {
        if (item.comment.isBlank()) FieldRow("Комментарий", "Нет")
        else DocumentRow("Просмотр бонуса", "Комментарий", item.comment, if (item.json) "JSON" else "Текст")
    }
    RelatedRecords(item.owner, open)
}

@Composable
private fun RelatedRecords(owner: Long?, open: Open) {
    if (owner != null) Group {
        for (page in listOf(accountsPage, servicesPage, payPage)) {
            Item(page.substringAfterLast('/'), icon = pageIcon(page)) { open("user:$owner>$page") }
        }
    }
}

@Composable
private fun StorageDetails(item: ClientRecord.Storage, connection: ShmConnection, open: Open, changed: (String) -> Unit) {
    RecordHeader("Название", item.name)
    Group {
        OwnerRow("Пользователь", item.owner, open)
        FieldRow("Создано", item.created)
        FieldRow("Тип данных", if (item.json) "JSON" else "Текст")
        if (item.service != null && item.owner != null) {
            Item("Услуга пользователя", value = "#${item.service}") {
                open(BillingTarget(CardKind.SERVICE, item.service, item.owner).route)
            }
        }
    }
    if (item.owner == null) Text("SHM не указал владельца записи", color = colors.error)
    else CardData(connection, item.owner, 0, fetch = { it.storage(item) }) { file ->
        StorageFile(item, file)
        RecordActions(connection,item,file,changed)
    }
    Group { DocumentRow(item.name, "Settings", item.settings) }
    RelatedRecords(item.owner, open)
}

@Composable
private fun StorageFile(item: ClientRecord.Storage, file: StorageContent) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var viewing by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null && uri.scheme == "content") {
            saving = true
            scope.launch {
                message = withContext(Dispatchers.IO) {
                    runCatching {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(file.bytes) }
                        "Файл скачан"
                    }.getOrDefault("Ошибка скачивания")
                }
                saving = false
            }
        }
    }
    Group {
        when {
            file.bytes.isEmpty() -> Item("Данные", "Пустой файл")
            else -> Item("Данные", "${file.language} · ${file.bytes.size} байт") { viewing = true }
        }
        if (!file.singlePage) Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { page-- }, enabled = page > 0) { Text("Назад") }
            Caption("Часть ${page + 1} из ${file.pageCount}")
            TextButton(onClick = { page++ }, enabled = page + 1 < file.pageCount) { Text("Далее") }
        }
        if (file.invalidJson) Item("Некорректный JSON", "Данные открываются как текст")
    }
    HubAction(onClick = {
        val safeName = item.name.replace(Regex("""[/\\:*?"<>|]"""), "_")
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (file.json) "application/json" else "text/plain"
            putExtra(Intent.EXTRA_TITLE, "$safeName.${file.fileType}")
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        try {
            picker.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            message = "Не удалось открыть выбор файла"
        }
    }, modifier = Modifier.fillMaxWidth(), secondary = true, enabled = !saving) { Text("Скачать") }
    if (message.isNotEmpty()) Caption(message)
    if (viewing) ReadOnlyCode(item.name, if (file.singlePage) "Данные" else "Часть ${page + 1} из ${file.pageCount}",
        remember(file, page) { file.preview(page) }, file.language, { viewing = false })
}

@Composable
private fun PromoDetails(item: ClientRecord.Promo, connection: ShmConnection, open: Open) {
    var viewing by remember { mutableStateOf(false) }
    Group {
        FieldRow("Тип", if (item.reusable) "Многоразовый" else "Одноразовый")
        if (!item.reusable || !item.redeemed) PromoOrigin(item, open)
        if (item.redeemed) {
            OwnerRow("Кем использован", item.usedBy, open)
            FieldRow("Дата использования", item.used)
        } else FieldRow("Использован", "Нет")
    }
    if (item.reusable) {
        CardData(connection, item.owner ?: 0L, 0, fetch = { it.uses(item.code) }) { history ->
            if (item.redeemed) Group {
                // У записи применения user_id и количество относятся к моменту активации.
                if (history.original != null) PromoOrigin(history.original, open)
                else Item("Исходный промокод не найден")
            }
            PromoUses(history.uses, open)
        }
    }
    Group {
        if (item.template.isBlank()) FieldRow("Шаблон", "Нет")
        else Item("Шаблон", item.template, icon = pageIcon(libraryPage)) { viewing = true }
        DocumentRow("Промокод", "Настройки", item.settings)
    }
    RelatedRecords(item.owner, open)
    if (viewing) SourceViewer(item.template, SourceRef.Local(item.template), connection) { viewing = false }
}

@Composable
private fun PromoOrigin(item: ClientRecord.Promo, open: Open) {
    OwnerRow("Создатель", item.owner, open)
    FieldRow("Статус", if (item.enabled) "Активен" else "Неактивен")
    if (item.reusable) Item("Кол-во исп.", "Осталось", item.remaining?.toString() ?: "Без ограничения")
    FieldRow("Создан", item.created)
    FieldRow("Срок действия", joinInfo(item.expire.ifBlank { "Без ограничения" },
        if (item.expired) "Срок истек" else ""))
}

@Composable
private fun PromoUses(uses: List<PromoUse>, open: Open) {
    var expanded by remember { mutableStateOf(false) }
    Group {
        Item("История использования", value = uses.size.toString()) { expanded = !expanded }
        if (expanded) {
            if (uses.isEmpty()) Item("Нет данных")
            var limit by remember { mutableIntStateOf(25) }
            uses.take(limit).forEach { entry ->
                if (entry.user == null) Item("Дата использования", entry.date)
                else Item("Пользователь #${entry.user}", entry.date) { open("user:${entry.user}") }
            }
            if (limit < uses.size) TextButton(onClick = { limit += 25 }) { Text("Показать еще") }
        }
    }
}

@Composable
private fun AccountDetails(item: ProfileAccount, open: Open) {
    RecordHeader(item.identifier, item.login.ifBlank { "Нет данных" })
    Group {
        OwnerRow("Пользователь", item.owner, open)
        FieldRow("Тип", item.typeName)
        FieldRow("Основной", if (item.primary) "Да" else "Нет")
        item.verified?.let { FieldRow("Верифицирован", it) }
        if (item.group != null) {
            Item("Группа", value = "#${item.group}") { open("user-group:${item.group}") }
        } else if (item.type in setOf("login","email","phone","token")) {
            FieldRow("Группа", if (item.settings == null) "Нет данных" else "Не задана")
        }
        if (item.type == "token" || item.expires.startsWith("Действителен") || item.expires.startsWith("Истёк")) {
            FieldRow("Срок действия", item.expires)
        }
    }
    if (item.ips.isNotEmpty() || item.type in setOf("login","email","token")) {
        Group {
            Item("Разрешённые IP", item.ips.joinToString("\n").ifBlank {
                if (item.settings == null) "Нет данных" else "Без ограничений"
            })
        }
    }
    Group { DocumentRow("Аккаунт", "Settings", item.settings) }
    RelatedRecords(item.owner, open)
}

@Composable
private fun PersonalDetails(item: PersonalRecord, open: Open) {
    Group {
        FieldRow("ID", item.id)
        OwnerRow("Пользователь", item.owner, open)
        FieldRow("Дата создания", item.created)
    }
    if (item.fields.isNotEmpty()) Group {
        for ((key,value) in item.fields) {
            if (value.length > 32) Item(key, value) else FieldRow(key, value)
        }
    }
    Group { DocumentRow("Персональные данные", "Данные", item.document, item.syntax) }
    RelatedRecords(item.owner, open)
}

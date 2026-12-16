package dev.pinkerton.shmhub

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ServerScreen(connection: ShmConnection, target: ServerTarget, revision: Int, open: Open) {
    var viewer by remember(target, revision) { mutableStateOf("") }
    var saved by remember(target) { mutableIntStateOf(0) }
    var removed by remember(target) { mutableStateOf(false) }
    var notice by remember(target) { mutableStateOf("") }
    if (removed) {
        Column(Modifier.padding(16.dp)) {
            Text(notice)
            TextButton(onClick = { open(target.kind.section.route) }) { Text(target.kind.section.title) }
        }
        return
    }
    CardData(connection, target.id, revision, saved, fetch = { it.serverDetails(target) }) { detail ->
        var action by remember(detail) { mutableStateOf<ServerAction?>(null) }
        val source = detail.source
        if (source != null) action?.let { selected ->
            ServerForm(connection,target.kind,source,selected,{ action = null }) { message,id ->
                action = null
                notice = message
                when (selected) {
                    ServerAction.DELETE -> removed = true
                    ServerAction.COPY -> open(ServerTarget(target.kind,requireNotNull(id)).route)
                    else -> saved++
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (notice.isNotBlank()) item { Text(notice,color = colors.primary) }
            item {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surfaceVariant) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Caption(when (target.kind) {
                            ServerKind.SERVER -> "Имя сервера"
                            ServerKind.GROUP -> "Название"
                            ServerKind.KEY -> "Имя"
                        })
                        Text(detail.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
                    }
                }
            }
            item {
                Group {
                    detail.fields.forEach { field ->
                        if (field.text.length > 30) Item(field.label, field.text)
                        else FieldRow(field.label, field.text)
                    }
                }
            }
            if (source != null) item {
                Group {
                    Item("Изменить") { action = ServerAction.EDIT }
                    if (target.kind == ServerKind.SERVER) Item("Дублировать") { action = ServerAction.COPY }
                    Item("Удалить",error = true) { action = ServerAction.DELETE }
                }
            }
            if (target.kind == ServerKind.KEY) item { PublicIdentity(detail) }
            if (detail.links.isNotEmpty()) item {
                Group {
                    detail.links.forEach { link ->
                        Item(link.label, link.text) { open(requireNotNull(link.route)) }
                    }
                }
            }
            if (target.kind == ServerKind.SERVER) item {
                Group {
                    if (detail.template.isNotBlank()) {
                        Item("Шаблон", detail.template, icon = pageIcon(libraryPage)) { viewer = "Шаблон" }
                    }
                    if (detail.command.isNotBlank()) Item("Команда", "Посмотреть") { viewer = "Команда" }
                    if (detail.settings != null) Item("Настройки") { viewer = "Настройки" }
                    else Item("Настройки", "Не удалось прочитать настройки")
                }
            }
        }
        when (viewer) {
            "Шаблон" -> SourceViewer(detail.template, SourceRef.Local(detail.template), connection) { viewer = "" }
            "Команда" -> ReadOnlyCode(target.title, viewer, remember(detail) { detail.command.lines() },
                "Shell", { viewer = "" })
            "Настройки" -> ReadOnlyCode(target.title, viewer, remember(detail) { detail.settings.orEmpty().lines() },
                "JSON", { viewer = "" })
        }
    }
}

@Composable
private fun PublicIdentity(detail: ServerDetails) {
    val context = LocalContext.current
    var error by remember(detail) { mutableStateOf(false) }
    Group {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Fingerprint")
            Text(detail.fingerprint.ifBlank { "Нет данных" }, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            HorizontalDivider(color = colors.surfaceVariant)
            Caption("Публичный ключ")
            Text(detail.publicKey.ifBlank { "Публичный ключ пуст" }, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            if (detail.publicKey.isNotBlank()) {
                HubAction(onClick = {
                    error = runCatching {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Публичный ключ", detail.publicKey))
                    }.isFailure
                }, modifier = Modifier.fillMaxWidth(), secondary = true) { Text("Скопировать") }
                if (error) Text("Ошибка копирования", color = colors.error)
            }
        }
    }
}

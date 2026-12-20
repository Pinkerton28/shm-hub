package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun TaskScreen(connection: ShmConnection, target: TaskTarget, revision: Int, open: Open) {
    var viewer by remember(target) { mutableStateOf("") }
    var details by remember(target, revision) { mutableStateOf<TaskDetails?>(null) }
    var retry by remember(target) { mutableIntStateOf(0) }
    var error by remember(target, revision) { mutableStateOf("") }
    var action by remember(target) { mutableStateOf<TaskAction?>(null) }
    var notice by remember(target) { mutableStateOf("") }
    var closed by remember(target) { mutableStateOf(false) }
    if (closed) {
        Column(Modifier.padding(16.dp)) {
            Text(notice)
            TextButton(onClick = { open(target.kind.section.route) }) { Text(target.kind.section.title) }
            TextButton(onClick = { open(ReadSection.ARCHIVE.route) }) { Text("Архив задач") }
        }
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(target, revision, retry, lifecycle,action) {
        if (action != null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                snapshotFlow { connection.busy }.first { !it }
                error = ""
                var result: TaskDetails? = null
                connection.readCard({ it.task(target) }) { result = it }
                snapshotFlow { connection.busy }.first { !it }
                if (result == null) {
                    error = connection.error.ifBlank { "Не удалось получить данные" }
                    break
                }
                details = result
                if (target.kind != TaskKind.QUEUE || result?.status == "Завершено") break
                delay(1000)
            } while (true)
        }
    }
    val item = details
    val source = item?.source
    if (source != null) action?.let { selected ->
        TaskForm(connection,selected,source,null,{ action = null }) { message,finished ->
            notice = message
            closed = finished
            action = null
            details = null
            retry++
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 30.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (notice.isNotBlank()) item { Text(notice,color = colors.primary) }
        if (error.isNotBlank()) item {
            Text(error, color = colors.error)
            TextButton(onClick = { retry++ }) { Text("Обновить") }
        }
        if (item == null) {
            if (error.isBlank()) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            return@LazyColumn
        }
        item {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surfaceVariant) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Caption("Название")
                    Text(item.title, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
                    val state = item.status.statusTitle()
                    Text(joinInfo("Статус", state, item.status.takeUnless { it == state }.orEmpty()),
                        color = if (item.status in setOf("STUCK", "FAIL")) colors.error else colors.primary)
                    item.progress?.let { progress ->
                        HorizontalDivider(color = colors.onSurfaceVariant.copy(alpha = .16f))
                        Row {
                            Text("Прогресс", Modifier.weight(1f))
                            Text(progress.label, fontWeight = FontWeight.Bold)
                        }
                        progress.fraction?.let { fraction ->
                            LinearProgressIndicator(progress = { fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
                            Caption("${progress.completed} из ${progress.added}")
                        }
                    }
                }
            }
        }
        if (source != null && source.actions.isNotEmpty() && error.isBlank()) item {
            Group {
                for (choice in source.actions) Item(choice.title,error = choice.removing) {
                    action = choice
                }
            }
        }
        if (item.links.isNotEmpty()) item {
            Group {
                for (link in item.links) Item(link.label, value = link.text) { open(requireNotNull(link.route)) }
            }
        }
        if (item.counters.isNotEmpty()) item {
            Group { for (counter in item.counters) FieldRow(counter.label, counter.text) }
        }
        item {
            Group { for (field in item.fields) FieldRow(field.label, field.text) }
        }
        if (item.pipeline != null || item.documents.isNotEmpty()) item {
            Group {
                if (item.pipeline != null) Item("Показать логи") { viewer = "Console" }
                for (label in item.documents.keys) Item(label) { viewer = label }
            }
        }
    }
    if (item != null && viewer.isNotBlank()) {
        if (viewer == "Console" && item.pipeline != null) {
            TaskConsole(connection, item.pipeline) { viewer = "" }
        } else item.documents[viewer]?.let { text ->
            ReadOnlyCode(target.title, viewer, remember(text) { text.lines() }, "JSON", { viewer = "" })
        }
    }
}

@Composable
internal fun TaskConsole(connection: ShmConnection, pipeline: Long, close: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var attempt by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var lines by remember { mutableStateOf<List<String>?>(null) }
    val log = remember(pipeline) { TaskLog() }
    LaunchedEffect(pipeline, attempt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            error = null
            while (!log.finished) {
                snapshotFlow { connection.busy }.first { !it }
                val offset = log.offset
                var next: LogChunk? = null
                connection.readCard({ it.logChunk(pipeline, offset) }) { next = it }
                snapshotFlow { connection.busy }.first { !it }
                val chunk = next
                if (chunk == null) {
                    error = connection.error.ifBlank { "Не удалось получить логи" }
                    break
                }
                if (!log.append(chunk)) {
                    error = "Журнал больше 4 МБ"
                    break
                }
                if (lines == null || chunk.bytes.isNotEmpty() || log.finished) lines = log.lines()
                if (!log.finished) delay(1000)
            }
        }
    }
    ReadOnlyCode("Просмотр логов", error ?: "Console", lines, "Текст", close, error,
        follow = true, retry = { attempt++ })
}

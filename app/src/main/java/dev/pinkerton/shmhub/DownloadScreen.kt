package dev.pinkerton.shmhub

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

private val intervals=mapOf(0 to "Вручную",15 to "Каждые 15 минут",60 to "Каждый час",
    360 to "Каждые 6 часов",1440 to "Раз в сутки")

@Composable
internal fun DownloadHost(connection:ShmConnection) {
    val center=connection.downloads
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(center,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                center.tick()
                delay(30_000)
            }
        }
    }
    if (center.dialog) DownloadScreen(center,connection.keepSession)
}

@Composable
internal fun DownloadIndicator(center:DownloadCenter) {
    val part=center.active ?: return
    val progress=center.progress
    Row(Modifier.fillMaxWidth().clickable { center.dialog=true }.padding(horizontal=16.dp,vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { Caption(part.title) }
        Box(Modifier.weight(1f)) { ProgressLine(progress) }
        Caption(progress.label())
    }
}

private fun DownloadProgress.label():String =
    if (total!=null && total>0) "${(received*100L/total).coerceAtMost(99)}%"
    else if (received>0) "$received записей" else "Загрузка"

@Composable
private fun ProgressLine(data:DownloadProgress) {
    val total=data.total
    if (total==null || total<=0) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator(progress={ data.received.toFloat()/total },modifier=Modifier.fillMaxWidth())
}

@Composable
private fun DownloadScreen(center:DownloadCenter,keep:Boolean) {
    val context=LocalContext.current
    fun size(bytes:Long)=Formatter.formatShortFileSize(context,bytes)
    val all=DownloadPart.entries.toSet()
    var choice by remember(center.first,center.options) {
        mutableStateOf(if (center.first) DownloadOptions() else center.options)
    }
    var clear by remember { mutableStateOf(false) }
    val running=center.active!=null
    val changed=center.first || choice!=center.options
    val selected=choice.parts
    val occupied=center.saved.values.sumOf { it.bytes }
    fun close() {
        if (center.configuring) return
        if (center.first) center.configure(DownloadOptions(emptySet()),false)
        else center.dialog=false
    }
    HubOverlay("Загрузка данных",::close,false,secure=true,footer={
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if (center.issue.isNotEmpty()) Text(center.issue,color=colors.error)
            val removed=center.saved.keys-selected
            if (removed.isNotEmpty()) Caption("После сохранения удалятся копии разделов: ${removed.size}. На сервере данные останутся.")
            if (running) {
                val current=center.active
                if (current!=null) {
                    Caption("${current.title} · ${center.progress.label()}")
                    ProgressLine(center.progress)
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                HubAction(::close,Modifier.weight(1f),secondary=true,enabled=!center.configuring) {
                    Text(if (center.first) "Пропустить" else "Закрыть")
                }
                HubAction({
                    when {
                        changed -> center.configure(choice)
                        running -> center.stop()
                        else -> center.refresh()
                    }
                },Modifier.weight(1.7f),enabled=center.available && !center.configuring && (changed || selected.isNotEmpty())) {
                    Text(when {
                        center.configuring -> "Сохранение…"
                        changed && selected.isEmpty() -> "Без загрузки"
                        center.first -> "Скачать выбранное"
                        changed && (selected-center.saved.keys).isEmpty() -> "Сохранить"
                        changed -> "Сохранить и скачать"
                        running -> "Остановить"
                        center.paused -> "Загрузить снова"
                        else -> "Обновить все"
                    })
                }
            }
        }
    }) {
        if (center.first) Text("Что загрузить на устройство?",style=MaterialTheme.typography.titleMedium)
        Caption("Списки и сводка хранятся в зашифрованном виде. Карточки, исходники шаблонов и действия требуют подключения.")
        if (!keep) Caption("Без сохраненного входа копии доступны только в этом сеансе.")
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Caption("Выбрано ${selected.size} из ${all.size} · На устройстве ${size(occupied)}") }
            TextButton(onClick={
                choice=choice.copy(parts=if (selected==all) emptySet() else all)
            },enabled=!center.configuring) { Text(if (selected==all) "Снять все" else "Выбрать все") }
        }
        Group {
            for ((index,part) in DownloadPart.entries.withIndex()) {
                if (index>0) HorizontalDivider(color=colors.surfaceVariant)
                val checked=part in selected
                val info=center.saved[part]
                val problem=center.failures[part]
                val active=center.active==part
                val waiting=part in center.pending
                Row(Modifier.fillMaxWidth().padding(end=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).toggleable(checked,enabled=!center.configuring,role=Role.Checkbox) {
                        choice=choice.copy(parts=if (it) selected+part else selected-part)
                    }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked,null,Modifier.padding(horizontal=12.dp))
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Text(part.title,fontWeight=FontWeight.Medium)
                            when {
                                active -> {
                                    val p=center.progress
                                    ProgressLine(p)
                                    val count=if (p.total!=null && p.total>0) " · ${p.received} из ${p.total}" else ""
                                    val volume=when {
                                        p.bytes<=0 -> ""
                                        p.total!=null && p.total>p.received && p.received>0 ->
                                            " · около ${size(p.bytes*p.total/p.received)}"
                                        else -> " · ${size(p.bytes)}"
                                    }
                                    Caption(p.label()+count+volume)
                                }
                                waiting -> Caption("В очереди")
                                problem!=null -> Text(problem,color=colors.error,style=MaterialTheme.typography.bodySmall)
                                center.paused && part in center.options.parts && info==null -> Caption("Остановлено")
                                info==null -> Caption(if (checked) "К загрузке" else "Только с сервера")
                            }
                            if (info!=null) {
                                val count=if (part==DownloadPart.HOME) "Сводка" else "Записей: ${info.count}"
                                Caption("$count · ${size(info.bytes)} · ${savedTime(info.time)}")
                            }
                        }
                    }
                    if (checked && part in center.options.parts && !active && !waiting && !changed)
                        IconButton({ center.refresh(setOf(part)) }) {
                            Icon(Icons.Default.Refresh,"Обновить: ${part.title}")
                        }
                }
            }
        }
        Label("Синхронизация")
        Pick("Обновлять при работе с приложением",choice.minutes,intervals.keys.toList(),
            { intervals.getValue(it) }) { choice=choice.copy(minutes=it) }
        Flag("Загружать через мобильную сеть",choice.mobile) { choice=choice.copy(mobile=it) }
        if (!choice.mobile) Caption("Загрузка только в сети без ограничения трафика.")
        if (center.saved.isNotEmpty()) {
            if (!clear) TextButton(onClick={ clear=true }) { Text("Очистить локальные данные",color=colors.error) }
            else Group {
                Column(Modifier.padding(14.dp)) {
                    Text("Удалить все копии и отключить загрузку на этом устройстве?")
                    Row {
                        TextButton(onClick={ clear=false }) { Text("Отмена") }
                        TextButton(onClick={ center.configure(choice.copy(parts=emptySet()),false) }) {
                            Text("Удалить копии",color=colors.error)
                        }
                    }
                }
            }
        }
    }
}

// Пока SHM подтверждает карточку, показываем только сводку без кнопок изменения.
@Composable
internal fun DownloadPreview(center:DownloadCenter,endpoint:Endpoint,id:Long,owner:Long=0) {
    val part=DownloadPart.entries.firstOrNull { it.endpoint==endpoint } ?: return
    val time=center.saved[part]?.time ?: return
    var line by remember(part,id,owner,time) { mutableStateOf("") }
    LaunchedEffect(part,id,owner,time) {
        val row=center.local(part,limit=1,findId=id)?.objects("data")?.singleOrNull() ?: return@LaunchedEffect
        if (owner>0 && row.taskId("user_id")!=owner) return@LaunchedEffect
        line=when (part) {
            DownloadPart.USERS -> joinInfo(downloadedUser(row).name,row.field("balance").asMoney())
            DownloadPart.PAYMENTS -> joinInfo(row.field("date"),row.field("money").asMoney())
            else -> sectionRow(requireNotNull(part.section),row,emptyMap()).let { joinInfo(it.title,it.value) }
        }
    }
    if (line.isNotEmpty()) Column(Modifier.padding(16.dp)) {
        Caption("На устройстве · "+savedTime(time))
        Text(line,style=MaterialTheme.typography.titleMedium)
    }
}

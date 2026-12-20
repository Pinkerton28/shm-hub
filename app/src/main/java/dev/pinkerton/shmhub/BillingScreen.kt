package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle

internal fun initialQuery(section: ReadSection, owner: Long?, service: BillingTarget?): ReadQuery {
    if (owner == null) return ReadQuery(section)
    if (service == null) return ReadQuery(section, "user_id", owner.toString())
    require(service.owner == owner && service.kind == CardKind.SERVICE)
    val field = if (section == ReadSection.SERVICES) "parent" else "user_service_id"
    return ReadQuery(section, field, service.id.toString(), subject = owner)
}

@Composable
internal fun BillingScreen(connection: ShmConnection, target: BillingTarget, revision: Int, open: Open) {
    var removed by remember(target) { mutableStateOf(false) }
    if (removed) {
        Column(Modifier.padding(16.dp)) {
            Text("Событие удалено")
            TextButton(onClick = { open(eventsPage) }) { Text("События") }
        }
        return
    }
    var editing by remember(target,revision) { mutableStateOf<LedgerAction?>(null) }
    var saved by remember(target,revision) { mutableIntStateOf(0) }
    var notice by remember(target,revision) { mutableStateOf("") }
    var settings by remember(target) { mutableStateOf(false) }
    var source by remember(target) { mutableStateOf(false) }
    var command by remember(target) { mutableStateOf(false) }
    val jsonTitle = when (target.kind) {
        CardKind.EVENT -> "Настройки"
        CardKind.TARIFF -> "Конфигурация"
        else -> "Settings"
    }
    CardData(connection, target.id, revision, saved,
        preview = { DownloadPreview(connection.downloads,target.kind.endpoint,target.id,target.owner) },
        fetch = { it.billingCard(target) }) { card ->
        val extra = card.catalog
        val snapshot = card.snapshot
        editing?.let { action ->
            LedgerForm(connection,action,card,null,{ editing = null }) {
                editing = null
                notice = it.message
                saved++
            }
        }
        if (snapshot?.status == "PROGRESS" && editing == null) {
            val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(target,saved,lifecycle) {
                lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                    kotlinx.coroutines.delay(3000)
                    saved++
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (notice.isNotBlank()) item { Text(notice,color = colors.primary) }
            item {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surfaceVariant) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(card.heading, color = colors.onSurfaceVariant, fontSize = 15.sp)
                        if (target.kind == CardKind.TARIFF) Caption("Стоимость")
                        Text(card.amount, fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold,
                            color = if (card.amount.startsWith("-")) colors.error else colors.onSurface)
                    }
                }
            }
            extra?.source?.let { origin ->
                item {
                    CatalogActions(connection,origin) { action,message ->
                        notice = message
                        if (action == CatalogAction.DELETE && target.kind == CardKind.EVENT) removed = true
                        else saved++
                    }
                }
            }
            if (snapshot != null && snapshot.actions().isNotEmpty()) item {
                Group {
                    for (action in snapshot.actions().filterNot { it == LedgerAction.DELETE }) {
                        val label = when (action) {
                            LedgerAction.WITHDRAW, LedgerAction.EDIT -> "Изменить"
                            else -> action.submit
                        }
                        Item(label) { editing = action }
                    }
                }
            }
            item {
                Group {
                    card.links.firstOrNull { it.label == "Пользователь" }?.let { link ->
                        Item(link.label, value = link.text, icon = pageIcon(usersPage)) { open(requireNotNull(link.route)) }
                        HorizontalDivider(color = colors.surfaceVariant)
                    }
                    card.fields.forEach { line ->
                        if (line.label == "Комментарий" || line.label == "Уникальный ключ" ||
                            line.label == "Описание" || line.text.length > 32) Item(line.label, line.text)
                        else FieldRow(line.label, line.text)
                    }
                    if (extra != null && extra.template.isNotBlank()) {
                        Item("Шаблон", extra.template, icon = pageIcon(libraryPage)) { source = true }
                    }
                    if (extra != null && extra.command.isNotBlank()) {
                        Item("Команда", "Посмотреть") { command = true }
                    }
                    if (target.kind == CardKind.SERVICE || extra != null) {
                        HorizontalDivider(color = colors.surfaceVariant)
                        if (card.json != null) Item(jsonTitle) { settings = true }
                        else Item(jsonTitle, "Не удалось прочитать настройки")
                    }
                }
            }
            if (extra != null && target.kind == CardKind.TARIFF) {
                item {
                    Group {
                        Item("Дочерние услуги", value = extra.children?.size?.toString().orEmpty())
                        when {
                            extra.children == null -> Item("Ошибка загрузки дочерних услуг")
                            extra.children.isEmpty() -> Item("Нет дочерних услуг")
                            else -> extra.children.forEach { child ->
                                HorizontalDivider(color = colors.surfaceVariant)
                                Item(child.title, child.note, child.value) { open(requireNotNull(child.billing).route) }
                            }
                        }
                    }
                }
                item {
                    Group {
                        Item("Биллинг")
                        HorizontalDivider(color = colors.surfaceVariant)
                        extra.flags.forEach { flag ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                Text(flag.label, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 20.sp)
                                Text(flag.text, color = if (flag.text == "Да") colors.primary else colors.onSurfaceVariant,
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
            val links = card.links.filterNot { it.label == "Пользователь" }
            if (links.isNotEmpty()) item {
                Group {
                    links.forEach { line ->
                        Item(line.label, line.text) { open(requireNotNull(line.route)) }
                    }
                }
            }
            if (snapshot != null && LedgerAction.DELETE in snapshot.actions()) item {
                HubAction({ editing = LedgerAction.DELETE },Modifier.fillMaxWidth(),danger = true) { Text("Удалить") }
            }
        }
        if (source && extra != null) SourceViewer(extra.template, SourceRef.Local(extra.template), connection) { source = false }
        if (command && extra != null) ReadOnlyCode(target.title, "Команда",
            remember(extra) { extra.command.lines() }, "Shell", { command = false })
        if (settings && card.json != null) {
            ReadOnlyCode(target.title, jsonTitle, remember(card) { card.json.lines() }, "JSON", { settings = false })
        }
    }
}

@Composable
internal fun ServiceBranch(
    connection: ShmConnection, row: ReadRow, location: SectionLocation, parents: List<Long>, open: Open
) {
    val target = row.billing ?: return
    if (target.id in parents) return
    val catalog = target.kind == CardKind.TARIFF
    val canExpand = parents.size < 5 && (!catalog || row.hasChildren)
    val expanded = canExpand && location.expanded[target.id] == true
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (canExpand) IconButton(onClick = {
                if (expanded) location.expanded.remove(target.id) else location.expanded[target.id] = true
            }) {
                Icon(if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    if (expanded) "Свернуть #${target.id}" else "Дочерние услуги #${target.id}", tint = colors.primary)
            }
            Item(row.title, row.note, row.value, error = row.problem) { open(target.route) }
        }
        if (expanded) key(target.id) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
                var offset by remember { mutableIntStateOf(0) }
                CardData(connection, target.id, 0, offset, fetch = { api ->
                    if (catalog) ReadResult(api.childPlans(target.id))
                    else api.browse(initialQuery(ReadSection.SERVICES, target.owner, target).copy(offset = offset))
                }) { result ->
                    if (result.rows.isEmpty()) Text("Нет дочерних услуг", Modifier.padding(12.dp),
                        fontSize = 14.sp, color = colors.onSurfaceVariant)
                    result.rows.forEach { child ->
                        HorizontalDivider(color = colors.surfaceVariant)
                        ServiceBranch(connection, child, location, parents + target.id, open)
                    }
                    if (offset > 0 || result.total > result.rows.size) {
                        Row {
                            TextButton({ offset -= pageSize }, enabled = offset > 0) { Text("Назад") }
                            TextButton({ offset += pageSize }, enabled = offset + result.rows.size < result.total) {
                                Text("Далее")
                            }
                        }
                    }
                }
            }
        }
    }
}

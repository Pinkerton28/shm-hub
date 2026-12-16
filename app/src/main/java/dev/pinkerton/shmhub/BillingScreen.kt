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

internal fun initialQuery(section: ReadSection, owner: Long?, service: BillingTarget?): ReadQuery {
    if (owner == null) return ReadQuery(section)
    if (service == null) return ReadQuery(section, "user_id", owner.toString())
    require(service.owner == owner && service.kind == CardKind.SERVICE)
    val field = if (section == ReadSection.SERVICES) "parent" else "user_service_id"
    return ReadQuery(section, field, service.id.toString(), subject = owner)
}

@Composable
internal fun BillingScreen(connection: ShmConnection, target: BillingTarget, revision: Int, open: Open) {
    var settings by remember(target) { mutableStateOf(false) }
    CardData(connection, target.id, revision, fetch = { it.billingCard(target) }) { card ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp), color = colors.surfaceVariant) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(card.heading, color = colors.onSurfaceVariant, fontSize = 15.sp)
                        Text(card.amount, fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold,
                            color = if (card.amount.startsWith("-")) colors.error else colors.onSurface)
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
                    if (target.kind == CardKind.SERVICE) {
                        HorizontalDivider(color = colors.surfaceVariant)
                        if (card.json != null) Item("Settings") { settings = true }
                        else Item("Settings", "Не удалось прочитать настройки")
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
        }
        if (settings && card.json != null) {
            ReadOnlyCode(target.title, "Settings", remember(card) { card.json.lines() }, "JSON", { settings = false })
        }
    }
}

@Composable
internal fun ServiceBranch(
    connection: ShmConnection, row: ReadRow, location: SectionLocation, parents: List<Long>, open: Open
) {
    val target = row.billing ?: return
    if (target.id in parents) return
    val expanded = location.expanded[target.id] == true
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (parents.size < 5) IconButton(onClick = {
                if (expanded) location.expanded.remove(target.id) else location.expanded[target.id] = true
            }) {
                Icon(if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    if (expanded) "Свернуть #${target.id}" else "Дочерние услуги #${target.id}", tint = colors.primary)
            }
            Item(row.title, row.note, row.value, error = row.problem) { open(target.route) }
        }
        if (expanded && parents.size < 5) key(target.id) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
                var offset by remember { mutableIntStateOf(0) }
                CardData(connection, target.id, 0, offset, fetch = { api ->
                    api.browse(initialQuery(ReadSection.SERVICES, target.owner, target).copy(offset = offset))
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

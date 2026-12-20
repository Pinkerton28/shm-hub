package dev.pinkerton.shmhub

import androidx.compose.foundation.Canvas
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import org.json.JSONArray
import java.time.LocalDate

private fun updateMeta(path: String, meta: TemplateMeta) {
    val directory = demo.directory
    demo.directory = directory.copy(metadata = directory.metadata + (path to meta))
}

@Composable
fun SettingsForm(path: String, close: () -> Unit) {
    val meta = demo.directory.doc(path).meta
    var description by rememberSaveable { mutableStateOf(meta.description) }
    var tags by rememberSaveable { mutableStateOf(meta.tags.joinToString(", ")) }
    var allow by rememberSaveable { mutableStateOf(meta.allowPublic) }
    var format by rememberSaveable { mutableStateOf(meta.format) }
    var raw by rememberSaveable { mutableStateOf(meta.settings) }
    Form("Настройки", "Сохранить", close, {
        val json = runCatching { JSONObject(raw) }.getOrNull()
        requireNotNull(json) { "Настройки должны быть объектом JSON" }
        json.remove("allow_public")
        json.remove("format")
        updateMeta(path, meta.copy(description = description.trim(), tags = splitValues(tags),
            allowPublic = allow, format = format, settings = json.toString()))
        close()
    }) {
        Text(path)
        Field("Описание", description, false) { description = it }
        Field("Теги", tags, false) { tags = it }
        Flag("Публичный шаблон (allow_public)", allow) { allow = it }
        Caption("Разрешает запуск без авторизации в SHM. Для обмена кодом используйте «Поделиться».")
        Pick("Формат ответа", format, listOf("Текст", "JSON", "HTML", "QR"), { it }) { format = it }
        Field("Настройки", raw, false) { raw = it }
    }
}

@Composable
internal fun ParameterForm(initial: Parameter?, close: () -> Unit, save: (Parameter) -> Unit) {
    var key by rememberSaveable { mutableStateOf(initial?.key.orEmpty()) }
    var label by rememberSaveable { mutableStateOf(initial?.label.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(initial?.kind ?: InputKind.TEXT) }
    var options by rememberSaveable { mutableStateOf(initial?.options?.joinToString(", ").orEmpty()) }
    var defaultValue by rememberSaveable { mutableStateOf(initial?.initial.orEmpty()) }
    var hint by rememberSaveable { mutableStateOf(initial?.hint.orEmpty()) }
    var required by rememberSaveable { mutableStateOf(initial?.required ?: false) }
    Form("Параметр", "Сохранить", close, {
        val next = Parameter(key.trim(), label.trim(), kind, defaultValue,
            if (kind == InputKind.LIST) splitValues(options) else emptyList(), required, hint)
        next.check()
        save(next)
    }) {
        Field("Ключ переменной", key, false) { key = it }
        Field("Название поля", label, false) { label = it }
        Pick("Тип поля", kind, InputKind.entries, { it.title }) {
            if (kind != it) defaultValue = ""
            kind = it
        }
        if (kind == InputKind.LIST) Field("Варианты через запятую", options, false) { options = it }
        if (kind == InputKind.FLAG) {
            Flag("Значение по умолчанию", defaultValue.toBoolean()) { defaultValue = it.toString() }
        } else Field("Значение по умолчанию", defaultValue, false) { defaultValue = it }
        if (kind == InputKind.DATE) Pick("Относительная дата",defaultValue,listOf("") + relativeDates.keys,
            { relativeDates[it] ?: "Фиксированная дата" }) { defaultValue = it }
        Field("Подсказка", hint, false) { hint = it }
        Flag("Обязательное поле", required) { required = it }
    }
}

@Composable
fun FieldsForm(path: String, close: () -> Unit) {
    val meta = demo.directory.doc(path).meta
    var fields by remember { mutableStateOf(meta.fields) }
    var index by remember { mutableStateOf<Int?>(null) }
    val selected = index
    if (selected != null) {
        ParameterForm(fields.getOrNull(selected), { index = null }) { field ->
            require(fields.withIndex().none { it.index != selected && it.value.key == field.key }) { "Ключ уже используется" }
            fields = fields.toMutableList().apply {
                if (selected == size) add(field) else set(selected, field)
            }
            index = null
        }
    } else Form("Редактирование формы", "Сохранить форму", close, {
        updateMeta(path, meta.copy(fields = fields)); close()
    }) {
        Text(path)
        fields.forEachIndexed { pos, field ->
            Group {
                Item(field.label, "${field.key} · ${field.kind.title}") { index = pos }
                Row {
                    if (pos > 0) TextButton(onClick = {
                        fields = fields.toMutableList().apply { add(pos - 1, removeAt(pos)) }
                    }) { Text("Выше") }
                    TextButton(onClick = { fields = fields - field }) { Text("Удалить параметр", color = colors.error) }
                }
            }
        }
        HubAction(onClick = { index = fields.size }, secondary = true) { Text("Добавить параметр") }
    }
}

fun renderDemo(source: String, user: User, balance: String, values: Map<String, String>): String {
    val vars = values + mapOf("user.id" to user.id.toString(), "user.full_name" to user.name,
        "user.balance" to balance)
    return Regex("""\{\{#[\s\S]*?#?\}\}|\{\{\s*([\w.]+)\s*\}\}""").replace(source) {
        if (it.value.startsWith("{{#")) "" else vars[it.groupValues[1]] ?: it.value
    }.trim()
}

@Composable
fun ExecuteForm(path: String, close: () -> Unit) {
    val doc = demo.directory.doc(path)
    val fields = doc.meta.fields
    var uid by rememberSaveable { mutableIntStateOf(demo.users.first().id) }
    var values by remember { mutableStateOf(fields.associate { it.key to it.initial }) }
    var dry by rememberSaveable { mutableStateOf(true) }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    val users = demo.users.map { it.id.toString() }
    fun display(id: String) = demo.users.find { it.id.toString() == id }?.let { "#$id · ${it.name}" } ?: "Выберите пользователя"
    if (result != null) {
        val output = result.orEmpty()
        HubOverlay("Результат выполнения", { result = null }, false) {
            Caption("Демо · $path · #$uid")
            TemplateOutput(output,doc.meta.format)
            HubAction(onClick = { result = null }) { Text("Назад") }
        }
        return
    }
    var dropdown by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    fun arguments() = fields.associate { it.key to (values[it.key] ?: it.initial) }
    fun execute() {
        val args = arguments()
        fields.forEach { field ->
            val value = args[field.key].orEmpty()
            require(!field.required || value.isNotBlank()) { "Заполните поле «${field.label}»" }
            if (value.isNotEmpty() && field.kind == InputKind.NUMBER)
                require(value.replace(',', '.').toBigDecimalOrNull() != null) { "Введите число" }
            if (value.isNotEmpty() && field.kind == InputKind.DATE)
                require(runCatching { LocalDate.parse(value) }.isSuccess) { "Введите дату ГГГГ-ММ-ДД" }
        }
        checkPartnerFields(args)
        val mode = args["mode"].orEmpty()
        if (mode.contains("одного") && "partner_target" in args)
            require(!args["partner_target"].isNullOrBlank()) { "Выберите партнера" }
        if (mode.startsWith("Применить") && "confirm" in args)
            require(!dry && args["confirm"].toBoolean()) { "Подтвердите изменение и отключите Dry-run" }
        val rendered = renderDemo(doc.text, demo.user(uid), demo.balance(uid).toPlainString(),
            args + ("user.login" to demo.login(uid)))
        result = rendered + if (mode.startsWith("Применить")) "\nДемо. Ставки не изменены." else ""
    }
    if (editing) {
        FieldsForm(path) {
            val current = demo.directory.doc(path).meta.fields
            values = current.associate { field ->
                val old = fields.find { it.key == field.key }
                field.key to if (old == field) values[field.key].orEmpty() else field.initial
            }
            editing = false
        }
        return
    }
    HubOverlay("Выполнение шаблона · $path", close, false, footer = {
        HorizontalDivider(color = colors.onSurfaceVariant.copy(alpha = .15f))
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            if (message.isNotBlank()) Text(message, color = colors.primary, fontSize = 14.sp)
            Flag("Dry-run · не сохранять изменения в БД", dry) { dry = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HubAction(close, Modifier.weight(.42f), secondary = true) { Text("Закрыть") }
                HubAction({
                    message = ""
                    try { execute() } catch (e: IllegalArgumentException) {
                        message = e.message ?: "Проверьте параметры"
                    }
                }, Modifier.weight(.58f)) { Text("Выполнить") }
                HubAction({ dropdown = true }, Modifier.width(50.dp), secondary = true) {
                    Icon(Icons.Default.ArrowDropDown, "Другие действия выполнения")
                }
            }
        }
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Параметры", fontWeight = FontWeight.Bold)
            TextButton(onClick = { editing = true }) { Text("Редактировать форму") }
        }
        if (fields.isEmpty() || "user." in doc.text) {
            Pick("Пользователь *", uid.toString(), users, ::display) { uid = it.toInt() }
        }
        fields.forEach { field ->
            val value = values[field.key] ?: field.initial
            fun change(text: String) { values = values + (field.key to text); message = "" }
            Surface(color = colors.surface, shape = RoundedCornerShape(15.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (field.kind != InputKind.FLAG) Text(field.label + if (field.required) " *" else "", fontWeight = FontWeight.SemiBold)
                    Text("{{${field.key}}}", fontFamily = FontFamily.Monospace, color = colors.primary, fontSize = 12.sp)
                    when (field.kind) {
                        InputKind.FLAG -> Flag(field.label, value.toBoolean()) { change(it.toString()) }
                        InputKind.LIST -> Pick("Значение", value, field.options, { it.ifBlank { "Выберите значение" } }, ::change)
                        InputKind.USER -> Pick("Значение", value, listOf("") + users, ::display, ::change)
                        InputKind.AREA -> HubField(value, ::change, singleLine = false, code = true)
                        InputKind.NUMBER -> HubField(value, ::change,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        else -> HubField(value, ::change)
                    }
                    if (field.hint.isNotBlank()) Caption(field.hint)
                }
            }
        }
        Caption("Демо · подстановка переменных без запуска команд и записи в SHM.")
    }
    if (dropdown) HubOverlay("Другие действия выполнения", { dropdown = false }, true) {
        Item("Сохранить", "Значения параметров для следующих запусков") {
            val args = arguments()
            try {
                checkPartnerFields(args)
                updateMeta(path, doc.meta.copy(fields = fields.map { it.copy(initial = args.getValue(it.key)) }))
                message = "Значения сохранены"
            } catch (e: IllegalArgumentException) { message = e.message.orEmpty() }
            dropdown = false
        }
    }
}

fun checkPartnerFields(values: Map<String, String>) {
    if ("tiers_text" !in values || "manual_cap" !in values) return
    val rows = values.getValue("tiers_text").lines().filter { it.isNotBlank() }
    require(rows.isNotEmpty()) { "Добавьте хотя бы один уровень" }
    var previous = -1
    rows.forEachIndexed { index, line ->
        val parts = line.split('|').map(String::trim)
        val threshold = parts.first().toIntOrNull()
        val rate = parts.getOrNull(1)?.toDoubleOrNull()
        require(parts.size == 3 && parts.last().isNotBlank() && rate != null && rate in 0.0..100.0 &&
            threshold != null && threshold > previous && (index > 0 || threshold == 0)) {
            "Проверьте порог, процент и название в строке ${index + 1}"
        }
        previous = threshold
    }
    require(values.getValue("manual_cap").toLongOrNull()?.let { it >= 0 } == true) {
        "Укажите целый лимит от нуля"
    }
}

@Composable
internal fun TemplateOutput(output:String,format:String) {
    when (format) {
        "QR","qrcode","qrcode_png" -> {
            val matrix = remember(output) { runCatching {
                QRCodeWriter().encode(output, BarcodeFormat.QR_CODE, 0, 0,
                    mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
            }.getOrNull() }
            if (matrix != null) Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                drawRect(Color.White)
                val unit = size.width / matrix.width
                for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
                    if (matrix[x, y]) drawRect(Color.Black, Offset(x * unit, y * unit), Size(unit, unit))
                }
            } else Caption("Не удалось создать QR-код")
        }
        "HTML","html" -> Text(android.text.Html.fromHtml(output, android.text.Html.FROM_HTML_MODE_COMPACT).toString())
        "JSON","json" -> SourceBlock(Document(runCatching {
            if (output.startsWith("[")) JSONArray(output).toString(2) else JSONObject(output).toString(2)
        }.getOrDefault(output), "JSON"))
        else -> Unit
    }
    SelectionContainer { Text(output.ifBlank { "Шаблон не вернул данные" }, fontFamily = FontFamily.Monospace) }
}

package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val codeBackground = Color(0xFF101A2D)
private val codeText = Color(0xFFE6EDF8)
private val codeMuted = Color(0xFFA5B5D2)
private val codeAccent = Color(0xFF70E8CF)
private val languages = listOf("Template Toolkit", "Текст", "HTML", "JavaScript", "JSON", "Shell", "Perl")
private val tokens = Regex(
    """\{\{#[\s\S]*?#?\}\}|<!--[^>]*-->|//[^\n]*|#[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\{\{|\}\}|\b[0-9]+(?:\.[0-9]+)?\b|[a-zA-Z_][\w.]*|</?[\w-]+|/?>"""
)

fun highlight(source: String, language: String): AnnotatedString {
    if (language == "Текст") return AnnotatedString(source)
    val builder = AnnotatedString.Builder(source)
    val tt = language == "Template Toolkit"
    var expression = !tt
    val keywords = when (language) {
        "Template Toolkit" -> setOf("IF", "UNLESS", "ELSE", "ELSIF", "END", "FOREACH", "IN", "CALL", "GET",
            "SET", "BLOCK", "FILTER", "PROCESS", "INCLUDE", "DEFAULT", "RETURN", "NEXT", "LAST")
        "JavaScript" -> setOf("const", "let", "var", "return", "function", "if", "else", "import", "async", "await")
        "Shell" -> setOf("if", "then", "else", "fi", "for", "do", "done", "echo")
        "Perl" -> setOf("my", "our", "sub", "if", "else", "elsif", "return", "use", "package", "foreach")
        else -> emptySet()
    }
    for (match in tokens.findAll(source)) {
        val token = match.value
        val ink = when {
            tt && token.startsWith("{{#") -> Color(0xFFA3ADC2)
            tt && token == "{{" -> { expression = true; codeAccent }
            tt && token == "}}" -> { expression = false; codeAccent }
            token.startsWith("<!--") || (!tt && (token.startsWith("//") || token.startsWith("#"))) -> codeMuted
            !expression -> continue
            token in keywords || token in setOf("true", "false", "null") -> Color(0xFFCAB2FF)
            token.first().isDigit() -> Color(0xFFFFB583)
            token.startsWith('"') || token.startsWith('\'') -> Color(0xFFB4E591)
            token.startsWith("<") || token.endsWith(">") || tt -> Color(0xFF83CDFF)
            else -> continue
        }
        builder.addStyle(SpanStyle(color = ink), match.range.first, match.range.last + 1)
    }
    return builder.toAnnotatedString()
}

fun insertSnippet(value: TextFieldValue, left: String, right: String = ""): TextFieldValue {
    val start = value.selection.min
    val end = value.selection.max
    val result = value.text.replaceRange(start, end, left + value.text.substring(start, end) + right)
    return TextFieldValue(result, TextRange(start + left.length, end + left.length))
}

@Composable
fun TemplateForm(template: String, close: () -> Unit, onSave: (String) -> Unit) {
    val source = demo.directory.templates[template].orEmpty()
    val syntax = demo.directory.syntax[template] ?: languages.first()
    val draft = demo.directory.drafts[template]
    TemplateCode(template,source,syntax,draft,close,false,{ _,doc ->
        val drafts = demo.directory.drafts
        demo.directory = demo.directory.copy(drafts = if (doc == null) drafts - template else drafts + (template to doc))
    }) { id,doc ->
        require(template.isNotEmpty() || id !in demo.directory.templates) { "Шаблон уже существует" }
        demo.directory = demo.directory.write(id,doc.copy(meta = demo.directory.metadata[id] ?: TemplateMeta()))
        onSave(id)
    }
}

@Composable
internal fun TemplateCode(template:String,source:String,syntax:String,draft:Document?,close:()->Unit,
                          secure:Boolean,stash:(String,Document?)->Unit,initialName:String=template,submit:(String,Document)->Unit) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var code by if (secure) remember { mutableStateOf(TextFieldValue(draft?.text ?: source)) }
        else rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(draft?.text ?: source)) }
    var language by rememberSaveable { mutableStateOf(draft?.language ?: syntax) }
    var picker by remember { mutableStateOf(false) }
    var snippets by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val undo = remember { mutableStateListOf<TextFieldValue>() }
    val redo = remember { mutableStateListOf<TextFieldValue>() }
    val dirty = code.text != source || name != template || language != syntax
    fun leave() { if (dirty) discard = true else close() }
    fun update(next: TextFieldValue) {
        if (code.text != next.text) {
            if (undo.size == 60) undo.removeAt(0)
            undo.add(code)
            redo.clear()
        }
        code = next
    }
    fun save() {
        val id = name.trim()
        if (!validTemplatePath(id)) { error = "Укажите имя или каталог/имя без расширения"; return }
        try { submit(id,Document(code.text,language)) }
        catch (e:IllegalArgumentException) { error = e.message ?: "Проверьте шаблон" }
    }
    HubWindow(::leave,secure) {
        val requester = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        Column(Modifier.fillMaxSize().background(codeBackground).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(end = 14.dp).heightIn(min = 60.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::leave) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад", tint = codeText)
                }
                Column(Modifier.weight(1f)) {
                    Text(template.ifEmpty { "Новый шаблон" }, color = codeText, fontSize = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(if (dirty) "Не сохранено" else "Исходный код", color = codeMuted, fontSize = 12.sp)
                }
                Text("Сохранить код", color = codeAccent, fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp, modifier = Modifier.clickable { save() }.padding(vertical = 14.dp))
            }
            if (template.isEmpty()) {
                Box(Modifier.padding(horizontal = 14.dp)) {
                    HubField(name, { name = it; error = null }, placeholder = { Text("ID шаблона") })
                }
            }
            error?.let { Text(it, color = Color(0xFFFFAC9A), modifier = Modifier.padding(horizontal = 16.dp)) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { picker = true }.padding(vertical = 12.dp)) {
                    Text(language, color = codeMuted, fontSize = 14.sp)
                    Icon(Icons.Default.ArrowDropDown, "Подсветка", tint = codeMuted)
                }
                if (language == defaultSyntax) TextButton(onClick = { snippets = true }) {
                    Text("Сниппеты", color = codeAccent, fontSize = 13.sp)
                }
                IconButton(enabled = undo.isNotEmpty(), onClick = {
                    redo.add(code)
                    code = undo.removeAt(undo.lastIndex)
                }) { Text("↶", color = if (undo.isEmpty()) codeMuted.copy(alpha = .4f) else codeText,
                    fontSize = 23.sp, modifier = Modifier.semantics { contentDescription = "Отменить" }) }
                IconButton(enabled = redo.isNotEmpty(), onClick = {
                    undo.add(code)
                    code = redo.removeAt(redo.lastIndex)
                }) { Text("↷", color = if (redo.isEmpty()) codeMuted.copy(alpha = .4f) else codeText,
                    fontSize = 23.sp, modifier = Modifier.semantics { contentDescription = "Повторить" }) }
            }
            CodeInput(code,language,requester,::update)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
                listOf("{{ }}" to ("{{ " to " }}"), "IF" to ("{{ IF " to " }}\n\n{{ END }}"),
                    "Tab" to ("    " to ""), "()" to ("(" to ")"), "[]" to ("[" to "]"),
                    "=" to (" = " to ""), "." to ("." to ""), "|" to (" | " to "")).forEach { (text, parts) ->
                    Box(Modifier.height(48.dp).widthIn(min = 48.dp).clickable {
                        update(insertSnippet(code, parts.first, parts.second))
                        requester.requestFocus()
                        keyboard?.show()
                    }.padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
                        Text(text, color = codeText, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
    if (snippets) SnippetPicker({ snippets = false }) { fragment ->
        val start = code.selection.min
        val updated = code.text.replaceRange(start, code.selection.max, fragment)
        update(TextFieldValue(updated, TextRange(start + fragment.length)))
        snippets = false
    }
    if (picker) ChoiceSheet("Подсветка", language, languages, { it }, { picker = false }) { language = it }
    if (discard) Form("Несохранённые изменения", "Закрыть без сохранения", { discard = false }, {
        stash(name,null)
        close()
    }, bottom = true) {
        Text(name.ifBlank { "Новый шаблон" })
        if (secure || template.isNotEmpty()) HubAction(onClick = {
            stash(name,Document(code.text,language))
            close()
        }, secondary = true) { Text("Сохранить черновик") }
    }
}

@Composable
private fun SnippetPicker(close: () -> Unit, select: (String) -> Unit) {
    val context = LocalContext.current
    val options = remember {
        val array = org.json.JSONArray(context.assets.open("tt-snippets.json").bufferedReader().use { it.readText() })
        (0 until array.length()).map {
            val row = array.getJSONArray(it)
            row.getString(0) to row.getString(1)
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable(query) { mutableIntStateOf(30) }
    val shown = options.filter { it.first.contains(query.trim(), true) || it.second.contains(query.trim(), true) }
    HubOverlay("TT Сниппеты", close, true) {
        HubField(query, { query = it }, placeholder = { Text("Поиск") })
        Caption("Найдено: ${shown.size}")
        Group {
            shown.take(limit).forEach { (name, body) ->
                Item(name, if (body == name) "" else body.take(100)) { select(body) }
            }
        }
        if (shown.size > limit) TextButton(onClick = { limit += 30 }) { Text("Показать еще") }
    }
}

@Composable
internal fun SourceViewer(title: String, ref: SourceRef, connection: ShmConnection, close: () -> Unit) {
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        snapshotFlow { connection.busy }.first { !it }
        connection.loadSource(ref) { lines = if (it.isEmpty()) emptyList() else it.lines() }
    }
    ReadOnlyCode(title, "Исходный код", lines, defaultSyntax, close, connection.error.takeUnless { connection.busy }) { attempt++ }
}

@Composable
internal fun ReadOnlyCode(
    title: String, subtitle: String, lines: List<String>?, syntax: String, close: () -> Unit,
    error: String? = null, follow: Boolean = false, retry: () -> Unit = {}
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = close,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn
        )
    ) {
        Column(Modifier.fillMaxSize().background(codeBackground).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(end = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад", tint = codeText)
                }
                Column(Modifier.weight(1f)) {
                    Text(title, color = codeText, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = codeMuted, fontSize = 13.sp)
                }
                Text("Только чтение", color = codeAccent, fontSize = 12.sp)
            }
            HorizontalDivider(color = codeMuted.copy(alpha = .2f))
            val content = lines
            when {
                content == null && !error.isNullOrBlank() -> {
                    Text(error, Modifier.padding(16.dp), color = codeText)
                    TextButton(onClick = retry) { Text("Повторить", color = codeAccent) }
                }
                content == null -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = codeAccent)
                content.isEmpty() -> Text("Код пуст", Modifier.padding(16.dp), color = codeMuted)
                else -> {
                    if (!error.isNullOrBlank()) TextButton(onClick = retry) { Text("Повторить", color = codeAccent) }
                    SourceLines(content, syntax, follow)
                }
            }
        }
    }
}

@Composable
private fun SourceLines(lines: List<String>, syntax: String, follow: Boolean) {
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(lines, follow) {
        if (follow && lines.isNotEmpty()) state.scrollToItem(lines.lastIndex)
    }
    val digits = lines.size.toString().length.coerceAtLeast(2)
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 22.sp)
    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxSize().background(Color(0xFF061426)),
        state = state, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp)
    ) {
        items(lines.size) { index ->
            val line = lines[index]
            Row(Modifier.fillMaxWidth()) {
                Text((index + 1).toString().padStart(digits), color = codeMuted, style = style)
                Spacer(Modifier.width(14.dp))
                val styled = remember(line, syntax) {
                    if (line.length > 4096) AnnotatedString(line) else highlight(line, syntax)
                }
                Text(styled, color = codeText, style = style, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun ColumnScope.CodeInput(code: TextFieldValue, language: String, requester: FocusRequester,
                                  update: (TextFieldValue) -> Unit) {
    val style = TextStyle(fontFamily = FontFamily.Monospace, color = codeText, fontSize = 14.sp, lineHeight = 22.sp)
    val transformation = remember(language) {
        VisualTransformation { TransformedText(highlight(it.text, language), OffsetMapping.Identity) }
    }
    val numbers = remember(code.text) { (1..(code.text.count { it == '\n' } + 1)).joinToString("\n") }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0B1322))) {
        val gutter = if (numbers.length < 290) 42.dp else 62.dp
        val width = (maxWidth - gutter).coerceAtLeast(1.dp)
        val height = maxHeight
        Row(Modifier.verticalScroll(rememberScrollState()).heightIn(min = height)) {
            Text(numbers, style = style, color = codeMuted, textAlign = TextAlign.End,
                modifier = Modifier.width(gutter).padding(top = 14.dp, end = 10.dp))
            Box(Modifier.width(width).horizontalScroll(rememberScrollState())) {
                BasicTextField(
                    value = code, onValueChange = update,
                    modifier = Modifier.widthIn(min = width).heightIn(min = height)
                        .focusRequester(requester).semantics { contentDescription = "Исходный код" }
                        .padding(start = 4.dp, top = 14.dp, end = 20.dp, bottom = 32.dp),
                    textStyle = style, cursorBrush = SolidColor(codeAccent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
                    visualTransformation = transformation
                )
            }
        }
    }
}

@Composable
internal fun RecordEditor(title: String, source: String, json: Boolean, close: () -> Unit, done: (String) -> Unit) {
    var code by remember { mutableStateOf(TextFieldValue(source)) }
    val requester = remember { FocusRequester() }
    HubWindow(close,secure = true) {
        Column(Modifier.fillMaxSize().background(codeBackground).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Отмена",tint = codeText) }
                Text(title,Modifier.weight(1f),color = codeText)
                TextButton(onClick = { done(code.text) }) { Text("Готово",color = codeAccent) }
            }
            CodeInput(code,if (json) "JSON" else "Текст",requester) { code = it }
        }
    }
}

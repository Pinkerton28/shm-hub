package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

internal const val chunkThreshold=128*1024
internal const val maxStorageBytes=16*1024*1024

internal fun splitEditorText(text:String,size:Int=8192):List<String> = buildList {
    require(size>=2)
    var start=0
    while (start<text.length) {
        var end=minOf(start+size,text.length)
        if (end<text.length && text[end-1].isHighSurrogate()) end--
        add(text.substring(start,end))
        start=end
    }
    if (isEmpty()) add("")
}

// Сверяем типы, значения и порядок элементов массива. Порядок полей объекта SHM может поменять.
internal fun storageJsonVersion(text:String):ByteArray {
    val reader=JsonReader(text.reader()).apply { strictness=Strictness.STRICT }
    val levels=mutableListOf<MessageDigest>()
    fun digest(depth:Int):ByteArray {
        require(depth<=64)
        if (depth==levels.size) levels.add(MessageDigest.getInstance("SHA-256"))
        val hash=levels[depth]
        hash.reset()
        hash.update(reader.peek().ordinal.toByte())
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) hash.update(digest(depth+1))
                reader.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                val fields=sortedMapOf<String,ByteArray>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val key=reader.nextName()
                    require(!fields.containsKey(key))
                    fields[key]=digest(depth+1)
                }
                reader.endObject()
                for ((key,value) in fields) {
                    hash.update(org.json.JSONObject.quote(key).toByteArray())
                    hash.update(value)
                }
            }
            JsonToken.STRING -> hash.update(reader.nextString().toByteArray())
            JsonToken.NUMBER -> {
                val n=reader.nextString().toBigDecimal()
                require(n.scale() in -1000..1000)
                hash.update(n.stripTrailingZeros().toString().toByteArray())
            }
            JsonToken.BOOLEAN -> hash.update(if (reader.nextBoolean()) 1.toByte() else 0.toByte())
            JsonToken.NULL -> reader.nextNull()
            else -> error("Ожидалось значение")
        }
        return hash.digest()
    }
    return try {
        require(text.toByteArray().size<=maxStorageBytes)
        digest(0).also { require(reader.peek()==JsonToken.END_DOCUMENT) }
    } catch (_:Exception) {
        throw IllegalArgumentException("Проверьте размер (до 16 МиБ) и JSON около ${reader.path.take(80)}")
    }
}

@Composable
internal fun LargeJsonField(source:String,done:(String)->Unit) {
    var editing by remember { mutableStateOf(false) }
    Group { Item("JSON данные","Редактировать по частям","${source.length} симв.") { editing=true } }
    if (!editing) return
    val scope=rememberCoroutineScope()
    val pages=remember { splitEditorText(source).toMutableStateList() }
    var page by remember { mutableIntStateOf(0) }
    var jump by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun close() { if (!checking) editing=false }
    HubWindow(::close,secure=true) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick=::close) { Text("Отмена") }
                    TextButton(enabled=!checking,onClick={
                        checking=true
                        val snapshot=pages.toList()
                        scope.launch {
                            val result=withContext(Dispatchers.Default) {
                                runCatching { snapshot.joinToString("").also { storageJsonVersion(it) } }
                            }
                            checking=false
                            result.onSuccess { done(it); editing=false }
                                .onFailure { error=it.message ?: "Проверьте JSON" }
                        }
                    }) { Text("Проверить и применить") }
                }
                if (error.isNotBlank()) Text(error,color=colors.error)
                if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={ page-- },enabled=page>0 && !checking) { Text("Назад") }
                    TextButton(onClick={ jump=true },enabled=!checking) { Text("Часть ${page+1} из ${pages.size}") }
                    TextButton(onClick={ page++ },enabled=page<pages.lastIndex && !checking) { Text("Далее") }
                }
                key(page) {
                    var value by remember { mutableStateOf(TextFieldValue(pages[page])) }
                    val focus=remember { androidx.compose.ui.focus.FocusRequester() }
                    CodeInput(value,"JSON",focus) { next ->
                        if (!checking) {
                            value=next
                            pages[page]=next.text
                            error=""
                        }
                    }
                }
            }
        }
    }
    if (jump) {
        var value by remember { mutableStateOf((page+1).toString()) }
        Form("Часть документа","Перейти",{ jump=false },{
            val next=requireNotNull(value.toIntOrNull()?.takeIf { it in 1..pages.size }) { "Проверьте номер" }
            page=next-1
            jump=false
        },bottom=true) { HubField(value,{ value=it.filter(Char::isDigit) },label="Номер части") }
    }
}

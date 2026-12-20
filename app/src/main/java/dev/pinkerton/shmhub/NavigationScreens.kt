package dev.pinkerton.shmhub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri

@Composable
internal fun UnknownPage(home:()->Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(26.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp,Alignment.CenterVertically)) {
        Text("404",style=MaterialTheme.typography.displayMedium,color=colors.primary)
        Text("Страница не найдена",style=MaterialTheme.typography.headlineSmall)
        Text("Страница перемещена, отключена или недоступна на этой панели.")
        HubAction(home,Modifier.fillMaxWidth()) { Text("Вернуться на главную") }
    }
}

@Composable
internal fun OpenUsers(users:Map<Long,String>,active:Long?,open:Open,close:(Set<Long>)->Unit) {
    val ids=users.keys.toList()
    val list=rememberLazyListState()
    LaunchedEffect(active,ids) {
        val index=ids.indexOf(active)
        if (index>=0) list.scrollToItem(index)
    }
    Row(Modifier.fillMaxWidth().padding(start=12.dp),verticalAlignment=Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f),state=list,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            items(ids,key={ it }) { id ->
                val selected=id==active
                Surface(shape=RoundedCornerShape(14.dp),color=if (selected) colors.primaryContainer else colors.surfaceVariant) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.clickable { open("user:$id") }.widthIn(max=155.dp)
                            .padding(start=12.dp,top=6.dp,bottom=6.dp)) {
                            Text(users[id].orEmpty().ifBlank { "Пользователь" },maxLines=1,overflow=TextOverflow.Ellipsis,
                                fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium)
                            Text("#$id",fontSize=12.sp,lineHeight=16.sp)
                        }
                        IconButton(onClick={ close(setOf(id)) }) {
                            Icon(Icons.Default.Close,"Закрыть пользователя #$id",Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        TextButton(onClick={ close(ids.toSet()) }) {
            Text("Закрыть все")
        }
    }
}

@Composable
private fun ExternalLink(label:String,url:String) {
    val context=LocalContext.current
    var error by remember { mutableStateOf(false) }
    Item(label,value="↗") {
        error=runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,url.toUri())) }.isFailure
    }
    if (error) Caption("Не удалось открыть ссылку")
}

@Composable
internal fun PanelMenu(connection:ShmConnection,open:Open) {
    var about by remember { mutableStateOf(false) }
    Group {
        Row(Modifier.fillMaxWidth().clickable { about=true }.padding(14.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            val logo=connection.companyLogo
            if (logo==null) Brand() else Image(logo.asImageBitmap(),"Логотип",Modifier.size(42.dp))
            Column(Modifier.weight(1f)) {
                Text(connection.companyName.ifBlank { "SHM" },fontWeight=FontWeight.SemiBold)
                Caption("Версии и подписка")
            }
            Icon(Icons.Default.Info,"О панели")
        }
        CardData(connection,0,0,fetch={ it.showsSwagger() }) { enabled ->
            if (enabled) Item(swaggerPage,icon=Icons.AutoMirrored.Filled.List) { open(swaggerPage) }
        }
    }
    if (about) HubOverlay("О панели",{ about=false },false,secure=true) {
        val context=LocalContext.current
        var copied by remember { mutableStateOf("") }
        val version=remember { context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            FieldRow("SHM Hub",version)
        }
        Caption(connection.server?.host.orEmpty())
        CardData(connection,0,0,fetch={ it.panelInfo() }) { info ->
            for ((label,item) in listOf("SHM Admin" to info.ui,"SHM" to info.backend)) {
                Group {
                    FieldRow(label,item?.version ?: "Нет данных")
                    if (item!=null) {
                        if (item.commit.isNotBlank()) FieldRow("Коммит",item.commit)
                        Item("Скопировать сведения о $label") {
                            copied=runCatching {
                                val text=joinInfo(label,item.version,item.commit)
                                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label,text))
                                "Скопировано"
                            }.getOrDefault("Ошибка копирования")
                        }
                    }
                }
            }
            if (copied.isNotBlank()) Caption(copied)
            Group { Item("Подписка SHM",info.subscription) { about=false; open(ReadSection.SUBSCRIPTION.route) } }
        }
        Group {
            ExternalLink("Спонсорство","https://docs.myshm.ru/docs/contribution/donation/")
            ExternalLink("Сообщество","https://t.me/shm_billing")
            ExternalLink("GitHub","https://github.com/danuk/shm")
        }
    }
}

@Composable
internal fun SwaggerScreen(connection:ShmConnection,searchRequested:Boolean,onFocused:()->Unit,home:()->Unit) {
    var admin by rememberSaveable { mutableStateOf(false) }
    var term by remember { mutableStateOf("") }
    val focus=remember { FocusRequester() }
    var revision by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    if (enabled==false) {
        UnknownPage(home)
        return
    }
    LaunchedEffect(searchRequested) {
        if (searchRequested) { focus.requestFocus(); onFocused() }
    }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            HubTab(!admin,{ admin=false },{ Text("Client API") })
            HubTab(admin,{ admin=true },{ Text("Admin API") })
            Spacer(Modifier.weight(1f))
            IconButton(onClick={ revision++ },enabled=!connection.busy) { Icon(Icons.Default.Refresh,"Обновить") }
        }
        HubField(term,{ term=it },Modifier.focusRequester(focus),placeholder={ Text("Метод, путь или описание") })
        CardData(connection,if (admin) 1L else 0L,revision,fetch={ api -> listOf(api.reference(admin)) }) { result ->
            val api=result.single()
            LaunchedEffect(api) { enabled=api!=null }
            if (api!=null) {
                val shown=remember(api,term) { api.filter(term) }
                var viewing by remember(api) { mutableStateOf<Pair<String,String>?>(null) }
                Caption(joinInfo(api.title,api.version,"Методов: ${shown.size}"))
                ExternalLink("Открыть в браузере",requireNotNull(connection.server).origin()+"/swagger/")
                LazyColumn(Modifier.fillMaxSize()) {
                    if (api.definitions!=null) item {
                        Item("Схемы и компоненты") { viewing="Схемы и компоненты" to api.definitions.toString(2) }
                    }
                    if (shown.isEmpty()) item { Caption("Ничего не найдено") }
                    items(shown,key={ it.method+" "+it.path }) { item ->
                        Item(item.method+" "+item.path,joinInfo(item.tag,item.summary)) {
                            viewing=item.method+" "+item.path to item.details.toString(2)
                        }
                        HorizontalDivider(color=colors.surfaceVariant)
                    }
                }
                viewing?.let { (title,text) ->
                    ReadOnlyCode(title,if (admin) "Admin API" else "Client API",remember(text) { text.lines() },"JSON",{ viewing=null })
                }
            }
        }
    }
}

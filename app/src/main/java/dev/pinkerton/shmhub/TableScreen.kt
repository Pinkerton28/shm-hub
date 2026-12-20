package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicBoolean

internal class GridState {
    var options by mutableStateOf(GridOptions())
    var seconds by mutableIntStateOf(0)
}

@Composable
internal fun TableButton(connection:ShmConnection,source:TableSource,open:Open,selectKey:((String)->Unit)?=null) {
    var showing by rememberSaveable(source) { mutableStateOf(false) }
    TextButton(onClick={ showing=true }) { Text("Таблица") }
    if (showing) HubWindow({ showing=false },secure=true) {
        Surface(Modifier.fillMaxSize()) {
            TableScreen(connection,source,open,{ showing=false }) { key ->
                showing=false
                selectKey?.invoke(key)
            }
        }
    }
}

@Composable
private fun TableScreen(connection:ShmConnection,source:TableSource,open:Open,close:()->Unit,
                        selectKey:(String)->Unit) {
    val state=remember(source) { connection.gridStates.getOrPut(source) { GridState() } }
    val prefs=LocalContext.current.getSharedPreferences("hub",0)
    val storageKey="table.${source.endpoint.name}"
    var layout by remember(source) { mutableStateOf(GridLayout.read(source.columns,prefs.getString(storageKey,null))) }
    val columns=remember(layout) { layout.order.filter { it in layout.visible }.map { key -> source.columns.first { it.key==key } } }
    val options=state.options
    var reload by remember { mutableIntStateOf(0) }
    var page by remember(options) { mutableStateOf<GridPage?>(null) }
    var error by remember(options) { mutableStateOf("") }
    var popup by remember { mutableStateOf("") }
    var record by remember { mutableStateOf<ClientRecord?>(null) }
    var quick by remember { mutableStateOf<Long?>(null) }
    var operation by remember { mutableStateOf<ProfileAction?>(null) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val horizontal=rememberScrollState()
    val vertical=rememberLazyListState()
    val paused=popup.isNotEmpty() || record!=null || quick!=null
    fun update(next:GridOptions) {
        state.options=next
        popup=""
        message=""
        reload++
    }
    LaunchedEffect(options) { vertical.scrollToItem(0) }
    LaunchedEffect(source,options,reload,lifecycle,state.seconds) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                snapshotFlow { connection.busy }.first { !it }
                loading=true
                var received=false
                val active=AtomicBoolean(true)
                try {
                    connection.loadGrid(source,options,active::get) { result ->
                        page=result
                        received=true
                    }
                    snapshotFlow { connection.busy }.first { !it }
                    if (!received) page=null
                    error=if (received) "" else connection.error.ifBlank { "Не удалось получить таблицу" }
                    if (received && options.offset>0 && page?.lines?.isEmpty()==true) {
                        val last=((requireNotNull(page).total-1).coerceAtLeast(0)/options.size)*options.size
                        if (last<options.offset) update(options.copy(offset=last))
                    }
                } finally {
                    active.set(false)
                    loading=false
                }
                if (state.seconds==0 || !received) break
                delay(state.seconds*1000L)
                snapshotFlow { record==null && quick==null && popup.isEmpty() && !vertical.isScrollInProgress && !horizontal.isScrollInProgress }.first { it }
            } while (true)
        }
    }
    val current=page
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=close) { Text("Назад") }
            Text(source.title,Modifier.weight(1f),fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
            TextButton(onClick={ reload++ },enabled=!loading) { Text("Обновить") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            TextButton(onClick={ popup="filters" }) { Text("Фильтры · ${options.filters.size}") }
            TextButton(onClick={ popup="columns" }) { Text("Колонки · ${columns.size}") }
            TextButton(onClick={ popup="sort" }) {
                Text(source.columns.find { it.key==options.sort }?.let { it.label+if(options.descending) " ↓" else " ↑" } ?: "Сортировка")
            }
            TextButton(onClick={ popup="timer" }) { Text(if(state.seconds==0) "Автообновление" else "Каждые ${state.seconds} с") }
            TextButton(onClick={
                layout=GridLayout.read(source.columns,null)
                prefs.edit { remove(storageKey) }
                state.seconds=0
                update(GridOptions())
            }) { Text("Сбросить все") }
        }
        if (source.fixed.isNotEmpty() || options.filters.isNotEmpty()) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically
        ) {
            source.fixed.forEach { (key,value) ->
                Caption("  ${source.columns.find { it.key==key }?.label ?: key} · $value  ")
            }
            options.filters.forEach { (key,value) ->
                TextButton(onClick={ update(options.copy(filters=options.filters-key,offset=0)) }) {
                    Text("${source.columns.first { it.key==key }.label} · ${value.take(24)} ×")
                }
            }
        }
        if (message.isNotBlank()) Caption(message)
        if (error.isNotBlank()) Text(error,Modifier.padding(horizontal=12.dp),color=colors.error)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth()) else Spacer(Modifier.height(4.dp))
        Column(Modifier.weight(1f).fillMaxWidth().horizontalScroll(horizontal)) {
            Row(Modifier.background(colors.surfaceVariant)) {
                if (source.endpoint==Endpoint.USERS) Spacer(Modifier.width(52.dp))
                for (col in columns) {
                    val icon=if (options.sort==col.key) (if (options.descending) " ↓" else " ↑") else ""
                    Box(Modifier.width((layout.widths[col.key] ?: 150).dp).height(54.dp)
                        .clickable(enabled=col.sortable) { update(options.order(col.key)) }.padding(horizontal=10.dp),
                        contentAlignment=Alignment.CenterStart) {
                        Text(col.label+icon,fontWeight=FontWeight.SemiBold,fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
                            color=if (icon.isNotEmpty()) colors.primary else colors.onSurface)
                    }
                }
            }
            if (current!=null) LazyColumn(Modifier.fillMaxHeight(),state=vertical) {
                if (current.lines.isEmpty()) item { Text("Нет данных",Modifier.padding(16.dp)) }
                itemsIndexed(current.lines) { index,line ->
                    Row(Modifier.background(if (index%2==0) colors.surface else colors.surfaceVariant.copy(alpha=.35f))
                        .clickable(enabled=!paused && !loading) {
                            when {
                                line.route!=null -> open(line.route)
                                line.record!=null -> record=line.record
                                line.configKey!=null -> selectKey(line.configKey)
                            }
                        },verticalAlignment=Alignment.CenterVertically) {
                        if (source.endpoint==Endpoint.USERS) {
                            val id=profileNumber(line.route.orEmpty())
                            TextButton(onClick={ quick=id },enabled=id!=null && !loading,
                                modifier=Modifier.width(52.dp),contentPadding=PaddingValues(0.dp)) {
                                Text("•••",Modifier.semantics { contentDescription="Действия пользователя #$id" })
                            }
                        }
                        for (col in columns) {
                            Box(Modifier.width((layout.widths[col.key] ?: 150).dp).height(58.dp).padding(horizontal=10.dp),
                                contentAlignment=Alignment.CenterStart) {
                                Text(line.cells[col.key].orEmpty().ifBlank { "·" },fontSize=14.sp,lineHeight=18.sp,
                                    maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                    HorizontalDivider(color=colors.surfaceVariant)
                }
            }
        }
        val total=current?.total ?: 0
        val last=(total-1).coerceAtLeast(0)/options.size
        val number=options.offset/options.size
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={ popup="size" }) { Text("${options.size} строк") }
            @Composable fun jump(label:String,to:Int) {
                TextButton(onClick={ update(options.copy(offset=to*options.size)) },
                    enabled=!loading && to in 0..last && to!=number,modifier=Modifier.width(48.dp),
                    contentPadding=PaddingValues(0.dp)) { Text(label,fontSize=19.sp) }
            }
            jump("«",0)
            jump("‹",number-1)
            TextButton(onClick={ popup="page" },enabled=last>0) { Text("${number+1} / ${last+1} · $total") }
            jump("›",number+1)
            jump("»",last)
        }
        when (popup) {
            "size" -> ChoiceSheet("Строк на странице",options.size,gridSizes,{ it.toString() },{ popup="" }) {
                update(options.copy(size=it,offset=0))
            }
            "timer" -> ChoiceSheet("Автообновление",state.seconds,gridTimers,{ if (it==0) "Выкл" else "$it сек" },{ popup="" }) {
                state.seconds=it
                popup=""
            }
            "page" -> {
                var value by remember { mutableStateOf((number+1).toString()) }
                Form("Страница","Перейти",{ popup="" },{
                    val n=requireNotNull(value.toIntOrNull()?.takeIf { it in 1..last+1 }) { "Проверьте номер страницы" }
                    update(options.copy(offset=(n-1)*options.size))
                },bottom=true) { HubField(value,{ value=it.filter(Char::isDigit) },label="От 1 до ${last+1}") }
            }
            "filters" -> GridFilters(source,options,{ popup="" },::update)
            "sort" -> {
                val keys=source.columns.filter { it.sortable }.associate { it.key to it.label }
                val choices=listOf("")+keys.keys.flatMap { listOf(it,"-$it") }
                ChoiceSheet("Сортировка",if (options.descending) "-${options.sort}" else options.sort,choices,{
                    if (it.isEmpty()) "По умолчанию" else keys.getValue(it.removePrefix("-"))+if(it.startsWith("-")) " ↓" else " ↑"
                },{ popup="" }) { update(options.copy(sort=it.removePrefix("-"),descending=it.startsWith("-"),offset=0)) }
            }
            "columns" -> GridColumns(source,layout,{ popup="" }) {
                layout=it
                prefs.edit { putString(storageKey,it.encode()) }
                popup=""
            }
        }
    }
    quick?.let { id ->
        fun dismiss() { operation=null; quick=null }
        val action=operation
        if (action==null) HubOverlay("Пользователь #$id",::dismiss,true,secure=true) {
            Group {
                Item("Профиль") { dismiss(); open("user:$id") }
                Item("Начислить платеж") { operation=ProfileAction.PAY }
                Item("Начислить бонус") { operation=ProfileAction.BONUS }
            }
        } else {
            var profile by remember(id) { mutableStateOf<UserProfile?>(null) }
            val user=profile
            if (user==null) HubOverlay(action.title,::dismiss,true,secure=true) {
                CardData(connection,id,0,fetch={ it.profile(id) }) { loaded ->
                    LaunchedEffect(loaded) { profile=loaded }
                }
            } else UserActionForm(connection,user,action,::dismiss) { result,_ ->
                message=result.message
                dismiss()
                reload++
            }
        }
    }
    record?.let { row ->
        ClientRecordScreen(connection,row,open,{ message=it; record=null; reload++ }) { record=null }
    }
}

@Composable
private fun GridFilters(source:TableSource,options:GridOptions,close:()->Unit,apply:(GridOptions)->Unit) {
    val draft=remember { mutableStateMapOf<String,String>().apply { putAll(options.filters) } }
    var exact by remember { mutableStateOf(options.exact) }
    Form("Фильтры","Применить",close,{
        val next=options.copy(filters=draft.mapValues { it.value.trim() }.filterValues { it.isNotBlank() },exact=exact,offset=0)
        next.parameters(source)
        apply(next)
    }) {
        Flag("Точное совпадение",exact) { exact=it }
        Caption("Условия применяются вместе. Для Settings, комментариев, Event, Response и значения конфигурации всегда ищется фрагмент.")
        if (source.fixed.isNotEmpty()) Caption("Условия исходного списка сохраняются. Чтобы изменить их, вернитесь назад.")
        TextButton(onClick={ draft.clear() }) { Text("Очистить все") }
        for (f in source.columns.filter { source.filterable(it.key) }) {
            val text=draft[f.key].orEmpty()
            val choices=source.choices(f.key)
            if (choices.isNotEmpty()) Pick(f.label,text,listOf("")+choices.keys,{ choices[it] ?: "Все" }) {
                if (it.isBlank()) draft.remove(f.key) else draft[f.key]=it
            } else HubField(text,{ draft[f.key]=it.take(128) },label=f.label,
                trailingIcon=if (text.isEmpty()) null else ({ TextButton(onClick={ draft.remove(f.key) }) { Text("×") } }))
        }
    }
}

@Composable
private fun GridColumns(source:TableSource,initial:GridLayout,close:()->Unit,apply:(GridLayout)->Unit) {
    var layout by remember { mutableStateOf(initial) }
    var width by remember { mutableStateOf("") }
    Form("Колонки","Применить",close,{
        require(layout.visible.isNotEmpty()) { "Оставьте хотя бы одну колонку" }
        apply(layout)
    }) {
        TextButton(onClick={ layout=GridLayout.read(source.columns,null) }) { Text("Сбросить настройки таблицы") }
        for ((i,k) in layout.order.withIndex()) key(k) {
            val title=source.columns.first { it.key==k }.label
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Flag(title,k in layout.visible) { on ->
                        layout=layout.copy(visible=if (on) layout.visible+k else layout.visible-k)
                    }
                }
                TextButton(onClick={ width=if (width==k) "" else k }) { Text("${layout.widths[k] ?: 150} dp") }
                for (step in listOf(-1,1)) TextButton(enabled=i+step in layout.order.indices,onClick={
                    layout=layout.copy(order=layout.order.toMutableList().apply { add(i+step,removeAt(i)) })
                },modifier=Modifier.width(44.dp),contentPadding=PaddingValues(0.dp)) { Text(if(step<0) "↑" else "↓") }
            }
            if (width==k) Slider(value=(layout.widths[k] ?: 150).toFloat(),valueRange=80f..400f,
                onValueChange={ layout=layout.copy(widths=layout.widths+(k to it.toInt())) })
        }
    }
}

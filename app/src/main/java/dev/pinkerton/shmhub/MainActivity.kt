package dev.pinkerton.shmhub

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.core.content.edit
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal enum class HubTheme(val label:String) {
    SYSTEM("Системная"), LIGHT("Светлая"), DARK("Темная");
    fun dark(system:Boolean) = if (this==SYSTEM) system else this==DARK
}

internal val LocalThemeChoice = staticCompositionLocalOf { HubTheme.SYSTEM to { _:HubTheme -> Unit } }

@Composable
internal fun ThemePicker() {
    val (choice,change) = LocalThemeChoice.current
    Pick("Тема",choice,HubTheme.entries,{ it.label },change)
}

class MainActivity : ComponentActivity() {
    private val connection by viewModels<ShmConnection>()

    override fun onStart() {
        super.onStart()
        connection.onForegrounded()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) connection.onBackgrounded()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs = remember { getSharedPreferences("hub",0) }
            var choice by remember { mutableStateOf(HubTheme.entries.find { it.name==prefs.getString("theme",null) } ?: HubTheme.SYSTEM) }
            val change:(HubTheme)->Unit = { value ->
                prefs.edit { putString("theme",value.name) }
                choice=value
            }
            val dark = choice.dark(isSystemInDarkTheme())
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window,window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val scheme = if (dark) darkColorScheme(
                primary = Color(0xFF96B4FF), background = Color(0xFF0F1727),
                surface = Color(0xFF141F32), surfaceVariant = Color(0xFF202F46),
                onSurfaceVariant = Color(0xFFB2BED2), onSurface = Color(0xFFF0F4FF)
            ) else lightColorScheme(
                primary = Color(0xFF2554BB), background = Color(0xFFF4F6FA),
                surface = Color.White, surfaceVariant = Color(0xFFE9EFFB),
                onSurfaceVariant = Color(0xFF52617A), onSurface = Color(0xFF11213C)
            )
            var liveHistory by rememberSaveable { mutableStateOf(homePage) }
            LaunchedEffect(connection.stage) {
                if (connection.stage == Stage.ADDRESS || connection.stage == Stage.DEMO) {
                    liveHistory = homePage
                }
            }
            DisposableEffect(connection.stage) {
                when (connection.stage) {
                    Stage.LOCKED, Stage.CHECK, Stage.GATE, Stage.LOGIN -> {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
                    }
                    Stage.READY -> {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
                    }
                    Stage.ADDRESS, Stage.DEMO -> {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(true)
                    }
                }
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
            }
            MaterialTheme(colorScheme = scheme) {
                CompositionLocalProvider(
                    LocalThemeChoice provides (choice to change),
                    LocalUnlockMode provides (connection.unlockMode to connection::changeUnlockMode)
                ) {
                    when (connection.stage) {
                        Stage.DEMO -> key("demo") { Hub(null, connection::disconnect) }
                        Stage.LOCKED -> LockScreen(onUnlock = connection::unlock, onForget = connection::disconnect)
                        Stage.READY -> key("live") {
                            Hub(connection, connection::disconnect, liveHistory) { liveHistory = it }
                        }
                        else -> ShmScreen(connection)
                    }
                }
            }
        }
    }
}

typealias Open = (String) -> Unit
val colors @Composable get() = MaterialTheme.colorScheme

@Composable
fun Brand() {
    Box(Modifier.size(37.dp).clip(RoundedCornerShape(28)).background(colorResource(R.color.hub_ink)), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.hub_mark), null, Modifier.requiredSize(55.5.dp))
    }
}

@Composable
private fun Hub(
    connection: ShmConnection?,
    connect: () -> Unit,
    externalHistory: String? = null,
    onHistoryChange: ((String) -> Unit)? = null
) {
    val live = connection != null
    if (connection!=null) DownloadHost(connection)
    var exit by remember { mutableStateOf(false) }
    val prefs = LocalContext.current.getSharedPreferences("hub", 0)
    var panel by remember { mutableStateOf(prefs.getString("panel", "")!!.split('|').panelOrDefault()) }
    var localHistory by rememberSaveable { mutableStateOf(homePage) }
    val history = externalHistory ?: localHistory
    val setHistory: (String) -> Unit = { next ->
        if (onHistoryChange != null) onHistoryChange(next) else localHistory = next
    }
    var searchRequested by remember { mutableStateOf(false) }
    val savedPages = rememberSaveableStateHolder()
    val screen = history.substringAfterLast('|')
    val page = if (live) screen.substringAfter('>') else screen
    val origin = if (live) screen.substringBefore('>', "") else ""
    val owner = if (origin.startsWith("user:") || origin.startsWith("service:"))
        origin.substringAfterLast(':').toLongOrNull() else null
    val service = BillingTarget.parse(origin)?.takeIf { it.kind == CardKind.SERVICE }
    val card = if (live) BillingTarget.parse(page) else null
    val task = if (live) TaskTarget.parse(page) else null
    val accessId = if (live && page.startsWith("user-group:"))
        page.substringAfter(':').toLongOrNull()?.takeIf { it > 0 } else null
    val server = if (live) ServerTarget.parse(page) else null
    val paths = remember { mutableMapOf<String, SectionNavigation>() }
    SideEffect { paths.keys.retainAll(history.split('|').toSet()) }
    val valid = !live || isHubRoute(screen)
    val profile = live && profileNumber(page)!=null
    var revision by remember(screen) { mutableIntStateOf(0) }
    val hasBack = history.contains('|')
    val open: Open = { target ->
        val path = history.split('|')
        val existing = path.indexOf(target)
        setHistory(if (existing < 0) "$history|$target" else path.take(existing + 1).joinToString("|"))
    }
    fun closeUsers(ids:Set<Long>) {
        val session = connection ?: return
        ids.forEach { session.openUsers.remove(it) }
        setHistory(withoutProfiles(history,ids))
    }
    val back: () -> Unit = { setHistory(history.substringBeforeLast('|', homePage)) }
    BackHandler(hasBack, back)
    val title = when {
        !valid -> "404"
        accessId != null -> "Группа #$accessId"
        task != null -> task.title
        server != null -> server.title
        card != null -> card.title
        service != null && page == servicesPage -> "Дочерние услуги"
        page.startsWith("user:") -> "Пользователь #"+page.substringAfter(':')
        page.startsWith("account:") -> "Аккаунт"
        page.startsWith("owned:") -> "Аккаунты"
        page.startsWith("payment:") -> "Просмотр платежа"
        page.startsWith("event:") -> "Событие #" + page.substringAfter(':')
        page == libraryPage -> "Библиотека шаблонов"
        page.startsWith("local:") -> "Локальные"
        page.startsWith("published:") -> "SHM Cloud"
        page == eventsPage -> "События услуг"
        page.startsWith("tariff:") -> "Услуга #" + page.substringAfter(':')
        page.startsWith("service:") -> "Услуга #" + page.substringAfter(':')
        page.startsWith("withdrawal:") -> "Списание #" + page.substringAfter(':')
        page.startsWith("job:") -> "Задача #"+page.substringAfter(':')
        page == homePage -> "SHM Hub"
        page == profilesPage -> usersPage
        else -> page.substringAfterLast('/')
    }
    val searchTitle = when (page) {
        swaggerPage -> "Поиск по документации"
        libraryPage -> "Поиск шаблонов"
        catalogPage -> "Поиск услуг"
        eventsPage -> "Поиск событий"
        payPage -> "Поиск платежей"
        servicesPage -> "Поиск услуг"
        withdrawalsPage -> "Поиск списаний"
        else -> "Поиск пользователей"
    }
    val current = panelSelection(page, panel)
    Scaffold(
        containerColor = colors.background,
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp).height(62.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (hasBack) IconButton(onClick = {
                    val navigation = if (page == libraryPage) connection?.library else paths[screen]
                    if (navigation?.back() != true) back()
                }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                else Box(Modifier.padding(horizontal = 6.dp)) { Brand() }
                Text(title, Modifier.padding(start = 5.dp).weight(1f), fontSize = 21.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!live) Text("Демо",
                    Modifier.clip(CircleShape).clickable(onClick = connect).background(colors.surfaceVariant)
                        .padding(horizontal = 10.dp, vertical = 5.dp), color = colors.primary,
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                if (!valid) Spacer(Modifier.width(8.dp))
                else if (profile || owner != null || card != null || server != null || task != null || accessId != null) {
                    IconButton(onClick = { revision++ }, enabled = connection?.busy == false) {
                        Icon(Icons.Default.Refresh, "Обновить")
                    }
                } else IconButton(onClick = {
                    if (page == menuPage) open(panelPage)
                    else {
                        searchRequested = true
                        val searchable = if (live) listOf(usersPage, profilesPage, payPage)
                            else listOf(usersPage, profilesPage, payPage, servicesPage, withdrawalsPage, catalogPage, eventsPage, libraryPage)
                        if (page != swaggerPage && page !in searchable && !(live && remoteSection(page) != null)) open(profilesPage)
                    }
                }) {
                    if (page == menuPage) Icon(pageIcon(panelPage), panelPage)
                    else Icon(Icons.Default.Search, if (live && remoteSection(page) != null) "Поиск в разделе" else searchTitle)
                }
            }
        },
        bottomBar = {
            Surface(color = colors.surface) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 7.dp)) {
                    (panel + menuPage).forEach { route ->
                        val active = route == current
                        val label = panelLabel(route)
                        val enabled = !live || route in connectedRoutes
                        val ink = when {
                            !enabled -> colors.onSurfaceVariant.copy(alpha = .46f)
                            active -> colors.primary
                            else -> colors.onSurfaceVariant
                        }
                        Column(Modifier.weight(if (label.length >= 10) 1.36f else 1f)
                            .selectableTab(active, enabled) {
                                setHistory(if (route == homePage) homePage else "$homePage|$route")
                            }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(52.dp, 30.dp).clip(CircleShape)
                                .background(if (active) colors.surfaceVariant else Color.Transparent),
                                contentAlignment = Alignment.Center) {
                                Icon(pageIcon(route), null, tint = ink)
                            }
                            BasicText(
                                text = label,
                                modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                                style = TextStyle(color = ink, fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center, lineHeight = 14.sp),
                                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 11.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding()) {
            if (connection!=null) DownloadIndicator(connection.downloads)
            if (connection!=null && connection.openUsers.isNotEmpty() &&
                (profile || owner!=null || page in setOf(menuPage,usersPage,profilesPage))) {
                OpenUsers(connection.openUsers,profileNumber(page) ?: owner,open,::closeUsers)
            }
            savedPages.SaveableStateProvider(if (live) "live:$screen" else "demo:${demo.cloud.user}:$page") {
                if (!valid) UnknownPage { setHistory(homePage) }
                else if (page==swaggerPage && connection!=null)
                    SwaggerScreen(connection,searchRequested,{ searchRequested=false }) { setHistory(homePage) }
                else if (page == panelPage) Panel(panel) { next ->
                    panel = next
                    prefs.edit { putString("panel", next.joinToString("|")) }
                } else if (page == menuPage) {
                    HubMenu(open, connection, connect) { exit = true }
                } else if (connection != null) {
                    if (accessId != null) UserGroupScreen(connection, accessId, revision)
                    else if (task != null) TaskScreen(connection, task, revision, open)
                    else if (server != null) ServerScreen(connection, server, revision, open)
                    else if (card != null) BillingScreen(connection, card, revision, open)
                    else {
                        val navigation = remoteSection(page)?.takeUnless { it == ReadSection.TEMPLATES }?.let {
                            paths.getOrPut(screen) {
                                val query = when {
                                    origin.startsWith("queue:") && it in listOf(ReadSection.JOBS, ReadSection.ARCHIVE) ->
                                        ReadQuery(it, "queue_id", origin.substringAfter(':'))
                                    origin.startsWith("plan:") && it == ReadSection.SERVICES ->
                                        ReadQuery(it, "service_id", origin.substringAfter(':'))
                                    origin.startsWith("group:") && it in listOf(ReadSection.SERVERS, ReadSection.EVENTS) ->
                                        ReadQuery(it, "server_gid", origin.substringAfter(':'))
                                    origin.startsWith("identity:") && it == ReadSection.SERVERS ->
                                        ReadQuery(it, "key_id", origin.substringAfter(':'))
                                    origin.startsWith("group:") && it == ReadSection.SERVER_GROUPS ->
                                        ReadQuery(it, "group_id", origin.substringAfter(':'))
                                    else -> initialQuery(it, owner, service)
                                }
                                SectionNavigation(query)
                            }
                        }
                        ShmData(connection, page, open, searchRequested, owner, revision, navigation,
                            deleted = {
                                profileNumber(page)?.let { connection.openUsers.remove(it) }
                                setHistory("$homePage|$profilesPage")
                            }) { searchRequested = false }
                    }
                } else Pages(page, open, searchRequested) { searchRequested = false }
            }
        }
    }
    if (exit && connection != null) Form("Выйти из SHM?", "Выйти", { exit = false }, {
        require(!connection.busy) { "Дождитесь завершения текущего запроса" }
        exit = false
        connection.logout()
    }, bottom = true) {
        Text("Приложение удалит вход на устройстве и запросит завершение этой сессии SHM. Сессия Tinyauth на сервере сохранится.")
    }
}

private fun Modifier.selectableTab(active: Boolean, enabled: Boolean, click: () -> Unit) =
    semantics { selected = active }.clickable(enabled = enabled, role = Role.Tab, onClick = click)

@Composable
fun Panel(panel: List<String>, change: (List<String>) -> Unit) {
    var slot by rememberSaveable { mutableIntStateOf(-1) }
    val latest by rememberUpdatedState(panel)
    var dragging by remember { mutableIntStateOf(-1) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
        Caption("Удерживайте значок слева для перемещения. Нажмите на название, чтобы заменить раздел.")
        Spacer(Modifier.height(16.dp))
        Group {
            panel.forEachIndexed { index, target ->
                Row(Modifier.fillMaxWidth().height(70.dp)
                    .background(if (dragging == index) colors.surfaceVariant else colors.surface),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).semantics {
                        contentDescription = "Переместить $target"
                        customActions = listOf(-1, 1).mapNotNull { dir ->
                            val other = index + dir
                            if (other !in panel.indices) null else CustomAccessibilityAction(
                                if (dir < 0) "Выше" else "Ниже") {
                                change(panel.replaceSlot(index, panel[other])); true
                            }
                        }
                    }.pointerInput(index) {
                        var y = 0f
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragging = index; y = 0f },
                            onDragEnd = { dragging = -1 }, onDragCancel = { dragging = -1 }
                        ) { event, amount ->
                            event.consume()
                            y += amount.y
                            val next = (index + kotlin.math.round(y / 70.dp.toPx()).toInt()).coerceIn(0, 3)
                            if (next != dragging && dragging in 0..3) {
                                val list = latest.toMutableList()
                                list.add(next, list.removeAt(dragging))
                                change(list)
                                dragging = next
                            }
                        }
                    }, contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_grip_vertical), null, tint = colors.onSurfaceVariant)
                    }
                    Row(Modifier.weight(1f).fillMaxHeight().clickable { slot = index }.padding(end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(pageIcon(target), null, Modifier.size(22.dp), tint = colors.primary)
                        Spacer(Modifier.width(10.dp))
                        Text(target.replace("/", " / "), Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                    }
                }
            }
            Item(menuPage, icon = Icons.Default.Lock)
        }
        TextButton(onClick = { change(defaultPanel) }) { Text("Восстановить стандартную панель") }
    }
    if (slot >= 0) ChoiceSheet(
        title = "Выберите раздел", value = panel[slot], choices = destinations,
        name = { it.replace("/", " / ") }, close = { slot = -1 },
        leading = { Icon(pageIcon(it), null, Modifier.size(22.dp), tint = colors.primary) }
    ) { change(panel.replaceSlot(slot, it)) }
}

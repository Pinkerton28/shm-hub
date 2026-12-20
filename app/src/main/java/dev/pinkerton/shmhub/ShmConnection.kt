package dev.pinkerton.shmhub

import okhttp3.HttpUrl
import androidx.compose.runtime.*
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import javax.net.ssl.SSLException

internal enum class Stage { ADDRESS, DEMO, LOCKED, CHECK, GATE, LOGIN, READY }
internal enum class ReadPage(val title: String) {
    HOME("Главная"), USERS("Пользователи"), PAYMENTS("Платежи")
}

internal class ShmConnection(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
    internal val downloads = DownloadCenter(application,viewModelScope,::onDownloaded) {
        disconnect()
        error="Для обновления данных войдите снова."
    }
    internal val library = SectionNavigation(ReadQuery(ReadSection.TEMPLATES))
    private var gateExpires = 0L
    var keepSession by mutableStateOf(false)
        private set
    var unlockMode by mutableStateOf(loadUnlockMode(application))
        private set
    var passkeyEnabled by mutableStateOf(false)
        private set

    var keycloakEnabled by mutableStateOf(false)
        private set
    var companyName by mutableStateOf("")
        private set
    var companyLogo by mutableStateOf<android.graphics.Bitmap?>(null)
        private set

    private suspend fun prepareLogin(admin:HttpUrl) {
        val info = withContext(Dispatchers.IO) { ShmApi(admin,gate).checkGate() }
        passkeyEnabled = info.passkey
        keycloakEnabled = info.keycloak
        companyName = info.company
        companyLogo = if (info.logo.isBlank()) null else withContext(Dispatchers.IO) {
            runCatching { GateClient(admin,admin).logo(info.logo,gate) }.getOrNull()
        }
    }

    fun keycloakGate() = if (stage == Stage.LOGIN && keycloakEnabled) gate else ""

    fun finishKeycloak(admin:HttpUrl,credential:String?) {
        if (busy || stage!=Stage.LOGIN || server!=admin || !keycloakEnabled) return
        if (credential.isNullOrBlank()) {
            error="Не удалось завершить вход через Keycloak. Повторите попытку."
            return
        }
        perform {
            val api = ShmApi(admin,gate,credential)
            val allowed = withContext(Dispatchers.IO) {
                if (api.isKeycloakAdmin()) true else { api.logout(); false }
            }
            if (!allowed) throw ConnectionIssue.Failure("Учетная запись не является администратором")
            acceptLogin(LoginResult.Session(credential))
        }
    }

    fun rememberLogin(keep: Boolean) {
        if (busy || stage !in listOf(Stage.GATE, Stage.LOGIN)) return
        keepSession = keep
        if (!keep) clearSavedLogin()
    }

    private fun clearSavedLogin() {
        if (runCatching { store.clear() }.isFailure) error = "Не удалось удалить сохраненный вход."
    }

    var background by mutableStateOf<android.graphics.Bitmap?>(null)
        private set
    var address by mutableStateOf("")
    var server by mutableStateOf<HttpUrl?>(null)
        private set
    var external by mutableStateOf<HttpUrl?>(null)
        private set
    private var pendingGate: String? = null
    var stage by mutableStateOf(Stage.ADDRESS)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var otp by mutableStateOf(false)
        private set
    var overview by mutableStateOf<Overview?>(null)
        private set
    var users by mutableStateOf<Batch<ShmUser>?>(null)
        private set
    var payments by mutableStateOf<Batch<ShmPayment>?>(null)
        private set
    var userSearch by mutableStateOf("")
    var paySearch by mutableStateOf("")
    var byUser by mutableStateOf(true)
    var userOffset by mutableIntStateOf(0)
        private set
    var payOffset by mutableIntStateOf(0)
        private set
    var recent by mutableStateOf<List<ShmPayment>>(emptyList())
        private set
    var updated by mutableStateOf("")
        private set
    private var gate = ""
    private var session: String? = null
    private var job: Job? = null
    private var backgroundedAt: Long? = null

    init {
        if (store.hasSaved() && unlockMode.enabled && canUnlockDevice(application)) {
            keepSession = true
            stage = Stage.LOCKED
        } else {
            restoreSavedSession()
        }
    }

    private fun restoreSavedSession() {
        stage = Stage.CHECK
        perform {
            val saved = try {
                withContext(Dispatchers.IO) { store.read() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                disconnect()
                error = "Не удалось восстановить вход. Войдите заново."
                return@perform
            }
            if (saved?.session == null) {
                downloads.clearOrphans()
                runCatching { clearIsolatedWebProfiles() }
            }
            if (saved == null) {
                stage = Stage.ADDRESS
                return@perform
            }
            keepSession = true
            server = saved.admin
            address = saved.admin.origin()
            external = saved.provider
            gate = saved.activeCookie(System.currentTimeMillis())
            gateExpires = saved.expires
            session = saved.session
            resumeLogin(saved.admin)
        }
    }

    fun unlock() {
        if (stage != Stage.LOCKED) return
        backgroundedAt = null
        if (session != null && server != null) {
            stage = Stage.READY
        } else {
            restoreSavedSession()
        }
    }

    fun changeUnlockMode(mode: UnlockMode) {
        unlockMode = mode
        saveUnlockMode(getApplication(), mode)
        if (!mode.enabled || mode.timeoutMs == null) {
            backgroundedAt = null
        }
    }

    fun lockNow() {
        if (stage == Stage.READY && keepSession && unlockMode.enabled && canUnlockDevice(getApplication())) {
            backgroundedAt = null
            stage = Stage.LOCKED
        }
    }

    fun onBackgrounded(nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        if (stage == Stage.READY && keepSession && unlockMode.timeoutMs != null) {
            backgroundedAt = nowMs
        }
    }

    fun onForegrounded(nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        val since = backgroundedAt
        backgroundedAt = null
        if (stage == Stage.READY && keepSession && shouldRelock(since, nowMs, unlockMode) && canUnlockDevice(getApplication())) {
            stage = Stage.LOCKED
        }
    }

    private suspend fun persist() {
        if (!keepSession) return
        val admin = server ?: return
        val saved = SavedSession(admin, external, gate, gateExpires, session)
        val revision = store.revision()
        try {
            withContext(Dispatchers.IO) { store.save(saved, revision) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            runCatching { store.clear() }
            error = "Не удалось сохранить вход на устройстве."
        }
    }

    private suspend fun resumeLogin(admin: HttpUrl) {
        val cookie = gate
        try {
            if (cookie.isEmpty()) withContext(Dispatchers.IO) { GateClient.probePanel(admin) }
            prepareLogin(admin)
        } catch (e: ConnectionIssue.Gate) {
            if (external != null && external != e.origin) throw e
            val provider = GateClient(admin, e.origin)
            val image = withContext(Dispatchers.IO) { provider.verify() }
            if (image != null) {
                background = withContext(Dispatchers.IO) { runCatching { provider.background(image) }.getOrNull() }
            }
            throw e
        }
        if (session == null) stage = Stage.LOGIN else refreshData()
    }

    internal val openUsers = mutableStateMapOf<Long,String>()
    internal val gridStates = mutableMapOf<TableSource,GridState>()
    internal val diagramDrafts = mutableStateMapOf<String,LayoutDraft>()
    internal val diagramHidden = mutableStateListOf<String>()
    internal var diagramEvent by mutableStateOf("")
    internal val newDrafts = mutableStateMapOf<String,Pair<String,Document>>()
    internal val templateDrafts = mutableStateMapOf<String,Pair<String,Document>>()
    internal val openTemplates = mutableStateListOf<String>()
    private fun clearData() {
        downloads.forget()
        openUsers.clear()
        gridStates.clear()
        diagramDrafts.clear()
        diagramHidden.clear()
        diagramEvent = ""
        templateDrafts.clear()
        newDrafts.clear()
        openTemplates.clear()
        clearOverview()
    }

    private fun clearOverview() {
        overview = null
        payments = null
        users = null
        userSearch = ""
        paySearch = ""
        userOffset = 0
        payOffset = 0
        byUser = true
        recent = emptyList()
        updated = ""
    }

    fun logout() {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server),gate,session)
        disconnect()
        busy = true
        job = viewModelScope.launch {
            try {
                val confirmed = withContext(Dispatchers.IO) { api.logout() }
                if (!confirmed) error = joinInfo(error,"Отзыв сессии на сервере SHM не подтвержден. Она может оставаться активной.")
            } finally {
                if (isActive) busy = false
            }
        }
    }

    fun disconnect() {
        library.reset()
        job?.cancel()
        job = null
        backgroundedAt = null
        busy = false
        gateExpires = 0L
        keepSession = false
        passkeyEnabled = false
        keycloakEnabled = false
        companyName = ""
        companyLogo = null
        error = ""
        clearSavedLogin()
        clearData()
        runCatching { clearIsolatedWebProfiles() }
        session = null
        gate = ""
        otp = false
        background = null
        external = null
        pendingGate = null
        server = null
        stage = Stage.ADDRESS
    }

    private fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        job = viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ConnectionIssue.Gate) {
                library.reset()
                clearData()
                val previous = external
                gate = ""
                gateExpires = 0L
                pendingGate = null
                otp = false
                if (previous != e.origin && (previous != null || stage != Stage.CHECK)) {
                    disconnect()
                    error = "Адрес Tinyauth изменился. Проверьте адрес панели."
                } else {
                    external = e.origin
                    stage = Stage.GATE
                    if (previous != null) {
                        error = "Требуется повторный вход в Tinyauth."
                        persist()
                    }
                }
            } catch (e: ConnectionIssue.SignIn) {
                library.reset()
                clearData()
                session = null
                otp = false
                stage = Stage.LOGIN
                error = "Сессия SHM закончилась. Войдите снова."
                persist()
            } catch (e: ConnectionIssue.Failure) {
                error = e.reason
            } catch (_: SSLException) {
                error = "Ошибка проверки сертификата. Подключение остановлено."
            } catch (_: java.io.IOException) {
                error = "Сервер не ответил. Проверьте подключение."
            } catch (_: Exception) {
                error = "Не удалось прочитать ответ SHM."
            } finally {
                if (isActive) busy = false
            }
        }
    }

    fun demoMode() {
        disconnect()
        stage = Stage.DEMO
    }

    fun start() {
        if (busy) return
        val admin = try {
            serverAddress(address)
        } catch (e: IllegalArgumentException) {
            error = e.message.orEmpty()
            return
        }
        if (server != null && server != admin) disconnect()
        server = admin
        address = admin.origin()
        stage = Stage.CHECK
        perform { resumeLogin(admin) }
    }

    fun gateLogin(login: String, password: String, code: String) {
        if (stage != Stage.GATE || busy) return
        val admin = server ?: return
        val authServer = external ?: return
        val pending = pendingGate
        if (pending == null && (login.isBlank() || password.isEmpty())) return
        if (pending != null && code.isBlank()) return
        perform {
            val result = withContext(Dispatchers.IO) {
                GateClient(admin, authServer).authenticate(login.trim(), password, code.trim(), pending)
            }
            if (result.pending) {
                pendingGate = result.cookie
                otp = true
            } else {
                pendingGate = null
                otp = false
                gate = result.cookie
                gateExpires = result.expires
                prepareLogin(admin)
                persist()
                if (session == null) stage = Stage.LOGIN else {
                    stage = Stage.CHECK
                    refreshData()
                }
            }
        }
    }

    fun signInWithKey(select: suspend (String) -> String?) {
        if (stage != Stage.LOGIN || busy || !passkeyEnabled || otp) return
        val api = ShmApi(requireNotNull(server), gate)
        perform {
            val options = withContext(Dispatchers.IO) { api.options() }
            val assertion = select(options) ?: return@perform
            val result = withContext(Dispatchers.IO) { api.authenticateKey(assertion) }
            acceptLogin(result)
        }
    }

    private suspend fun acceptLogin(result: LoginResult.Session) {
        val api = ShmApi(requireNotNull(server), gate, result.id)
        val first = withContext(Dispatchers.IO) { api.users() }
        session = result.id
        otp = false
        persist()
        refreshData(first)
    }

    fun signIn(login: String, password: String, code: String) {
        if (stage != Stage.LOGIN || busy || login.isBlank() || password.isEmpty()) return
        val api = ShmApi(requireNotNull(server), gate)
        perform {
            when (val result = withContext(Dispatchers.IO) { api.login(login.trim(), password, code.trim()) }) {
                LoginResult.Otp -> otp = true
                is LoginResult.Session -> acceptLogin(result)
            }
        }
    }

    private fun timestamp() {
        updated = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    }

    private suspend fun cachedPayments(search:String,owner:Boolean,offset:Int):Batch<ShmPayment>? {
        val id=search.toLongOrNull()
        if (id==null && search.isNotBlank()) return null
        val data=downloads.local(DownloadPart.PAYMENTS,offset,match=if (id==null) null else { row ->
            row.taskId(if (owner) "user_id" else "id")==id
        }) ?: return null
        return Batch(data.objects("data").map { it.payment() },data.getInt("items"))
    }

    private suspend fun cachedUsers(search:String,offset:Int):Batch<ShmUser>? {
        val data=downloads.local(DownloadPart.USERS,offset,match=if (search.isBlank()) null else { row ->
            if (search.toLongOrNull()!=null) row.field("user_id")==search
            else row.field("full_name").contains(search,true) || row.field("login").contains(search,true)
        }) ?: return null
        return Batch(data.objects("data").map(::downloadedUser),data.getInt("items"))
    }

    private suspend fun onDownloaded(part:DownloadPart) {
        if (stage!=Stage.READY) return
        when (part) {
            DownloadPart.HOME -> {
                val data=downloads.local(part) ?: return
                val home=HomeCopy.read(data.getJSONArray("data").getJSONObject(0))
                overview=home.report
                recent=home.recent
                updated=savedTime(data.getLong("savedAt"))
            }
            DownloadPart.PAYMENTS -> if (paySearch.isBlank() && payOffset==0) {
                val data=cachedPayments("",true,0) ?: return
                if (paySearch.isBlank() && payOffset==0) {
                    payments=data
                    recent=data.rows.take(3)
                }
            }
            DownloadPart.USERS -> if (userSearch.isBlank() && userOffset==0) {
                val data=cachedUsers("",0) ?: return
                if (userSearch.isBlank() && userOffset==0) users=data
            }
            else -> Unit
        }
    }

    private suspend fun refreshData(initial: Batch<ShmUser>? = null) {
        val admin=requireNotNull(server)
        val api = ShmApi(admin, gate, session)
        val opening=stage!=Stage.READY
        // Сначала проверяем действующий доступ администратора, затем показываем его копию.
        val first = initial ?: withContext(Dispatchers.IO) { api.users() }
        if (opening) {
            downloads.open(api,admin.origin(),requireNotNull(session),keepSession)
            onStartCopies()
        }
        users = first
        userSearch=""
        userOffset=0
        stage = Stage.READY
        if (!opening || payments==null) {
            payments = withContext(Dispatchers.IO) { api.payments() }
            paySearch=""
            payOffset=0
            recent=payments?.rows.orEmpty().take(3)
        }
        if (!opening || overview==null) {
            overview = withContext(Dispatchers.IO) { api.overview(first.total) }
            timestamp()
        }
        if (!opening) downloads.refresh(setOf(DownloadPart.HOME,DownloadPart.USERS,DownloadPart.PAYMENTS))
    }

    private suspend fun onStartCopies() {
        val home=downloads.local(DownloadPart.HOME)
        if (home!=null) {
            val value=HomeCopy.read(home.getJSONArray("data").getJSONObject(0))
            overview=value.report
            recent=value.recent
            updated=savedTime(home.getLong("savedAt"))
        }
        payments=cachedPayments("",true,0)
        if (home==null) recent=payments?.rows?.take(3).orEmpty()
    }

    fun refresh(tab: ReadPage, offset: Int = 0) {
        if (stage != Stage.READY || busy || offset < 0) return
        val api = ShmApi(requireNotNull(server), gate, session)
        val query = userSearch.trim().removePrefix("#")
        val digits = paySearch
        val useUser = byUser
        perform {
            when (tab) {
                ReadPage.HOME -> refreshData()
                ReadPage.USERS -> {
                    val cached=cachedUsers(query,offset)
                    if (cached!=null) {
                        users=cached
                        userOffset=offset
                    }
                    if (cached==null || query.isNotBlank() && query.toLongOrNull()==null) users = withContext(Dispatchers.IO) { api.users(query, offset) }
                    userOffset = offset
                }
                ReadPage.PAYMENTS -> {
                    payments = cachedPayments(digits,useUser,offset)
                        ?: withContext(Dispatchers.IO) { api.payments(digits, useUser, offset) }
                    payOffset = offset
                }
            }
        }
    }

    fun loadSource(ref: SourceRef, loaded: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.source(ref) }
            loaded(result)
        }
    }

    fun loadSection(query: ReadQuery, refreshAnalytics:Boolean=false, loaded: (ReadResult) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val cached = downloads.section(query)
            val result = cached ?: withContext(Dispatchers.IO) { api.browse(query,refreshAnalytics) }
            loaded(result)
        }
    }

    fun updateCloud(change:CloudChange,complete:(String)->Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server),gate,session)
        perform {
            val result = withContext(Dispatchers.IO) { api.cloud().apply(change) }
            complete(result)
            timestamp()
        }
    }

    fun updateDiagram(change:DiagramChange,complete:(String)->Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server),gate,session)
        perform {
            val result = withContext(Dispatchers.IO) { api.diagram().apply(change) }
            if (change.action == DiagramAction.SAVE) diagramDrafts.remove(change.event)
            complete(result)
            timestamp()
        }
    }

    fun updateTemplate(change:TemplateChange,complete:(String)->Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server),gate,session)
        perform {
            if (change.action == TemplateAction.RENAME && change.target in templateDrafts)
                throw ConnectionIssue.Failure("Под этим именем уже есть черновик. Выберите другое имя.")
            val result = withContext(Dispatchers.IO) { api.templates().apply(change) }
            if (change.action == TemplateAction.RENAME)
                moveTemplateState(requireNotNull(change.original),change.target,templateDrafts,openTemplates)
            downloads.changed(DownloadPart.TEMPLATES)
            complete(result)
            timestamp()
        }
    }

    fun updateAdmin(change:AdminChange,register:suspend (String)->org.json.JSONObject,complete:(String)->Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server),gate,session)
        perform {
            val proof = if (change.action == AdminAction.REGISTER)
                register(withContext(Dispatchers.IO) { api.registerOptions() }) else null
            val result = withContext(Dispatchers.IO) { api.adminActions().apply(change,proof) }
            complete(result)
            timestamp()
        }
    }

    fun updatePeople(change: PeopleChange, complete: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.people().apply(change) }
            downloads.changed(DownloadPart.USERS,DownloadPart.HOME)
            complete(result)
            if (change.kind == PeopleKind.USER || change.kind == PeopleKind.ACCOUNT) {
                val search = userSearch.trim().removePrefix("#")
                if (change.kind == PeopleKind.USER) userOffset = 0
                users = withContext(Dispatchers.IO) { api.users(search,userOffset) }
            }
            timestamp()
        }
    }

    fun updateTask(change: TaskChange, complete: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.tasks().apply(change) }
            downloads.changed(DownloadPart.JOBS,DownloadPart.ARCHIVE,DownloadPart.SERVICES)
            complete(result)
            timestamp()
        }
    }

    fun updateServer(change: ServerChange, complete: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.servers().apply(change) }
            downloads.changed(DownloadPart.SERVERS,DownloadPart.EVENTS)
            complete(result)
            timestamp()
        }
    }

    fun updateCatalog(change: CatalogChange, complete: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.catalog().apply(change) }
            downloads.changed(DownloadPart.CATALOG,DownloadPart.EVENTS)
            complete(result)
            timestamp()
        }
    }

    fun updateRecord(change: RecordChange, complete: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.records().apply(change) }
            downloads.changed(DownloadPart.PROMO,DownloadPart.BONUSES,DownloadPart.USERS)
            complete(result)
            timestamp()
        }
    }

    fun updateLedger(command: LedgerCommand, preview: ChargePreview?, complete: (LedgerResult) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.ledger().apply(command,preview) }
            downloads.changed(DownloadPart.PAYMENTS,DownloadPart.SERVICES,DownloadPart.WITHDRAWALS,DownloadPart.USERS,DownloadPart.HOME)
            complete(result)
            if (users?.rows?.any { it.id == command.owner } == true) {
                val current = withContext(Dispatchers.IO) { api.users(command.owner.toString()) }.rows.singleOrNull()
                if (current != null) users = users?.let { page ->
                    page.copy(rows = page.rows.map { if (it.id == current.id) current else it })
                }
            }
            timestamp()
        }
    }

    fun profileAction(command: ProfileCommand, complete: (ProfileResult) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.executeProfile(command) }
            if (command.action == ProfileAction.DELETE) {
                users = users?.let { page ->
                    val rows = page.rows.filterNot { it.id == command.id }
                    Batch(rows, page.total - (page.rows.size - rows.size))
                }
                recent = recent.filterNot { it.user == command.id }
                payments = payments?.let { page ->
                    val rows = page.rows.filterNot { it.user == command.id }
                    Batch(rows, page.total - (page.rows.size - rows.size))
                }
            }
            downloads.changed(DownloadPart.USERS,DownloadPart.HOME,DownloadPart.PAYMENTS,DownloadPart.BONUSES,DownloadPart.SERVICES,DownloadPart.WITHDRAWALS)
            complete(result)
            if (command.action in listOf(ProfileAction.PAY, ProfileAction.BONUS, ProfileAction.DELETE)) {
                if (command.action == ProfileAction.DELETE) userOffset = 0
                val search = userSearch.trim().removePrefix("#")
                users = withContext(Dispatchers.IO) { api.users(search, userOffset) }
                if (command.action != ProfileAction.BONUS) {
                    val first = withContext(Dispatchers.IO) { api.payments() }
                    recent = first.rows.take(3)
                    if (command.action == ProfileAction.DELETE) payOffset = 0
                    payments = if (paySearch.isBlank() && payOffset == 0) first else
                        withContext(Dispatchers.IO) { api.payments(paySearch, byUser, payOffset) }
                    val count = if (search.isEmpty()) requireNotNull(users).total else
                        withContext(Dispatchers.IO) { api.users().total }
                    overview = withContext(Dispatchers.IO) { api.overview(count) }
                    timestamp()
                }
            }
        }
    }

    fun saveProfile(change: ProfileChange, saved: () -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.saveProfile(change) }
            users = users?.let { page ->
                page.copy(rows = page.rows.map { if (it.id == result.id) result else it })
            }
            downloads.changed(DownloadPart.USERS)
            saved()
        }
    }

    fun changeConfigKey(change:ConfigKeyChange,complete:(String)->Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server),gate,session)
        perform {
            val result = withContext(Dispatchers.IO) { api.changeKey(change) }
            complete(result)
            timestamp()
        }
    }

    fun saveSettings(change: ConfigChange, saved: () -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            withContext(Dispatchers.IO) { api.saveSettings(change) }
            saved()
        }
    }

    fun loadGrid(source:TableSource,options:GridOptions,active:()->Boolean,loaded:(GridPage)->Unit) {
        if (stage!=Stage.READY || busy) return
        val api=ShmApi(requireNotNull(server),gate,session)
        perform {
            val result=withContext(Dispatchers.IO) { api.table(source,options,active) }
            if (active()) loaded(result)
        }
    }

    fun <T> readCard(fetch: (ShmApi) -> T, loaded: (T) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { fetch(api) }
            loaded(result)
        }
    }

    fun resetFilter(tab: ReadPage) {
        if (tab == ReadPage.USERS) userSearch = "" else paySearch = ""
        refresh(tab)
    }
}

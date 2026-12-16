package dev.pinkerton.shmhub

import okhttp3.HttpUrl
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import javax.net.ssl.SSLException

internal enum class Stage { ADDRESS, DEMO, CHECK, GATE, LOGIN, READY }
internal enum class ReadPage(val title: String) {
    HOME("Главная"), USERS("Пользователи"), PAYMENTS("Платежи")
}

internal class ShmConnection : ViewModel() {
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

    private fun clearData() {
        requestedSection = null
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

    fun disconnect() {
        job?.cancel()
        job = null
        busy = false
        error = ""
        clearData()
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
                clearData()
                val previous = external
                gate = ""
                pendingGate = null
                otp = false
                if (previous != e.origin && (previous != null || stage != Stage.CHECK)) {
                    disconnect()
                    error = "Адрес Tinyauth изменился. Проверьте адрес панели."
                } else {
                    external = e.origin
                    stage = Stage.GATE
                    if (previous != null) error = "Требуется повторный вход в Tinyauth."
                }
            } catch (e: ConnectionIssue.SignIn) {
                clearData()
                session = null
                otp = false
                stage = Stage.LOGIN
                error = "Сессия SHM закончилась. Войдите снова."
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
        server = admin
        address = admin.origin()
        stage = Stage.CHECK
        perform {
            try {
                withContext(Dispatchers.IO) {
                    GateClient.probePanel(admin)
                    ShmApi(admin, "").checkGate()
                }
                stage = Stage.LOGIN
            } catch (e: ConnectionIssue.Gate) {
                val provider = GateClient(admin, e.origin)
                val image = withContext(Dispatchers.IO) { provider.verify() }
                if (image != null) {
                    background = withContext(Dispatchers.IO) { runCatching { provider.background(image) }.getOrNull() }
                }
                throw e
            }
        }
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
                withContext(Dispatchers.IO) { ShmApi(admin, gate).checkGate() }
                if (session == null) stage = Stage.LOGIN else {
                    stage = Stage.READY
                    refreshData()
                }
            }
        }
    }

    fun signIn(login: String, password: String, code: String) {
        if (stage != Stage.LOGIN || busy || login.isBlank() || password.isEmpty()) return
        val api = ShmApi(requireNotNull(server), gate)
        perform {
            when (val result = withContext(Dispatchers.IO) { api.login(login.trim(), password, code.trim()) }) {
                LoginResult.Otp -> otp = true
                is LoginResult.Session -> {
                    session = result.id
                    otp = false
                    stage = Stage.READY
                    refreshData()
                }
            }
        }
    }

    private fun timestamp() {
        updated = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    }

    private suspend fun refreshData() {
        val api = ShmApi(requireNotNull(server), gate, session)
        clearData()
        val first = withContext(Dispatchers.IO) { api.users() }
        users = first
        payments = withContext(Dispatchers.IO) { api.payments() }
        recent = payments?.rows.orEmpty().take(3)
        overview = withContext(Dispatchers.IO) { api.overview(first.total) }
        timestamp()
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
                    users = null
                    users = withContext(Dispatchers.IO) { api.users(query, offset) }
                    userOffset = offset
                }
                ReadPage.PAYMENTS -> {
                    payments = null
                    payments = withContext(Dispatchers.IO) { api.payments(digits, useUser, offset) }
                    payOffset = offset
                }
            }
            timestamp()
        }
    }

    var requestedSection by mutableStateOf<ReadQuery?>(null)
        private set

    fun navigateTo(query: ReadQuery) {
        requestedSection = query
    }

    fun acceptRequest() { requestedSection = null }

    fun loadSource(ref: SourceRef, loaded: (String) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.source(ref) }
            loaded(result)
        }
    }

    fun loadSection(query: ReadQuery, loaded: (ReadResult) -> Unit) {
        if (stage != Stage.READY || busy) return
        val api = ShmApi(requireNotNull(server), gate, session)
        perform {
            val result = withContext(Dispatchers.IO) { api.browse(query) }
            loaded(result)
        }
    }

    fun filterUser(id: Long) {
        if (busy) return
        userSearch = id.toString()
        refresh(ReadPage.USERS)
    }

    fun filterPayments(owner: Long) {
        if (busy) return
        paySearch = owner.toString()
        byUser = true
        refresh(ReadPage.PAYMENTS)
    }

    fun resetFilter(tab: ReadPage) {
        if (tab == ReadPage.USERS) userSearch = "" else paySearch = ""
        refresh(tab)
    }
}

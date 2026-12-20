package dev.pinkerton.shmhub

import android.annotation.SuppressLint
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

internal fun cabinetSupported(): Boolean = runCatching {
    WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
}.getOrDefault(false)

internal fun clearIsolatedWebProfiles(prefixes: Set<String> = setOf("shm-client-", "shm-login-")) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
    val store = ProfileStore.getInstance()
    for (name in store.allProfileNames.filter { candidate -> prefixes.any { candidate.startsWith(it) } }) {
        runCatching { store.deleteProfile(name) }
    }
}

internal fun releaseIsolatedWebView(view: WebView, profile: String) {
    view.stopLoading()
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        val active = WebViewCompat.getProfile(view)
        if (active.name == profile) {
            active.cookieManager.removeAllCookies(null)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingData(active.webStorage) {}
            }
        }
    }
    view.destroy()
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        runCatching { ProfileStore.getInstance().deleteProfile(profile) }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ClientCabinet(id: Long, address: CabinetAddress, link: String, close: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    val profile = remember { "shm-client-" + UUID.randomUUID().toString() }
    HubWindow(close, secure = true) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Пользователь #$id")
                        Caption(address.origin)
                    }
                    IconButton(onClick = close) { Icon(Icons.Default.Close,"Закрыть") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message,Modifier.padding(12.dp),color = colors.error)
                AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { context ->
                    val view = WebView(context)
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) && address.accepts(link)) {
                        // Удаляем остатки профилей прошлых запусков только для кабинетов SHM Hub.
                        clearIsolatedWebProfiles(setOf("shm-client-"))
                        WebViewCompat.setProfile(view, profile)
                        view.isSaveEnabled = false
                        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            cacheMode = WebSettings.LOAD_NO_CACHE
                        }
                        view.webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true
                        }
                        view.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (!request.isForMainFrame) return !request.url.scheme.equals("https", true)
                                if (address.accepts(request.url.toString())) return false
                                message = "Кабинет запросил переход на другой адрес."
                                loading = false
                                return true
                            }
                            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                if (!address.accepts(url)) {
                                    view.stopLoading()
                                    message = "Кабинет запросил переход на другой адрес."
                                    loading = false
                                }
                            }
                            override fun onPageFinished(view: WebView, url: String) {
                                loading = false
                                view.clearHistory()
                            }
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) {
                                    message = "Не удалось открыть кабинет."
                                    loading = false
                                }
                            }
                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                                if (request.isForMainFrame) {
                                    message = "Кабинет вернул HTTP ${error.statusCode}"
                                    loading = false
                                }
                            }
                        }
                        view.loadUrl(link)
                    } else {
                        message = "Не удалось открыть отдельный профиль кабинета."
                        loading = false
                    }
                    view
                }, onRelease = { view ->
                    releaseIsolatedWebView(view, profile)
                })
            }
        }
    }
}

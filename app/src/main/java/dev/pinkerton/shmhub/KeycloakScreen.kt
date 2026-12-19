package dev.pinkerton.shmhub

import android.annotation.SuppressLint
import android.view.View
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun KeycloakScreen(admin:HttpUrl,gate:String,close:()->Unit,finish:(String?)->Unit) {
    val attempt = remember { UUID.randomUUID().toString() }
    val profile = "shm-login-$attempt"
    var host by remember { mutableStateOf(admin.host) }
    var loading by remember { mutableStateOf(true) }
    var active by remember { mutableStateOf(true) }
    fun complete(result:String?) {
        if (!active) return
        active=false
        finish(result)
    }
    fun cancel() { active=false; close() }
    HubWindow(::cancel,secure=true) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Вход через Keycloak")
                        Caption(host)
                    }
                    TextButton(onClick=::cancel) { Text("Отмена") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(modifier=Modifier.fillMaxWidth().weight(1f),factory={ context ->
                    val view = WebView(context)
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        WebViewCompat.setProfile(view,profile)
                        val cookies = WebViewCompat.getProfile(view).cookieManager
                        view.importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        view.settings.apply {
                            javaScriptEnabled=true
                            domStorageEnabled=true
                            allowFileAccess=false
                            allowContentAccess=false
                            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            cacheMode=WebSettings.LOAD_NO_CACHE
                            userAgentString=hubAgent
                        }
                        view.webChromeClient=object:WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage:ConsoleMessage?)=true
                        }
                        view.webViewClient=object:WebViewClient() {
                            private fun handle(location:String):Boolean {
                                if (!active) return true
                                when (keycloakStep(admin,attempt,location)) {
                                    OAuthStep.ERROR -> complete(null)
                                    OAuthStep.SUCCESS -> complete(keycloakSession(cookies.getCookie(admin.origin()+"/")))
                                    OAuthStep.CONTINUE -> {
                                        host=location.toHttpUrlOrNull()?.host ?: admin.host
                                        return false
                                    }
                                }
                                return true
                            }
                            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean =
                                request.isForMainFrame && handle(request.url.toString())
                            override fun onPageStarted(view:WebView,url:String,icon:android.graphics.Bitmap?) {
                                loading=true
                                if (handle(url)) view.stopLoading()
                            }
                            override fun onPageFinished(view:WebView,url:String) { loading=false }
                            override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError) {
                                if (request.isForMainFrame) complete(null)
                            }
                            override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,error:WebResourceResponse) {
                                if (request.isForMainFrame) complete(null)
                            }
                        }
                        val start=keycloakStart(admin,attempt)
                        if (gate.isBlank()) view.loadUrl(start) else {
                            cookies.setCookie(admin.origin()+"/","$gate; Path=/; Secure; HttpOnly; SameSite=Lax") { ok ->
                                if (active && ok) view.loadUrl(start) else if (active) complete(null)
                            }
                        }
                    } else view.post { complete(null) }
                    view
                },onRelease={ view ->
                    active=false
                    view.stopLoading()
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        val isolated=WebViewCompat.getProfile(view)
                        if (isolated.name==profile && WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                            isolated.cookieManager.removeAllCookies(null)
                            WebStorageCompat.deleteBrowsingData(isolated.webStorage) {}
                        }
                    }
                    view.destroy()
                })
            }
        }
    }
}

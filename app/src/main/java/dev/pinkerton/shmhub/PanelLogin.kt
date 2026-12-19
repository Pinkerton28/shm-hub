package dev.pinkerton.shmhub

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal const val hubAgent = "SHM-Hub/0.1 Android"
internal class PanelLogin(val passkey:Boolean,val keycloak:Boolean,val company:String,val logo:String)

internal fun panelLogin(methods:JSONObject,company:JSONObject?):PanelLogin {
    val provider = methods.child("oauth2").child("providers").opt("keycloak")
    return PanelLogin(methods.child("passkey").yes("enabled"),
        provider is JSONObject && provider.yes("enabled") ||
            provider?.toString() in setOf("1","true"),
        company?.field("name").orEmpty().trim(),company?.rawValue("logoUrl").orEmpty().trim())
}

internal fun keycloakStart(admin:HttpUrl,attempt:String):String {
    val callback = admin.newBuilder().encodedPath("/login").addQueryParameter("hub_attempt",attempt).build()
    return admin.newBuilder().encodedPath("/shm/v1/oauth2/start/keycloak")
        .addQueryParameter("return_url",callback.toString()).build().toString()
}

internal enum class OAuthStep { CONTINUE, SUCCESS, ERROR }
internal fun keycloakStep(admin:HttpUrl,attempt:String,location:String):OAuthStep {
    val url = location.toHttpUrlOrNull() ?: return OAuthStep.ERROR
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return OAuthStep.ERROR
    if (url.host!=admin.host || url.port!=admin.port || url.encodedPath!="/login") return OAuthStep.CONTINUE
    if (url.fragment!=null || url.queryParameterValues("hub_attempt")!=listOf(attempt) ||
        url.queryParameterValues("oauth2_status")!=listOf("success")) return OAuthStep.ERROR
    return OAuthStep.SUCCESS
}

internal fun keycloakSession(cookie:String?):String? = cookie.orEmpty().split(';').map(String::trim)
    .singleOrNull { it.startsWith("session_id=") }?.substringAfter('=')?.takeIf {
        it.isNotBlank() && it.all { c -> c.code in 33..126 && c !in ";,\\\"" }
    }

internal fun keycloakAdmin(reply:JSONObject) = reply.objects("data").singleOrNull()?.let {
    it.taskId("user_id")!=null && it.optInt("gid")==1
} == true

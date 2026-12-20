package dev.pinkerton.shmhub

import org.json.JSONObject

// В SHM 3.10.0 logout.cgi читает идентификатор только из cookie session_id.
internal fun sessionExitCookie(gate:String,session:String):String {
    require(session.isNotEmpty() && session.all { it.code in 33..126 && it !in ";,\\\"" })
    val cookies = gate.split(';').map { it.trim() }.filter {
        it.isNotEmpty() && !it.substringBefore('=').trim().equals("session_id",true)
    }
    return (cookies + "session_id=$session").joinToString("; ")
}

internal fun confirmSessionExit(logout:()->JSONObject,checkSession:()->Unit):Boolean {
    // CGI может ответить успехом, даже когда сессия не найдена в cookie.
    return try {
        if (logout().optInt("status",-1) != 0) return false
        try {
            checkSession()
            false
        } catch (_:ConnectionIssue.SignIn) { true }
    } catch (_:Exception) { false }
}

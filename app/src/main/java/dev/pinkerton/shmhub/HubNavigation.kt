package dev.pinkerton.shmhub

import org.json.JSONObject

internal const val swaggerPage = "Swagger"
internal val linkedUserPages = setOf(accountsPage,servicesPage,withdrawalsPage,payPage,ReadSection.BONUSES.route,
    ReadSection.PERSONAL.route,ReadSection.STORAGE.route,ReadSection.PROMO.route,ReadSection.JOBS.route,ReadSection.ARCHIVE.route)

internal fun profileNumber(route:String):Long? {
    if (!route.startsWith("user:")) return null
    return route.substringAfter(':').toLongOrNull()?.takeIf { it>0 && route=="user:$it" }
}

internal fun isHubRoute(route:String):Boolean {
    val page=route.substringAfter('>')
    val origin=route.substringBefore('>',"")
    if ('>' !in route) {
        if (page in connectedRoutes && page!=ReadSection.VERSIONS.route || page==swaggerPage) return true
        if (profileNumber(page)!=null || BillingTarget.parse(page)?.route==page ||
            TaskTarget.parse(page)?.route==page || ServerTarget.parse(page)?.route==page) return true
        val group=page.substringAfter(':',"").toLongOrNull() ?: return false
        return group>0 && page=="user-group:$group"
    }
    if (profileNumber(origin)!=null) return page in linkedUserPages
    val service=BillingTarget.parse(origin)
    if (service?.kind==CardKind.SERVICE && service.owner>0 && service.route==origin)
        return page in setOf(servicesPage,withdrawalsPage,ReadSection.JOBS.route,ReadSection.ARCHIVE.route)
    val id=origin.substringAfter(':',"").toLongOrNull()?.takeIf { it>0 } ?: return false
    return when (origin) {
        "queue:$id" -> page==ReadSection.JOBS.route || page==ReadSection.ARCHIVE.route
        "group:$id" -> page in setOf(ReadSection.SERVERS.route,ReadSection.SERVER_GROUPS.route,eventsPage)
        "plan:$id" -> page==servicesPage
        "identity:$id" -> page==ReadSection.SERVERS.route
        else -> false
    }
}

internal fun withoutProfiles(history:String,closed:Set<Long>):String {
    val current=history.substringAfterLast('|')
    val parts=history.split('|').filterNot { profileNumber(it.substringBefore('>')) in closed }
    return if (current !in parts) (parts.filter { it!=profilesPage } + profilesPage).joinToString("|")
        else parts.joinToString("|")
}

internal fun swaggerEnabled(script:String):Boolean {
    val config=Regex("""^\s*window\.__APP_CONFIG__\s*=\s*\{([^{}]*)}\s*;?\s*$""").matchEntire(script)
        ?.groupValues?.get(1) ?: return false
    val fields=config.split(',').map(String::trim).filter { it.isNotBlank() }
    return fields.singleOrNull { it.substringBefore(':').trim().trim('"','\'')=="VITE_SHOW_SWAGGER" }
        ?.substringAfter(':')?.trim() in listOf("\"true\"","'true'")
}

internal class VersionInfo(val version:String,val commit:String) {
    companion object {
        fun parse(json:JSONObject):VersionInfo? {
            val item=json.firstData() ?: json
            val version=item.field("version").takeIf { it.matches(Regex("[a-zA-Z0-9._+/-]{1,100}")) } ?: return null
            return VersionInfo(version,item.field("commitSha").takeIf { it.matches(Regex("[0-9a-fA-F]{7,64}")) }.orEmpty())
        }
    }
}

internal class PanelInfo(val ui:VersionInfo?,val backend:VersionInfo?,val subscription:String)
internal class ApiOperation(val method:String,val path:String,val summary:String,val tag:String,val details:JSONObject)
internal class ApiReference(val title:String,val version:String,val methods:List<ApiOperation>,val definitions:JSONObject?) {
    fun filter(query:String):List<ApiOperation> {
        val term=query.trim()
        if (term.isEmpty()) return methods
        return methods.filter { op -> listOf(op.method,op.path,op.summary,op.tag).any { it.contains(term,true) } }
    }
}

internal fun parseReference(response:JSONObject):ApiReference {
    val doc=if (response.has("paths")) response else response.firstData() ?: response
    val paths=doc.optJSONObject("paths") ?: throw ConnectionIssue.Failure("Панель не вернула документацию API")
    val info=doc.child("info")
    val methods=buildList {
        for (path in paths.keys().asSequence().sorted()) {
            val pathData=paths.optJSONObject(path) ?: continue
            for (method in listOf("get","post","put","patch","delete","options","head","trace")) {
                val data=pathData.optJSONObject(method) ?: continue
                val tags=data.optJSONArray("tags")?.strings()?.joinToString().orEmpty()
                val details=data.copyJson()
                pathData.optJSONArray("parameters")?.let { details.put("pathParameters",it) }
                add(ApiOperation(method.uppercase(),path,data.field("summary"),tags,details))
            }
        }
    }
    return ApiReference(info.field("title"),info.field("version"),methods,
        doc.optJSONObject("components") ?: doc.optJSONObject("definitions"))
}

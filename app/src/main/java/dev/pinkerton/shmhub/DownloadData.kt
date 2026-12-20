package dev.pinkerton.shmhub

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal enum class DownloadPart(
    val title:String, val endpoint:Endpoint, val id:String, val section:ReadSection? = null
) {
    HOME("Главная и статистика",Endpoint.STATUSES,""),
    USERS("Пользователи · Профили",Endpoint.USERS,"user_id"),
    SERVICES("Услуги пользователей",Endpoint.SERVICES,"user_service_id",ReadSection.SERVICES),
    PAYMENTS("Платежи",Endpoint.PAYMENTS,"id"),
    CATALOG("Услуги · Каталог",Endpoint.CATALOG,"service_id",ReadSection.CATALOG),
    WITHDRAWALS("Списания",Endpoint.WITHDRAWALS,"withdraw_id",ReadSection.WITHDRAWALS),
    BONUSES("Бонусы",Endpoint.BONUSES,"id",ReadSection.BONUSES),
    PROMO("Промокоды",Endpoint.PROMO,"id",ReadSection.PROMO),
    EVENTS("События услуг",Endpoint.EVENTS,"id",ReadSection.EVENTS),
    SERVERS("Сервера · Список",Endpoint.SERVERS,"server_id",ReadSection.SERVERS),
    JOBS("Текущие задачи",Endpoint.JOBS,"id",ReadSection.JOBS),
    ARCHIVE("Архив задач",Endpoint.ARCHIVE,"id",ReadSection.ARCHIVE),
    TEMPLATES("Шаблоны",Endpoint.TEMPLATES,"id",ReadSection.TEMPLATES);

    companion object {
        val defaults = setOf(HOME,USERS,SERVICES,PAYMENTS,CATALOG)
    }
}

internal data class DownloadOptions(
    val parts:Set<DownloadPart> = DownloadPart.defaults,
    val minutes:Int = 60,
    val mobile:Boolean = false
) {
    fun json() = JSONObject().put("parts",JSONArray(parts.map { it.name }))
        .put("minutes",minutes).put("mobile",mobile)
    companion object {
        fun read(data:JSONObject) = DownloadOptions(
            DownloadPart.entries.filter { it.name in data.getJSONArray("parts").strings() }.toSet(),
            data.getInt("minutes").also { require(it in listOf(0,15,60,360,1440)) },data.getBoolean("mobile"))
    }
}

internal data class DownloadInfo(val count:Int,val bytes:Long,val time:Long,val fullTime:Long)
internal data class DownloadProgress(val received:Int=0,val total:Int?=null,val bytes:Long=0)
internal const val downloadChunk = 100

// В копию попадают только поля списков. Учетные данные, команды, тела шаблонов и ответы задач не нужны.
private fun JSONObject.pick(fields:String) = JSONObject().also { out ->
    for (field in fields.split(' ')) when (val v=opt(field)) {
        is String, is Number, is Boolean -> out.put(field,v)
    }
}

internal fun DownloadPart.project(row:JSONObject):JSONObject {
    val result = when (this) {
        DownloadPart.HOME -> error("Для главной используется сводка")
        DownloadPart.USERS -> row.pick("user_id full_name login block balance")
        DownloadPart.PAYMENTS -> row.pick("id user_id money date pay_system_id")
        DownloadPart.SERVICES -> row.pick("user_service_id user_id service_id name category status created expire parent next auto_bill is_composite")
            .put("services",row.child("services").pick("name")).put("withdraws",row.child("withdraws").pick("total"))
        DownloadPart.CATALOG -> row.pick("service_id name category allow_to_order cost deleted")
            .put("children",JSONArray(row.childTariffs().map { it.first }))
        DownloadPart.WITHDRAWALS -> row.pick("withdraw_id user_id user_service_id service_id name total qnt months cost discount bonus create_date withdraw_date end_date")
        DownloadPart.BONUSES -> row.pick("id user_id date amount bonus").put("comment",row.bonusRecord().comment.take(4096))
        DownloadPart.PROMO -> row.pick("id user_id template_id created expire used used_by")
            .put("settings",row.parsedSettings()?.pick("reusable status quantity"))
        DownloadPart.EVENTS -> row.pick("id title name server_gid kind")
            .put("settings",row.parsedSettings()?.pick("category template_id prio"))
        DownloadPart.SERVERS -> row.pick("server_id server_gid transport name enabled")
            .put("host",visibleHost(row.field("host")))
        DownloadPart.JOBS,DownloadPart.ARCHIVE -> row.pick("id spool_id user_id user_service_id queue_id created executed status prio delayed event_title event_name")
            .put("event",row.parsedSettings("event")?.pick("name title"))
            .put("settings",row.parsedSettings()?.pick("user_service_id"))
        DownloadPart.TEMPLATES -> row.pick("id").put("meta",row.child("meta").pick("description version cloud_template_id").apply {
                row.child("meta").optJSONArray("tags")?.let { put("tags",JSONArray(it.strings())) }
            })
            .put("settings",row.child("settings").pick("allow_public format"))
    }
    require(result.field(id).isNotBlank())
    return result
}

internal fun downloadedUser(row:JSONObject) = ShmUser(row.getLong("user_id"),
    row.field("full_name").ifBlank { row.field("login") },row.field("balance").toBigDecimalOrNull(),row.yes("block"))

internal data class HomeCopy(val report:Overview,val recent:List<ShmPayment>) {
    fun json() = JSONObject().put("users",report.userCount).put("services",report.services)
        .put("statuses",JSONObject(report.byStatus)).put("days",JSONObject(report.days.mapKeys { it.key.toString() }.mapValues { it.value.toPlainString() }))
        .put("recent",JSONArray(recent.map { p ->
            JSONObject().put("id",p.id).put("user_id",p.user).put("money",p.amount.toPlainString())
                .put("date",p.date).put("pay_system_id",p.system)
        }))

    companion object {
        fun read(row:JSONObject):HomeCopy {
            val stats=row.getJSONObject("statuses")
            val days=row.getJSONObject("days")
            return HomeCopy(Overview(row.getInt("users"),row.getInt("services"),
                stats.keys().asSequence().associateWith { stats.getInt(it) },
                days.keys().asSequence().associate { LocalDate.parse(it) to days.getString(it).toBigDecimal() }),
                row.objects("recent").map { it.payment() })
        }
    }
}

internal fun DownloadPart.parameters(offset:Int,limit:Int):Map<String,String> = buildMap {
    put("limit",limit.toString())
    put("offset",offset.toString())
    if (this@parameters != DownloadPart.TEMPLATES) {
        put("sort_field",id)
        put("sort_direction","desc")
    }
}

// При добавлении платежей сверяем границу со старой страницей. Раз в сутки сверяем всю историю.
internal suspend fun collectDownload(
    part:DownloadPart, oldCount:Int?, oldPage:suspend (Int)->List<JSONObject>,
    fetch:(Map<String,String>)->JSONObject, write:(List<JSONObject>,Int?)->Unit
):Boolean {
    var offset=0
    var total:Int?=null
    val isTemplates=part==DownloadPart.TEMPLATES
    var limit=if (isTemplates) 10 else downloadChunk
    val ids=hashSetOf<String>()
    var incremental=false
    var copied=0
    while (true) {
        currentCoroutineContext().ensureActive()
        val rows:List<JSONObject>
        if (incremental) {
            rows=oldPage(copied)
            copied+=rows.size
        } else {
            val reply = try { fetch(part.parameters(offset,limit)) } catch (e:ConnectionIssue.Failure) {
                if (e.reason.contains("слишком большой") && limit>1) {
                    limit=(limit/2).coerceAtLeast(1)
                    continue
                }
                throw e
            }
            val array=reply.getJSONArray("data")
            rows=List(array.length()) { part.project(array.getJSONObject(it)) }
            if (!isTemplates && reply.has("items")) {
                val count=reply.getInt("items")
                require(count>=offset+rows.size && (total==null || count==total))
                total=count
            }
        }
        currentCoroutineContext().ensureActive()
        if (rows.isEmpty()) {
            require(total==null || total==offset)
            break
        }
        require(rows.all {
            val identity=if (part==DownloadPart.PROMO) configVersion(it) else it.field(part.id)
            ids.add(identity)
        })
        offset+=rows.size
        require(total==null || offset<=total)
        write(rows,total)
        if (offset==total || (total==null && rows.size<limit)) break
        if (!incremental && part==DownloadPart.PAYMENTS && oldCount!=null && total!=null) {
            val overlap=offset-(total-oldCount)
            if (total>=oldCount && overlap in 1..oldCount && overlap>=minOf(5,rows.size)) {
                val n=minOf(rows.size,overlap)
                val old=oldPage(overlap-n)
                if (old.size>=n && old.take(n).map(::configVersion)==rows.takeLast(n).map(::configVersion)) {
                    incremental=true
                    copied=overlap
                }
            }
        }
    }
    return incremental
}


internal class DownloadFilter(private val query:ReadQuery) {
    val all=query.subject==null && query.status.isBlank() && query.value.isBlank()
    fun matches(row:JSONObject):Boolean {
        if (query.subject!=null && row.taskId("user_id")!=query.subject) return false
        if (query.status.isNotBlank()) {
            val key=if (query.section==ReadSection.SERVERS) "enabled" else "status"
            if (row.field(key)!=query.status) return false
        }
        if (query.value.isBlank()) return true
        val raw=row.field(query.field).ifBlank { row.child("settings").field(query.field) }
        return raw.toLongOrNull()==query.value.toLongOrNull()
    }
}

internal fun ReadQuery.downloadFilter():DownloadFilter? {
    if (value.isNotEmpty() && (field !in setOf("id","user_id","parent","service_id","user_service_id",
        "server_id","server_gid","queue_id","spool_id","withdraw_id") || !section.numeric(field) || value.toLongOrNull()==null))
        return null
    return DownloadFilter(this)
}

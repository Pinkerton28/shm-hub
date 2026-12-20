package dev.pinkerton.shmhub

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.crypto.SecretKey

internal fun savedTime(time:Long):String = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))

internal class DownloadCenter(
    app:Application,private val scope:CoroutineScope,
    private val refreshed:suspend (DownloadPart)->Unit,
    private val expired:()->Unit
) {
    private val root=File(app.noBackupFilesDir,"lists-v1")
    private val cleanupScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val network=app.getSystemService(ConnectivityManager::class.java)
    private var store:DownloadStore?=null
    private var api:ShmApi?=null
    private var worker:Job?=null
    private var revision=0L
    private val queue=linkedSetOf<DownloadPart>()
    var dialog by mutableStateOf(false)
    var first by mutableStateOf(false)
        private set
    var options by mutableStateOf(DownloadOptions(emptySet()))
        private set
    var saved by mutableStateOf<Map<DownloadPart,DownloadInfo>>(emptyMap())
        private set
    val failures=mutableStateMapOf<DownloadPart,String>()
    var pending by mutableStateOf<Set<DownloadPart>>(emptySet())
        private set
    var active by mutableStateOf<DownloadPart?>(null)
        private set
    var progress by mutableStateOf(DownloadProgress())
        private set
    var configuring by mutableStateOf(false)
        private set
    var paused by mutableStateOf(false)
        private set
    var issue by mutableStateOf("")
        private set
    private var blockedUntil=0L
    private var manual=emptySet<DownloadPart>()
    val available get()=store!=null

    suspend fun open(client:ShmApi,origin:String,token:String,keep:Boolean) {
        if (store!=null) return
        val version=revision
        erasing?.join()
        val id=downloadScope(origin,token)
        try {
            val (disk,preferences,index)=withContext(Dispatchers.IO) {
                val keys=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val alias="shm-hub.lists.v1"
                val key=if (keep) keys.getKey(alias,null) as? SecretKey ?: newDeviceKey(alias)
                    else javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                root.listFiles()?.filter { it.name!=id }?.forEach { it.deleteRecursively() }
                val disk=DownloadStore(File(root,id),key)
                val preferences=runCatching { disk.options() }.getOrNull()
                if (preferences==null) File(root,id).deleteRecursively()
                Triple(disk,preferences,disk.index())
            }
            if (version!=revision) return
            store=disk
            api=client
            options=preferences ?: DownloadOptions(emptySet())
            saved=index.filterKeys { it in options.parts }
            first=preferences==null
            dialog=first
        } catch (e:CancellationException) { throw e }
        catch (_:Exception) { issue="Не удалось открыть защищенное хранилище. Доступны данные с сервера." }
    }

    private var erasing:Job?=null
    fun forget() {
        val old=store
        stop()
        store=null
        api=null
        dialog=false
        first=false
        saved=emptyMap()
        options=DownloadOptions(emptySet())
        failures.clear()
        issue=""
        blockedUntil=0
        paused=false
        old?.close()
        erasing=cleanupScope.launch {
            old?.erase()
            root.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    suspend fun clearOrphans() {
        withContext(Dispatchers.IO) { root.listFiles()?.forEach { it.deleteRecursively() } }
    }

    fun stop() {
        revision++
        worker?.cancel()
        worker=null
        queue.clear()
        active=null
        pending=emptySet()
        manual=emptySet()
        paused=true
        progress=DownloadProgress()
        configuring=false
    }

    fun configure(next:DownloadOptions,download:Boolean=true) {
        val disk=store ?: return
        val prior=worker
        val unfinished=pending+listOfNotNull(active)
        stop()
        val version=revision
        configuring=true
        issue=""
        worker=scope.launch {
            try {
                prior?.join()
                val missing=(next.parts-saved.keys)+((failures.keys+unfinished).intersect(next.parts))
                withContext(Dispatchers.IO) { disk.configure(next) }
                if (version!=revision) return@launch
                options=next
                saved=saved.filterKeys { it in next.parts }
                failures.clear()
                paused=false
                first=false
                if (next.parts.isEmpty()) dialog=false
                worker=null
                if (download) enqueue(missing,true)
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) { issue="Не удалось сохранить выбор разделов" }
            finally { if (version==revision) configuring=false }
        }
    }

    fun refresh(parts:Set<DownloadPart> = options.parts) {
        if (configuring) return
        paused=false
        enqueue(parts,true)
    }

    fun changed(vararg parts:DownloadPart) {
        if (store==null || configuring) return
        val selected=parts.filter { it in options.parts }.toSet()
        if (selected.isEmpty()) return
        saved=saved-selected
        if (!paused) enqueue(selected,true)
    }

    fun tick() {
        if (first || paused || configuring || active!=null || options.minutes==0) return
        val now=System.currentTimeMillis()
        if (now<blockedUntil) return
        enqueue(options.parts.filter { part ->
            val t=saved[part]?.time
            t==null || now-t !in 0 until options.minutes*60_000L
        }.toSet(),false)
    }

    private fun connectionProblem(mobile:Boolean):String? {
        val caps=network.getNetworkCapabilities(network.activeNetwork) ?: return "Нет подключения"
        if (!mobile && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            return "Ожидание сети без ограничения трафика"
        return null
    }

    private fun enqueue(parts:Set<DownloadPart>,force:Boolean) {
        val disk=store ?: return
        val client=api ?: return
        val requested=parts.intersect(options.parts)
        if (requested.isEmpty()) return
        queue.addAll(requested)
        pending=queue.toSet()
        if (force) manual=manual+requested
        requested.forEach { failures.remove(it) }
        if (worker?.isActive==true) return
        val version=revision
        val mobile=options.mobile
        worker=scope.launch {
            try {
                while (queue.isNotEmpty() && revision==version) {
                    val part=queue.first()
                    queue.remove(part)
                    pending=queue.toSet()
                    val forceAll=part in manual
                    manual=manual-part
                    progress=DownloadProgress()
                    active=part
                    failures.remove(part)
                    try {
                        val info=withContext(Dispatchers.IO) {
                            fun connected() {
                                connectionProblem(mobile)?.let { throw NetworkWait(it) }
                            }
                            connected()
                            disk.save(part,forceAll,home={
                                val total=client.users().total
                                connected()
                                val recent=client.payments().rows.take(3)
                                connected()
                                HomeCopy(client.overview(total),recent)
                            },fetch={ params ->
                                connected()
                                client.downloadPage(part,params)
                            },extra={
                                connected()
                                client.downloadDetails(part)
                            }) { value ->
                                scope.launch { if (revision==version && active==part) progress=value }
                            }
                        }
                        if (revision!=version) return@launch
                        if (part !in queue) {
                            saved=saved+(part to info)
                            refreshed(part)
                        }
                    } catch (e:CancellationException) { throw e }
                    catch (e:Exception) {
                        if (e is ConnectionIssue.SignIn || e is ConnectionIssue.Gate) {
                            expired()
                            return@launch
                        }
                        blockedUntil=System.currentTimeMillis()+60_000
                        failures[part]=when(e) {
                            is NetworkWait -> e.message.orEmpty()
                            is ConnectionIssue.Failure -> e.reason
                            is java.io.IOException -> "Не удалось загрузить. Проверьте сеть и свободное место."
                            else -> "Не удалось проверить данные. Повторите загрузку."
                        }
                        if (e is ConnectionIssue.Failure && e.reason.contains("Недостаточно прав")) {
                            saved=saved-part
                            withContext(Dispatchers.IO) { disk.remove(part) }
                        }
                    }
                }
            } finally {
                if (version==revision) {
                    active=null
                    progress=DownloadProgress()
                    worker=null
                }
            }
        }
    }

    private class NetworkWait(message:String):Exception(message)

    suspend fun local(part:DownloadPart, offset:Int=0, limit:Int=pageSize, findId:Long?=null, match:((JSONObject)->Boolean)?=null):JSONObject? {
        val disk=store ?: return null
        if (part !in saved) return null
        return try {
            val result=withContext(Dispatchers.IO) { disk.page(part,offset,limit,findId,match) }
            result?.takeIf { store===disk && part in saved }
        } catch (e:CancellationException) { throw e }
        catch (_:Exception) {
            if (store===disk) {
                saved=saved-part
                failures[part]="Копия повреждена. Скачайте раздел заново."
            }
            null
        }
    }

    suspend fun section(query:ReadQuery):ReadResult? {
        val part=DownloadPart.entries.firstOrNull { it.section==query.section } ?: return null
        if (query.archived || query.path.isNotEmpty() || query.cursor.isNotEmpty()) return null
        val filter=query.downloadFilter() ?: return null
        val size=if (query.section.fullList || !query.section.paged) Int.MAX_VALUE else pageSize
        val data=local(part,query.offset,size,match=if (filter.all) null else filter::matches) ?: return null
        val extra=data.child("extra")
        val groups=extra.objects("groups").associateBy { it.field("group_id") }
        val counts=extra.child("counts")
        return readResponse(query,data,groups).copy(
            savedAt=data.getLong("savedAt"),
            counts=counts.keys().asSequence().associateWith { counts.getLong(it) },
            favorites=extra.optJSONArray("favorites")?.strings()?.toSet())
    }
}

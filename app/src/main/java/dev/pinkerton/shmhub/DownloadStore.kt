package dev.pinkerton.shmhub

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun downloadScope(origin:String, session:String):String =
    MessageDigest.getInstance("SHA-256").digest("$origin\n$session".toByteArray())
        .joinToString("") { "%02x".format(it) }

internal class DownloadStore(private val dir:File, private val key:SecretKey) {
    private val lock=Any()
    @Volatile private var closed=false

    private fun seal(name:String,plain:String):ByteArray {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key)
        cipher.updateAAD("${dir.name}/$name".toByteArray())
        val bytes=java.io.ByteArrayOutputStream()
        GZIPOutputStream(bytes).bufferedWriter().use { it.write(plain) }
        val compressed=bytes.toByteArray()
        check(cipher.iv.size==12)
        try {
            return cipher.iv+cipher.doFinal(compressed)
        } finally {
            compressed.fill(0)
        }
    }

    private fun read(file:File):String {
        val bytes=file.readBytes()
        require(bytes.size>28)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,bytes,0,12))
        cipher.updateAAD("${dir.name}/${file.name}".toByteArray())
        val plain=cipher.doFinal(bytes,12,bytes.size-12)
        try {
            return GZIPInputStream(plain.inputStream()).bufferedReader().use { it.readText() }
        } finally {
            plain.fill(0)
        }
    }

    private fun atomic(name:String, data:JSONObject) {
        check(!closed)
        dir.mkdirs()
        val tmp=File(dir,"$name.tmp")
        tmp.writeBytes(seal(name,data.toString()))
        Files.move(tmp.toPath(),File(dir,name).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
    }

    fun options():DownloadOptions? = synchronized(lock) {
        File(dir,"choices").takeIf { it.isFile }?.let { DownloadOptions.read(JSONObject(read(it))) }
    }

    fun configure(options:DownloadOptions) = synchronized(lock) {
        atomic("choices",options.json())
        for (part in DownloadPart.entries) if (part !in options.parts) remove(part)
    }

    private fun header(part:DownloadPart) =
        File(dir,part.name).takeIf { it.isFile }?.let { JSONObject(read(it)) }

    private fun info(h:JSONObject) = DownloadInfo(h.getInt("count"),h.getLong("bytes"),h.getLong("time"),h.getLong("full"))

    fun index():Map<DownloadPart,DownloadInfo> = synchronized(lock) {
        val keep=mutableSetOf("choices")
        val result=mutableMapOf<DownloadPart,DownloadInfo>()
        for (part in DownloadPart.entries) {
            val h=runCatching { header(part) }.getOrNull() ?: continue
            val meta=info(h)
            val prefix=h.getString("prefix")
            val files=(0 until (meta.count+downloadChunk-1)/downloadChunk).map { "$prefix.$it" }
            if (files.all { File(dir,it).isFile }) {
                keep.addAll(files)
                keep.add(part.name)
                result[part]=meta
            }
        }
        dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        result
    }

    fun remove(part:DownloadPart) = synchronized(lock) {
        File(dir,part.name).delete()
        dir.listFiles()?.filter { it.name.startsWith(part.name+".") }?.forEach { it.delete() }
        Unit
    }

    fun close() { closed=true }
    fun erase() = synchronized(lock) { closed=true; dir.deleteRecursively() }

    // Читается только нужная страница. Фильтры проходят по зашифрованным блокам последовательно.
    suspend fun page(part:DownloadPart,offset:Int=0,limit:Int=pageSize,findId:Long?=null,match:((JSONObject)->Boolean)?=null):JSONObject? {
        require(offset>=0 && limit>0)
        val h=synchronized(lock) { header(part) } ?: return null
        val total=h.getInt("count")
        val prefix=h.getString("prefix")
        val out=JSONArray()
        var seen=0
        val start=if (match==null) offset/downloadChunk else 0
        for (i in start until (total+downloadChunk-1)/downloadChunk) {
            currentCoroutineContext().ensureActive()
            if (findId!=null) {
                val range=h.optJSONArray("ranges")?.optJSONArray(i)
                if (range!=null && findId !in range.getLong(0)..range.getLong(1)) continue
            }
            val block=synchronized(lock) {
                if (closed || !File(dir,"$prefix.$i").exists()) return null
                JSONArray(read(File(dir,"$prefix.$i")))
            }
            for (j in 0 until block.length()) {
                val row=block.getJSONObject(j)
                if (findId!=null && row.taskId(part.id)!=findId) continue
                if (match!=null && !match(row)) continue
                val index=if (match!=null) seen++ else i*downloadChunk+j
                if (index>=offset && out.length()<limit) out.put(row)
            }
            if (match==null && out.length()==limit) break
        }
        if (closed) return null
        return JSONObject().put("items",if (match==null) total else seen).put("data",out).put("savedAt",h.getLong("time")).put("extra",h.optJSONObject("extra"))
    }

    suspend fun save(
        part:DownloadPart, force:Boolean, home:(()->HomeCopy)?=null,
        fetch:(Map<String,String>)->JSONObject, extra:()->JSONObject = { JSONObject() }, progress:(DownloadProgress)->Unit
    ):DownloadInfo {
        val prefix=part.name+"."+UUID.randomUUID()
        val previous=synchronized(lock) { runCatching { header(part)?.let(::info) }.getOrNull() }
        val chunks=mutableListOf<File>()
        var count=0
        var size=0L
        val ranges=JSONArray()
        var pending=JSONArray()
        var committed=false
        fun flush() {
            if (pending.length()==0) return
            val file=File(dir,"$prefix.${chunks.size}")
            val ids=pending.objects().mapNotNull { it.taskId(part.id) }
            ranges.put(if (ids.isEmpty()) JSONObject.NULL else JSONArray().put(ids.min()).put(ids.max()))
            val bytes=seal(file.name,pending.toString())
            synchronized(lock) {
                check(!closed)
                dir.mkdirs()
                chunks+=file
                file.writeBytes(bytes)
            }
            size+=bytes.size
            pending=JSONArray()
        }
        fun append(rows:List<JSONObject>,total:Int?) {
            for (row in rows) {
                pending.put(row)
                count++
                if (pending.length()==downloadChunk) flush()
            }
            progress(DownloadProgress(count,total,size))
        }
        try {
            val incremental=if (part==DownloadPart.HOME) {
                append(listOf(requireNotNull(home).invoke().json()),1)
                false
            } else {
                val recent=previous?.takeIf { !force && System.currentTimeMillis()-it.fullTime in 0 until 86_400_000L }
                collectDownload(part,recent?.count,{ start ->
                    requireNotNull(page(part,start,downloadChunk)).objects("data")
                },fetch,::append)
            }
            flush()
            val now=System.currentTimeMillis()
            val h=JSONObject().put("ranges",ranges).put("extra",extra()).put("prefix",prefix).put("count",count).put("bytes",size)
                .put("time",now).put("full",if (incremental) requireNotNull(previous).fullTime else now)
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                atomic(part.name,h)
                committed=true
                dir.listFiles()?.filter { it.name.startsWith(part.name+".") && !it.name.startsWith(prefix+".") }
                    ?.forEach { it.delete() }
            }
            return info(h)
        } finally {
            if (!committed) chunks.forEach { it.delete() }
        }
    }
}

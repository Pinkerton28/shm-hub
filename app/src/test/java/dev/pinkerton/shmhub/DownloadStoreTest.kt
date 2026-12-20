package dev.pinkerton.shmhub

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator
import java.time.LocalDate

class DownloadStoreTest {
    @get:Rule val folder=TemporaryFolder()
    private val key=KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val dir by lazy { folder.newFolder() }
    private val disk by lazy { DownloadStore(dir,key) }
    private val payments=DownloadPart.PAYMENTS

    private fun response(params:Map<String,String>,count:Int):JSONObject {
        val start=params.getValue("offset").toInt()
        val end=minOf(count,start+params.getValue("limit").toInt())
        val array=JSONArray()
        for (i in start until end) array.put(JSONObject().put("id",count-i).put("user_id",i%2+1)
            .put("money","10.50").put("pay_system_id","unit").put("date","2026-12-20").put("token","private"))
        return JSONObject().put("data",array).put("items",count)
    }

    @Test fun encryptedPagesAndSelectionSurviveRestart() = runBlocking {
        val options=DownloadOptions(setOf(payments),15,true)
        disk.configure(options)
        val steps=mutableListOf<Int>()
        disk.save(payments,false,fetch={response(it,209)}) { steps+=it.received }
        assertEquals(listOf(100,200,209),steps)
        assertFalse(dir.listFiles()!!.any { String(it.readBytes()).contains("2026-12-20") })
        val reopened=DownloadStore(dir,key)
        assertEquals(options,reopened.options())
        assertEquals(209,reopened.index().getValue(payments).count)
        val list=reopened.page(payments,95)!!.objects("data")
        assertEquals((114 downTo 90).toList(),list.map { it.getInt("id") })
        assertTrue(list.none { it.has("token") })
        val subset=reopened.page(payments,100,25) { it.getInt("user_id")==1 }!!
        assertEquals(105,subset.getInt("items"))
        assertEquals(5,subset.objects("data").size)
        reopened.configure(DownloadOptions(emptySet()))
        assertNull(reopened.page(payments))
        assertTrue(reopened.index().isEmpty())
    }

    @Test fun failedOrCancelledRefreshPreservesLastCompleteCopy() = runBlocking {
        disk.save(payments,false,fetch={response(it,125)}) {}
        for (error in listOf(IllegalStateException(),kotlinx.coroutines.CancellationException())) {
            val attempt=runCatching {
                disk.save(payments,true,fetch={ if (it["offset"]!="0") throw error else response(it,400) }) {}
            }
            assertSame(error,attempt.exceptionOrNull())
            assertEquals(125,disk.page(payments)!!.getInt("items"))
        }
        assertTrue(runCatching {
            disk.save(payments,true,fetch={ response(it+("offset" to "0"),200) }) {}
        }.isFailure)
        assertEquals(125,disk.index().getValue(payments).count)
    }

    @Test fun newPaymentNeedsOnlyOneNetworkPage() = runBlocking {
        fun rows(p:Map<String,String>,count:Int)=response(p,count).also { r ->
            r.objects("data").forEach { it.put("user_id",it.getInt("id")%2+1) }
        }
        disk.save(payments,true,fetch={rows(it,510)}) {}
        var requests=0
        disk.save(payments,false,fetch={requests++;rows(it,511)}) {}
        assertEquals(1,requests)
        assertEquals((511 downTo 1).toList(),disk.page(payments,0,600)!!.objects("data").map { it.getInt("id") })
        requests=0
        disk.save(payments,true,fetch={requests++;rows(it,408)}) {}
        assertEquals(5,requests)
        assertEquals(408,disk.page(payments)!!.getInt("items"))
    }

    @Test fun noCrossSessionOrTamperedData() = runBlocking {
        assertNotEquals(downloadScope("https://a","id"),downloadScope("https://b","id"))
        assertNotEquals(downloadScope("https://a","id"),downloadScope("https://a","other"))
        disk.save(payments,false,fetch={response(it,3)}) {}
        val f=dir.listFiles()!!.single { it.name.endsWith(".0") }
        val bytes=f.readBytes()
        f.writeBytes(bytes.also { it[17]=(it[17].toInt() xor 1).toByte() })
        assertTrue(runCatching { disk.page(payments) }.isFailure)
        assertTrue(disk.erase())
    }

    @Test fun templatesWithRunningTotalAndSensitiveFields() = runBlocking {
        val part=DownloadPart.TEMPLATES
        val list=mutableListOf<DownloadProgress>()
        disk.save(part,false,fetch={ p ->
            val start=p.getValue("offset").toInt()
            val n=if (start<100) 10 else 3
            val data=JSONArray()
            repeat(n) { data.put(JSONObject().put("id","t${start+it}").put("data","secret")) }
            JSONObject().put("data",data).put("items",start+n)
        }) { list+=it }
        assertTrue(list.all { it.total==null })
        assertEquals(103,list.last().received)
        assertFalse(disk.page(part)!!.toString().contains("secret"))
        val row=JSONObject("""{"server_id":7,"host":"ssh://admin:secret@example.org","settings":{"password":"secret"}}""")
        assertFalse(DownloadPart.SERVERS.project(row).toString().contains("secret"))
    }

    @Test fun homeAndScopedFilters() {
        val home=HomeCopy(Overview(20,25,mapOf("ACTIVE" to 12),mapOf(LocalDate.of(2026,12,20) to "1.25".toBigDecimal())),
            listOf(ShmPayment(12,5,"2.47".toBigDecimal(),"2026-12-20","unit")))
        assertEquals(home,HomeCopy.read(JSONObject(home.json().toString())))
        val match=ReadQuery(ReadSection.SERVICES,"user_id","7",status="ACTIVE").downloadFilter()!!
        assertTrue(match.matches(JSONObject("""{"user_id":7,"status":"ACTIVE"}""")))
        assertFalse(match.matches(JSONObject("""{"user_id":8,"status":"ACTIVE"}""")))
        assertNull(ReadQuery(ReadSection.EVENTS,"title","x").downloadFilter())
    }

    @Test fun lookupAcrossChunksAndEmptyLists() = runBlocking {
        disk.save(payments,false,fetch={response(it,205)}) {}
        assertEquals(2,disk.page(payments,limit=1,findId=2)!!.objects("data").single().getInt("id"))
        assertTrue(disk.page(payments,limit=1,findId=9999)!!.objects("data").isEmpty())
        disk.save(payments,true,fetch={response(it,0)}) {}
        assertEquals(0,disk.page(payments)!!.getInt("items"))
        assertEquals(0,disk.index().getValue(payments).count)
    }

    @Test fun changingTotalDoesNotReplaceCompleteData() = runBlocking {
        disk.save(payments,true,fetch={response(it,5)}) {}
        val failure=runCatching {
            disk.save(payments,true,fetch={response(it,if(it["offset"]=="0") 200 else 201)}) {}
        }
        assertTrue(failure.isFailure)
        assertEquals(5,disk.page(payments)!!.getInt("items"))
    }

    @Test fun malformedResponsesAndUnknownPreferencesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            DownloadOptions.read(DownloadOptions(minutes=-1).json())
        }
        assertThrows(IllegalArgumentException::class.java) { payments.project(JSONObject()) }
    }

    @Test fun cachedCatalogKeepsChildLinksButNoNestedConfiguration() {
        val raw=JSONObject("""{"service_id":2,"children":[{"service_id":4,"settings":{"secret":"private"}}]}""")
        val item=DownloadPart.CATALOG.project(raw)
        assertTrue(sectionRow(ReadSection.CATALOG,item,emptyMap()).hasChildren)
        assertFalse(item.toString().contains("private"))
    }
}

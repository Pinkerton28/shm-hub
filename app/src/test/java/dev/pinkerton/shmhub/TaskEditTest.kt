package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskEditTest {
    private val job = TaskTarget(TaskKind.CURRENT,7)
    private val queue = TaskTarget(TaskKind.QUEUE,7)
    private fun row(state:String) = JSONObject("""{"id":7,"status":"$state","event":{"name":"TASK","period":0},
        "settings":{"user_id":42,"token":"original"},"delayed":0}""")
    private fun source(state:String) = TaskSource(job,row(state))

    @Test fun actionsFollowWebStatus() {
        assertEquals(listOf(TaskAction.PAUSE),source("NEW").actions)
        assertEquals(listOf(TaskAction.PAUSE),source("DELAYED").actions)
        assertEquals(listOf(TaskAction.PAUSE,TaskAction.RETRY,TaskAction.SUCCESS),source("FAIL").actions)
        assertEquals(listOf(TaskAction.EDIT,TaskAction.RESUME,TaskAction.SUCCESS),source("PAUSED").actions)
        assertEquals(listOf(TaskAction.EDIT,TaskAction.RETRY,TaskAction.SUCCESS),source("STUCK").actions)
        assertTrue(source("SUCCESS").actions.isEmpty())
        val periodic = row("NEW").apply { getJSONObject("event").put("period",30) }
        assertTrue(TaskAction.DELETE in TaskSource(job,periodic).actions)
        assertTrue(TaskSource(TaskTarget(TaskKind.ARCHIVE,7),periodic).actions.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { TaskChange(TaskAction.DELETE,source("NEW")) }
    }

    @Test fun queueActionsCannotTargetJobs() {
        val active = TaskSource(queue,row("active"))
        val paused = TaskSource(queue,row("paused"))
        assertTrue(TaskAction.DELETE_QUEUE in paused.actions)
        assertFalse(TaskAction.DELETE_QUEUE in active.actions)
        assertThrows(IllegalArgumentException::class.java) { TaskChange(TaskAction.PAUSE,paused) }
        assertThrows(IllegalArgumentException::class.java) { TaskChange(TaskAction.DELETE_QUEUE,active) }
        assertEquals(1,TaskChange(TaskAction.STOP_QUEUE,active).body(null)!!.length())
        val finished = TaskSource(queue,row("active").put("finished_at","2026-12-01 10:00:00"))
        assertFalse(TaskAction.STOP_QUEUE in finished.actions)
    }

    @Test fun onlyExplicitAllOmitsUser() {
        fun create(id:Long?,all:Boolean,extra:String = "{}") = TaskChange(TaskAction.CREATE,title="Проба",
            group=3,owner=id,everyone=all,rate="0,0333",extra=extra).body(null)!!
        assertThrows(IllegalArgumentException::class.java) { create(null,false) }
        assertThrows(IllegalArgumentException::class.java) { create(0,false) }
        assertThrows(IllegalArgumentException::class.java) { create(42,true) }
        assertThrows(IllegalArgumentException::class.java) { create(42,false,"""{"user_id":0}""") }
        val single = create(42,false)
        assertEquals(42,single.getJSONObject("settings").getInt("user_id"))
        assertFalse(single.getJSONObject("settings").has("rate_limit"))
        val batch = create(null,true)
        assertEquals("job_users",batch.getJSONObject("event").getString("method"))
        assertFalse(batch.getJSONObject("settings").has("user_id"))
        assertEquals(0.0333,batch.getJSONObject("settings").getDouble("rate_limit"),0.000001)
    }

    @Test fun limitsAndPriority() {
        val active = TaskSource(queue,row("active"))
        val reset = TaskChange(TaskAction.RATE,active).body(null)!!
        assertTrue(reset.has("rate_limit") && reset.isNull("rate_limit"))
        for (rate in listOf("0","-1","0.0001","abc"))
            assertThrows(IllegalArgumentException::class.java) { TaskChange(TaskAction.RATE,active,rate=rate) }
        for (p in listOf("-1","10001"))
            assertThrows(IllegalArgumentException::class.java) {
                TaskChange(TaskAction.CREATE,title="Задача",owner=42,group=3,priority=p)
            }
    }

    @Test fun editsPreserveSecretsAndAudience() {
        val paused = source("PAUSED")
        fun edit(text:String) = TaskChange(TaskAction.EDIT,paused,delayed="5",documents=mapOf("settings" to text))
        assertThrows(IllegalArgumentException::class.java) { edit("""{"token":"Скрыто"}""") }
        val cmd = edit("""{"user_id":42,"token":"Скрыто","extra":1}""")
        val body = cmd.body(row("PAUSED"))!!
        assertEquals("original",body.getJSONObject("settings").getString("token"))
        assertEquals(5,body.getInt("delayed"))
        val gateway = TaskGateway({ _,_ -> JSONObject().put("data",JSONArray().put(row("NEW"))) },
            { _,_ -> error("Запись недопустима") })
        assertThrows(ConnectionIssue.Failure::class.java) { gateway.apply(cmd) }
        assertThrows(ConnectionIssue.Failure::class.java) { cmd.claim() }
    }
}

package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskDetailsTest {
    private fun data(vararg rows: JSONObject) = JSONObject().put("data", JSONArray(rows.toList()))

    @Test fun progressMatchesWebAndFinishingOverridesPaused() {
        val row = JSONObject("""{"id":7,"status":"paused","total_added":6,"cnt_success":2,
            "cnt_skipped":2,"cnt_fail":1,"cnt_pending":1,"rate_limit":null}""")
        assertEquals("Пауза", row.queueState())
        val target = TaskTarget(TaskKind.QUEUE,7)
        val card = taskDetails(target,data(row.put("finished_at","2026-12-01 10:00:00")))
        assertEquals("Завершено", card.status)
        assertEquals("67%", card.progress!!.label)
        assertEquals(8,card.counters.size)
        assertEquals("Без ограничений", card.fields.single { it.label == "Rate limit" }.text)
        assertEquals(listOf("queue:7>Задачи/Текущие задачи","queue:7>Задачи/Архив задач"),card.links.map { it.route })
        assertNull(JSONObject().queueProgress().fraction)
        assertEquals("Выполняется", JSONObject().put("status","active").queueState())
    }

    @Test fun separateArchiveAndOriginalIdsAndReadNestedService() {
        val row = JSONObject("""{"id":18,"spool_id":375,"user_id":9,"queue_id":7,"status":"SUCCESS",
            "event":{"title":"Задача","name":"TASK","period":30},"settings":{"user_service_id":38,
            "password":"private-test"},"response":{"pipeline_id":732,"token":"private-test"}}""")
        val response = data(row)
        val target = readResponse(ReadQuery(ReadSection.ARCHIVE),response).rows.single().task!!
        assertEquals(18L,target.id)
        assertEquals("Задача #375",target.title)
        assertEquals(target,TaskTarget.parse(target.route))
        val card = taskDetails(target,response)
        assertEquals(732L,card.pipeline)
        assertEquals(3,card.documents.size)
        assertFalse(card.documents.values.any { it.contains("private-test") })
        assertEquals(listOf("user:9","service:38:9","queue:7"),card.links.map { it.route })
        assertEquals("30",card.fields.single { it.label == "Периодичность (сек)" }.text)
        assertThrows(ConnectionIssue.Failure::class.java) { taskDetails(target.copy(original=376),response) }
        assertThrows(ConnectionIssue.Failure::class.java) { taskDetails(target.copy(id=19),response) }
    }

    @Test fun jobsWithoutLogsAndEmptyStatuses() {
        val row = JSONObject("""{"id":37,"user_id":9,"status":"DELAYED","delayed":"2026-12-22",
            "event":{"name":"TASK"},"settings":{"from_user_id":4}}""")
        val card = taskDetails(TaskTarget(TaskKind.CURRENT,37),data(row))
        assertNull(card.pipeline)
        assertFalse(card.documents.containsKey("Response"))
        assertEquals("2026-12-22",card.fields.single { it.label=="Отложена" }.text)
        val counts = statusCounts(data(JSONObject("""{"status":"DELAYED","cnt":4}""")))
        assertEquals(4L,counts["DELAYED"])
        assertEquals(0L,counts["NEW"])
    }

    @Test fun consoleUsesByteOffsetsAndStopsAtEnd() {
        val log = TaskLog()
        val message = "Начало\nстрока".toByteArray()
        assertEquals(1,log.offset)
        assertTrue(log.append(LogChunk(message.copyOfRange(0,3),false)))
        assertEquals(4,log.offset)
        assertTrue(log.append(LogChunk(message.copyOfRange(3,message.size),false)))
        assertEquals(message.size+1,log.offset)
        assertTrue(log.append(LogChunk("\nAuthorization: private-test".toByteArray(),true)))
        assertTrue(log.finished)
        assertEquals(listOf("Начало","строка","Скрыто"),log.lines())
        assertFalse(log.append(LogChunk(message,true)))
        assertEquals("https://admin.example.org/shm/admin/console.cgi?id=15&offset=1",
            endpointUrl(serverAddress("admin.example.org"),Endpoint.CONSOLE,mapOf("id" to "15","offset" to "1")))
    }

    @Test fun nestedFiltersKeepQueueAndArchiveIdsDistinct() {
        val byCode = ReadQuery(ReadSection.ARCHIVE,"name","cReA")
        assertEquals("%CREA%",JSONObject(byCode.parameters().getValue("filter"))
            .getJSONObject("event").getJSONObject("name").getString("-like"))
        val byTitle = ReadQuery(ReadSection.JOBS,"title","письмо")
        assertEquals("%письмо%",JSONObject(byTitle.parameters().getValue("filter"))
            .getJSONObject("event").getJSONObject("title").getString("-like"))
        val archive = ReadQuery(ReadSection.ARCHIVE,"spool_id","316",status="SKIPPED")
        val filter = JSONObject(archive.parameters().getValue("filter"))
        assertEquals("316",filter.getString("spool_id"))
        assertEquals("SKIPPED",filter.getString("status"))
        assertFalse(filter.has("id"))
    }
}

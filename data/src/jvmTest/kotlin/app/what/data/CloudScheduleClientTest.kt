package app.what.data

import app.what.data.adapters.AdaptedScheduleService
import app.what.data.remote.CloudScheduleClient
import app.what.domain.models.ScheduleResponse
import app.what.schedule.core.clients.ScheduleClient
import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.GroupDto
import app.what.schedule.core.models.TeacherDto
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CloudScheduleClientTest {

    private val httpClient = HttpClient(CIO)

    @Test
    fun testCloudClientRksi() = runBlocking {
        val client = CloudScheduleClient("rksi", httpClient)
        val groups = client.getGroups()
        println("Fetched ${groups.size} RKSI groups from cloud")
        assertTrue(groups.isNotEmpty(), "RKSI groups should not be empty")

        val teachers = client.getTeachers()
        println("Fetched ${teachers.size} RKSI teachers from cloud")
        assertTrue(teachers.isNotEmpty(), "RKSI teachers should not be empty")

        val schedule = client.getGroupSchedule("БД-11", true)
        println("Fetched ${schedule.size} days for group БД-11")
        assertTrue(schedule.isNotEmpty(), "Schedule for БД-11 should not be empty")
        val totalLessons = schedule.sumOf { it.lessons.size }
        println("Total lessons for БД-11: $totalLessons")
        assertTrue(totalLessons > 0, "Lessons should not be empty")
    }

    @Test
    fun testCloudClientDgtu() = runBlocking {
        val client = CloudScheduleClient("dgtu", httpClient)
        val groups = client.getGroups()
        println("Fetched ${groups.size} DGTU groups from cloud")
        assertTrue(groups.isNotEmpty(), "DGTU groups should not be empty")
    }

    @Test
    fun testAdaptedScheduleServiceWithCloud() = runBlocking {
        val cloudClient = CloudScheduleClient("rksi", httpClient)
        val dummyLiveClient = object : ScheduleClient {
            override suspend fun getGroups(): List<GroupDto> = emptyList()
            override suspend fun getTeachers(): List<TeacherDto> = emptyList()
            override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> = throw RuntimeException("Live offline")
            override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> = throw RuntimeException("Live offline")
        }

        val service = AdaptedScheduleService(dummyLiveClient, cloudClient)
        val groups = service.getGroups()
        assertTrue(groups.isNotEmpty(), "AdaptedScheduleService should return groups from cloud")

        val response = service.getGroupSchedule("БД-11", true)
        assertTrue(response is ScheduleResponse.Available.FromSource, "Should return Available.FromSource from cloud")
        println("AdaptedScheduleService loaded ${response.schedules.size} days")
    }

    @Test
    fun testAdaptedScheduleServiceDoesNotDuplicateCloudFallbackOnFailure() = runBlocking {
        val cloudCalls = AtomicInteger(0)
        val liveCalls = AtomicInteger(0)

        val fakeCloud = object : ScheduleClient {
            override suspend fun getGroups(): List<GroupDto> = emptyList()
            override suspend fun getTeachers(): List<TeacherDto> = emptyList()
            override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> {
                cloudCalls.incrementAndGet()
                throw RuntimeException("Cloud offline")
            }
            override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> {
                cloudCalls.incrementAndGet()
                throw RuntimeException("Cloud offline")
            }
        }
        val fakeLive = object : ScheduleClient {
            override suspend fun getGroups(): List<GroupDto> = emptyList()
            override suspend fun getTeachers(): List<TeacherDto> = emptyList()
            override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> {
                liveCalls.incrementAndGet()
                throw RuntimeException("Live offline")
            }
            override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> {
                liveCalls.incrementAndGet()
                throw RuntimeException("Live offline")
            }
        }

        val service = AdaptedScheduleService(fakeLive, fakeCloud)
        val res = service.getTeacherSchedule("84", true)

        assertTrue(res is ScheduleResponse.Error, "Expected Error when both cloud and live fail")
        assertEquals(1, cloudCalls.get(), "Cloud client must be queried only once, not twice")
        assertEquals(1, liveCalls.get(), "Live client must be queried once")
    }

    @Test
    fun testCloudScheduleClientCoalescesMetaAndSkipsCatalogOnNetworkError() = runBlocking {
        val metaHits = AtomicInteger(0)
        val teachersCatalogHits = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/meta.json") { ex ->
            metaHits.incrementAndGet()
            Thread.sleep(100)
            val body = """{"lastSync":"2099-01-01T00:00:00Z","status":"SUCCESS","groupCount":1,"teacherCount":1}"""
                .toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/teachers/84.json") { ex ->
            ex.sendResponseHeaders(500, -1)
        }
        server.createContext("/teachers/missing404.json") { ex ->
            ex.sendResponseHeaders(404, -1)
        }
        server.createContext("/teachers.json") { ex ->
            teachersCatalogHits.incrementAndGet()
            val body = "[]".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val client = CloudScheduleClient(
                institutionId = "rksi",
                httpClient = httpClient,
                customBaseUrls = listOf(baseUrl),
                includeDefaultMirrors = false
            )

            val metas = (1..4).map { async { client.getMeta() } }.awaitAll()
            assertTrue(metas.all { it != null }, "All concurrent getMeta calls should succeed")
            assertEquals(1, metaHits.get(), "Concurrent getMeta calls must coalesce into 1 HTTP request")

            val errSchedules = client.getTeacherSchedule("84", true)
            assertTrue(errSchedules.isEmpty())
            assertEquals(0, teachersCatalogHits.get(), "Server/network error (500) must not trigger teachers.json lookup")

            val notFoundSchedules = client.getTeacherSchedule("missing404", true)
            assertTrue(notFoundSchedules.isEmpty())
            assertEquals(1, teachersCatalogHits.get(), "Explicit 404 should fall back to teachers.json once")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `AdaptedScheduleService uses valid cloud schedule when meta json fails without waiting on live fallback`() = runBlocking {
        val liveCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/meta.json") { ex ->
            ex.sendResponseHeaders(500, -1)
        }
        server.createContext("/groups/69.json") { ex ->
            val body = """
                [
                  {
                    "date": "2026-12-12",
                    "scheduleType": "COMMON",
                    "lessons": [
                      {
                        "date": "2026-12-12",
                        "number": 1,
                        "startTime": "08:00",
                        "endTime": "09:30",
                        "subject": "Программирование",
                        "type": "LECTURE",
                        "otUnits": [{"teacher": "Иванов И.И.", "group": "ИС-33", "room": "101"}]
                      }
                    ]
                  }
                ]
            """.trimIndent().toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val cloudClient = CloudScheduleClient(
                institutionId = "rksi",
                httpClient = httpClient,
                customBaseUrls = listOf(baseUrl),
                includeDefaultMirrors = false
            )
            val liveClient = object : ScheduleClient {
                override suspend fun getGroups(): List<GroupDto> = emptyList()
                override suspend fun getTeachers(): List<TeacherDto> = emptyList()
                override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> {
                    liveCalls.incrementAndGet()
                    throw RuntimeException("Should not hit live parser when group JSON succeeded")
                }
                override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> {
                    liveCalls.incrementAndGet()
                    throw RuntimeException("Should not hit live parser")
                }
            }

            val service = AdaptedScheduleService(liveClient, cloudClient)
            val res = service.getGroupSchedule("69", true)
            assertTrue(res is ScheduleResponse.Available.FromSource, "Expected cloud response even when meta.json returns 500")
            assertEquals(1, res.schedules.size)
            assertEquals(0, liveCalls.get(), "Live parser must not be called when cloud schedule loaded cleanly")
        } finally {
            server.stop(0)
        }
    }
}

package app.what.schedule.rgups

import app.what.schedule.core.cache.FileCache
import app.what.schedule.core.cache.NoOpFileCache
import app.what.schedule.core.clients.ScheduleClient
import app.what.schedule.core.models.*
import app.what.schedule.rgups.models.*
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.parameters
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json

class RGUPSScheduleClient(
    private val client: HttpClient,
    private val baseUrl: String = "https://www.rgups.ru",
    private val fileCache: FileCache = NoOpFileCache(),
    private val log: ((String) -> Unit)? = null
) : ScheduleClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        coerceInputValues = true
    }

    private var cachedGroups: List<RgupsGroup>? = null
    private val groupsMutex = Mutex()

    private val cachedTeachers = mutableSetOf<String>()

    suspend fun getRgupsGroups(): List<RgupsGroup> {
        cachedGroups?.let { return it }
        return groupsMutex.withLock {
            cachedGroups?.let { return it }

            val cacheKey = "rgups_internal_groups.json"
            val cachedBytes = fileCache.get(cacheKey)
            if (cachedBytes != null) {
                try {
                    val parsed = json.decodeFromString<List<RgupsGroup>>(cachedBytes.decodeToString())
                    if (parsed.isNotEmpty()) {
                        cachedGroups = parsed
                        return parsed
                    }
                } catch (_: Exception) {}
            }

            try {
                log?.invoke("Fetching faculties from RGUPS...")
                val initialHtml = client.get("$baseUrl/services/time/").bodyAsText()
                val faculties = RgupsHtmlParser.parseFaculties(initialHtml)
                log?.invoke("Found ${faculties.size} faculties")

                val eduTypes = listOf("internal", "distance")
                val facultySemaphore = Semaphore(4)
                val groupsFromAllFaculties = coroutineScope {
                    faculties.map { fac ->
                        async {
                            facultySemaphore.withPermit {
                                val facGroups = mutableListOf<RgupsGroup>()
                                for (eduType in eduTypes) {
                                    try {
                                        val courseResp = client.submitForm(
                                            url = "$baseUrl/services/time/",
                                            formParameters = parameters {
                                                append("action", "course")
                                                append("fac-id", fac.id)
                                                append("edu-type", eduType)
                                            }
                                        ).bodyAsText()
                                        val courses = RgupsHtmlParser.parseCourses(courseResp).ifEmpty { listOf(1, 2, 3, 4, 5) }

                                        for (courseId in courses) {
                                            try {
                                                val groupsResp = client.submitForm(
                                                    url = "$baseUrl/services/time/",
                                                    formParameters = parameters {
                                                        append("action", "groups")
                                                        append("fac-id", fac.id)
                                                        append("course-id", courseId.toString())
                                                        append("edu-type", eduType)
                                                    }
                                                ).bodyAsText()
                                                val groups = RgupsHtmlParser.parseGroups(groupsResp, fac.id, courseId, eduType)
                                                facGroups.addAll(groups)
                                            } catch (_: Exception) {}
                                        }
                                    } catch (_: Exception) {}
                                }
                                facGroups
                            }
                        }
                    }.awaitAll().flatten()
                }

                val distinctGroups = groupsFromAllFaculties.distinctBy { it.id }.sortedBy { it.name }
                if (distinctGroups.isNotEmpty()) {
                    fileCache.put(cacheKey, json.encodeToString(distinctGroups).encodeToByteArray(), ttlMillis = 12 * 60 * 60 * 1000L)
                    cachedGroups = distinctGroups
                }
                distinctGroups
            } catch (e: Exception) {
                log?.invoke("Error fetching RGUPS groups: ${e.message}")
                emptyList()
            }
        }
    }

    override suspend fun getGroups(): List<GroupDto> {
        val rgupsGroups = getRgupsGroups()
        return rgupsGroups.map { g ->
            GroupDto(
                id = g.id,
                name = g.name,
                course = g.courseId
            )
        }
    }

    override suspend fun getTeachers(): List<TeacherDto> {
        if (cachedTeachers.isNotEmpty()) {
            return cachedTeachers.map { TeacherDto(id = it, name = it) }.sortedBy { it.name }
        }
        val cacheKey = "rgups_teachers.json"
        val cachedBytes = fileCache.get(cacheKey)
        if (cachedBytes != null) {
            try {
                val list = json.decodeFromString<List<TeacherDto>>(cachedBytes.decodeToString())
                list.forEach { cachedTeachers.add(it.name) }
                return list
            } catch (_: Exception) {}
        }
        return emptyList()
    }

    override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> {
        val rgupsGroups = getRgupsGroups()
        val target = resolveGroup(group, rgupsGroups) ?: return emptyList()

        return try {
            val responseHtml = client.submitForm(
                url = "$baseUrl/services/time/",
                formParameters = parameters {
                    append("action", "timetable")
                    append("fac-id", target.facId)
                    append("course-id", target.courseId.toString())
                    append("group-id", target.id)
                    append("edu-type", target.eduType)
                }
            ).bodyAsText()

            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            val schedule = RgupsHtmlParser.parseTimetable(responseHtml, today, target.name)
            schedule.forEach { day ->
                day.lessons.forEach { lesson ->
                    lesson.otUnits.forEach { unit ->
                        val teachers = unit.teacher.split(Regex("""[,;\n/]"""))
                            .map { it.replace(Regex("""\[.*?\]"""), "").trim() }
                            .filter { it.isNotBlank() && it != "—" && it != "-" && it != "_" }
                        teachers.forEach { cachedTeachers.add(it) }
                    }
                }
            }
            schedule
        } catch (e: Exception) {
            log?.invoke("Error fetching RGUPS schedule for group $group: ${e.message}")
            emptyList()
        }
    }

    override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> {
        val safeTeacherId = teacher.trim().replace("/", "_").replace("\\", "_")
        val cacheKey = "rgups_teacher_$safeTeacherId.json"
        val cachedBytes = fileCache.get(cacheKey)
        if (cachedBytes != null) {
            try {
                return json.decodeFromString<List<DayScheduleDto>>(cachedBytes.decodeToString())
            } catch (_: Exception) {}
        }
        return emptyList()
    }

    private fun resolveGroup(query: String, groups: List<RgupsGroup>): RgupsGroup? {
        val trimmed = query.trim()
        groups.firstOrNull { it.id == trimmed }?.let { return it }
        return groups.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: groups.firstOrNull { it.name.startsWith(trimmed, ignoreCase = true) }
            ?: groups.firstOrNull { it.name.contains(trimmed, ignoreCase = true) }
    }
}

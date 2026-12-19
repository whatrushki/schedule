package app.what.schedule.rgups

import app.what.schedule.core.cache.FileCache
import app.what.schedule.core.cache.NoOpFileCache
import app.what.schedule.core.clients.ScheduleClient
import app.what.schedule.core.models.*
import app.what.schedule.rgups.models.*
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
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
import kotlinx.datetime.LocalDate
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

    private val scheduleUrl: String get() = "$baseUrl/services/schedule/"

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
                log?.invoke("Fetching faculties from RGUPS ($scheduleUrl)...")
                val initialHtml = client.get(scheduleUrl).bodyAsText()
                val facultyEduPairs = RgupsHtmlParser.parseFacultiesByEduType(initialHtml)
                log?.invoke("Found ${facultyEduPairs.size} faculty/eduType entries")

                val semaphore = Semaphore(4)
                val groupsFromAllFaculties = coroutineScope {
                    facultyEduPairs.map { (fac, eduType) ->
                        async {
                            semaphore.withPermit {
                                val facGroups = mutableListOf<RgupsGroup>()
                                try {
                                    val coursesJson = client.submitForm(
                                        url = scheduleUrl,
                                        formParameters = parameters {
                                            append("action", "get-courses")
                                            append("eduType", eduType)
                                            append("facId", fac.id)
                                        }
                                    ) {
                                        header("X-Requested-With", "XMLHttpRequest")
                                    }.bodyAsText().trim()

                                    if (coursesJson.startsWith("{")) {
                                        val byCourse = json.decodeFromString<Map<String, List<RgupsCourseGroup>>>(coursesJson)
                                        for ((courseKey, groups) in byCourse) {
                                            val courseId = courseKey.trim().toIntOrNull() ?: 0
                                            for (g in groups) {
                                                val title = g.title.trim()
                                                if (title.isNotEmpty()) {
                                                    facGroups.add(
                                                        RgupsGroup(
                                                            id = g.id.toString(),
                                                            name = title,
                                                            courseId = courseId,
                                                            facId = fac.id,
                                                            eduType = eduType
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } catch (e: Exception) {
                                    log?.invoke("Error fetching RGUPS groups for fac=${fac.id} ($eduType): ${e.message}")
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
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            val visitId = if (target.eduType == "distance") {
                resolveActiveVisitId(target.id, today) ?: return emptyList()
            } else null

            val responseHtml = client.submitForm(
                url = scheduleUrl,
                formParameters = parameters {
                    append("action", "show-timetable")
                    append("eduType", target.eduType)
                    append("groupId", target.id)
                    if (visitId != null) append("visitId", visitId.toString())
                }
            ) {
                header("X-Requested-With", "XMLHttpRequest")
            }.bodyAsText()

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

    private suspend fun resolveActiveVisitId(groupId: String, today: LocalDate): Int? {
        return try {
            val visitsJson = client.submitForm(
                url = scheduleUrl,
                formParameters = parameters {
                    append("action", "get-visits")
                    append("eduType", "distance")
                    append("groupId", groupId)
                }
            ) {
                header("X-Requested-With", "XMLHttpRequest")
            }.bodyAsText().trim()

            if (!visitsJson.startsWith("[")) return null
            val visits = json.decodeFromString<List<RgupsVisit>>(visitsJson)
            if (visits.isEmpty()) return null

            val parsed = visits.map { visit ->
                val range = parseVisitRange(visit.date)
                visit to range
            }
            parsed.firstOrNull { (_, range) -> range != null && today in range.first..range.second }?.first?.id
                ?: parsed.firstOrNull { (_, range) -> range != null && range.first >= today }?.first?.id
                ?: visits.last().id
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVisitRange(raw: String): Pair<LocalDate, LocalDate>? {
        val parts = raw.split("-").map { it.trim() }
        if (parts.size != 2) return null
        val start = parseShortRuDate(parts[0]) ?: return null
        val end = parseShortRuDate(parts[1]) ?: return null
        return start to end
    }

    private fun parseShortRuDate(raw: String): LocalDate? {
        val nums = raw.split(".").mapNotNull { it.trim().toIntOrNull() }
        if (nums.size != 3) return null
        val year = if (nums[2] < 100) 2000 + nums[2] else nums[2]
        return runCatching { LocalDate(year, nums[1], nums[0]) }.getOrNull()
    }

    private fun resolveGroup(query: String, groups: List<RgupsGroup>): RgupsGroup? {
        val trimmed = query.trim()
        groups.firstOrNull { it.id == trimmed }?.let { return it }
        return groups.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: groups.firstOrNull { it.name.startsWith(trimmed, ignoreCase = true) }
            ?: groups.firstOrNull { it.name.contains(trimmed, ignoreCase = true) }
    }
}

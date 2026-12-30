package app.what.schedule.sfedu.ifispn

import app.what.schedule.core.cache.FileCache
import app.what.schedule.core.cache.NoOpFileCache
import app.what.schedule.core.clients.ScheduleClient
import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.GroupDto
import app.what.schedule.core.models.LessonDto
import app.what.schedule.core.models.LessonStateDto
import app.what.schedule.core.models.LessonTypeDto
import app.what.schedule.core.models.LessonsScheduleTypeDto
import app.what.schedule.core.models.OneTimeUnitDto
import app.what.schedule.core.models.TeacherDto
import app.what.schedule.core.pdf.NoOpPdfReader
import app.what.schedule.core.pdf.PdfPage
import app.what.schedule.core.pdf.PdfReader
import app.what.schedule.core.pdf.PdfTable
import com.fleeksoft.ksoup.Ksoup
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/**
 * Local & cloud-sync KMP schedule client for SFedU IFiSPN
 * (https://sfedu.ru/s7/schedule?esEsId=3&tfTfId=1).
 *
 * Parses Word-exported PDFs directly via [PdfReader] (pure-Kotlin extractor
 * with platform zlib inflate on Android/JVM; [NoOpPdfReader] fallback on Wasm/iOS).
 */
class SFEDUIfispnScheduleClient(
    private val client: HttpClient,
    private val baseUrl: String = "https://sfedu.ru",
    private val fileCache: FileCache = NoOpFileCache(),
    pdfReader: PdfReader? = null,
    private val log: ((String) -> Unit)? = null
) : ScheduleClient {

    private val reader: PdfReader = pdfReader ?: NoOpPdfReader()
    private val listingUrl = "$baseUrl/s7/schedule?esEsId=3&tfTfId=1"

    data class Snapshot(
        val groups: List<GroupDto>,
        val teachers: List<TeacherDto>,
        val groupSchedules: Map<String, List<DayScheduleDto>>,
        val teacherSchedules: Map<String, List<DayScheduleDto>>
    )

    data class PdfFileMeta(
        val url: String,
        val name: String,
        val isSession: Boolean,
        val isMaster: Boolean,
        val isAsp: Boolean,
        val course: Int
    )

    private data class RecurringLesson(
        val weekday: DayOfWeek,
        val number: Int,
        val startTime: LocalTime,
        val endTime: LocalTime,
        val subject: String,
        val teacher: String,
        val room: String,
        val type: LessonTypeDto,
        val additional: String,
        val startBound: LocalDate?,
        val endBound: LocalDate?
    )

    private data class SessionLesson(
        val date: LocalDate,
        val number: Int,
        val startTime: LocalTime,
        val endTime: LocalTime,
        val subject: String,
        val teacher: String,
        val room: String,
        val type: LessonTypeDto,
        val additional: String
    )

    private val cacheMutex = Mutex()
    private var cachedSnapshot: Snapshot? = null
    private var cachedAtMs: Long = 0L

    override suspend fun getGroups(): List<GroupDto> = loadSnapshot().groups

    override suspend fun getTeachers(): List<TeacherDto> = loadSnapshot().teachers

    override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> {
        val snap = loadSnapshot()
        snap.groupSchedules[group]?.let { return it }
        val matched = snap.groups.firstOrNull {
            it.id == group || it.name.equals(group, ignoreCase = true)
        } ?: return emptyList()
        return snap.groupSchedules[matched.id]
            ?: snap.groupSchedules[matched.name]
            ?: emptyList()
    }

    override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> {
        val snap = loadSnapshot()
        snap.teacherSchedules[teacher]?.let { return it }
        val matched = snap.teachers.firstOrNull {
            it.id == teacher || it.name.equals(teacher, ignoreCase = true)
        } ?: return emptyList()
        return snap.teacherSchedules[matched.id]
            ?: snap.teacherSchedules[matched.name]
            ?: emptyList()
    }

    suspend fun loadSnapshot(forceRefresh: Boolean = false): Snapshot {
        if (reader is NoOpPdfReader) {
            return Snapshot(emptyList(), emptyList(), emptyMap(), emptyMap())
        }
        val nowMs = Clock.System.now().toEpochMilliseconds()
        cachedSnapshot?.let { snap ->
            if (!forceRefresh && nowMs - cachedAtMs < MEMORY_TTL_MS && snap.groups.isNotEmpty()) {
                return snap
            }
        }
        return cacheMutex.withLock {
            cachedSnapshot?.let { snap ->
                val cur = Clock.System.now().toEpochMilliseconds()
                if (!forceRefresh && cur - cachedAtMs < MEMORY_TTL_MS && snap.groups.isNotEmpty()) {
                    return@withLock snap
                }
            }
            val loaded = fetchAndParseAll(forceRefresh)
            if (loaded.groups.isNotEmpty()) {
                cachedSnapshot = loaded
                cachedAtMs = Clock.System.now().toEpochMilliseconds()
            }
            loaded
        }
    }

    private suspend fun fetchAndParseAll(forceRefresh: Boolean): Snapshot {
        val htmlBytes = fetchWithCache("sfedu_ifispn_listing.html", listingUrl, LISTING_TTL_MS, forceRefresh)
        val html = htmlBytes.decodeToString()
        val files = parseFileList(html)
        log?.invoke("Found ${files.size} PDF files on $listingUrl")
        if (files.isEmpty()) {
            return Snapshot(emptyList(), emptyList(), emptyMap(), emptyMap())
        }

        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val regularByGroup = LinkedHashMap<String, MutableList<RecurringLesson>>()
        val sessionByGroup = LinkedHashMap<String, MutableList<SessionLesson>>()
        val courseByGroup = HashMap<String, Int>()

        for (meta in files) {
            val cacheKey = "sfedu_ifispn_${sanitizeId(meta.name)}.pdf"
            val pdfBytes = runCatching {
                fetchWithCache(cacheKey, meta.url, PDF_TTL_MS, forceRefresh)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                log?.invoke("Failed to download ${meta.name}: ${err.message}")
            }.getOrNull() ?: continue

            val pages = runCatching { reader.readPages(pdfBytes) }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    log?.invoke("Failed to parse PDF ${meta.name}: ${err.message}")
                }.getOrNull() ?: continue

            if (meta.isSession) {
                val parsed = parseSessionPages(pages, meta, today)
                log?.invoke("[session] ${meta.name}: ${parsed.size} groups, ${parsed.values.sumOf { it.size }} entries")
                parsed.forEach { (g, items) ->
                    sessionByGroup.getOrPut(g) { mutableListOf() }.addAll(items)
                    courseByGroup.getOrPut(g) { meta.course }
                }
            } else {
                val parsed = parseRegularPages(pages, meta, today)
                log?.invoke("[regular] ${meta.name}: ${parsed.size} groups, ${parsed.values.sumOf { it.size }} entries")
                parsed.forEach { (g, items) ->
                    regularByGroup.getOrPut(g) { mutableListOf() }.addAll(items)
                    courseByGroup.getOrPut(g) { meta.course }
                }
            }
        }

        return buildSnapshot(regularByGroup, sessionByGroup, courseByGroup, today)
    }

    /**
     * Parses pre-downloaded PDF bytes directly (used by unit/JVM tests and custom callers).
     */
    internal fun parseDocumentsForTest(
        docs: List<Pair<PdfFileMeta, ByteArray>>,
        today: LocalDate = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    ): Snapshot {
        val regularByGroup = LinkedHashMap<String, MutableList<RecurringLesson>>()
        val sessionByGroup = LinkedHashMap<String, MutableList<SessionLesson>>()
        val courseByGroup = HashMap<String, Int>()
        for ((meta, bytes) in docs) {
            val pages = reader.readPages(bytes)
            if (meta.isSession) {
                parseSessionPages(pages, meta, today).forEach { (g, items) ->
                    log?.invoke("[session] ${meta.name}: $g -> ${items.size}")
                    sessionByGroup.getOrPut(g) { mutableListOf() }.addAll(items)
                    courseByGroup.getOrPut(g) { meta.course }
                }
            } else {
                parseRegularPages(pages, meta, today).forEach { (g, items) ->
                    regularByGroup.getOrPut(g) { mutableListOf() }.addAll(items)
                    courseByGroup.getOrPut(g) { meta.course }
                }
            }
        }
        return buildSnapshot(regularByGroup, sessionByGroup, courseByGroup, today)
    }

    internal fun parseFileList(html: String): List<PdfFileMeta> {
        val doc = Ksoup.parse(html)
        val seen = HashSet<String>()
        val result = mutableListOf<PdfFileMeta>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("href").trim()
            if (!DOWNLOAD_LINK_REGEX.matches(href)) continue
            if (!seen.add(href)) continue
            val name = cleanText(a.text())
            if (!name.lowercase().endsWith(".pdf")) continue
            val lower = name.lowercase()
            result.add(
                PdfFileMeta(
                    url = if (href.startsWith("http")) href else "$baseUrl$href",
                    name = name,
                    isSession = SESSION_KEYWORDS.any { lower.contains(it) },
                    isMaster = lower.contains("маг"),
                    isAsp = lower.contains("асп"),
                    course = extractCourse(lower)
                )
            )
        }
        return result
    }

    private suspend fun fetchWithCache(
        cacheKey: String,
        url: String,
        ttlMs: Long,
        forceRefresh: Boolean
    ): ByteArray {
        if (!forceRefresh) {
            fileCache.get(cacheKey)?.let { if (it.size > 200) return it }
        }
        var lastError: Throwable? = null
        for (attempt in 1..4) {
            try {
                val resp = client.get(url)
                if (resp.status.isSuccess()) {
                    val bytes = resp.bodyAsBytes()
                    if (bytes.size > 200) {
                        fileCache.put(cacheKey, bytes, ttlMs)
                        return bytes
                    }
                    lastError = IllegalStateException("Empty response (${bytes.size} bytes) for $url")
                } else {
                    lastError = IllegalStateException("HTTP ${resp.status.value} for $url")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
            }
            delay(500L * attempt)
        }
        // Fallback to stale cache if present
        fileCache.get(cacheKey)?.let { if (it.size > 200) return it }
        throw lastError ?: IllegalStateException("Failed to fetch $url")
    }

    private fun parseRegularPages(
        pages: List<PdfPage>,
        fileMeta: PdfFileMeta,
        today: LocalDate
    ): Map<String, List<RecurringLesson>> {
        val result = LinkedHashMap<String, MutableList<RecurringLesson>>()
        var currentGroup: String? = null
        var currentWeekday: DayOfWeek? = null

        for (page in pages) {
            // Avoid resetting weekday only when header matches exactly; session pages also skip irrelevant lines
            val headerEvents = page.linesOutsideTables
                .filter { looksLikeGroupHeader(it.text) }
                .map { Event(it.topY, isHeader = true, header = it.text, table = null) }
            val tableEvents = page.tables
                .map { Event(it.topY, isHeader = false, header = null, table = it) }
            val events = (headerEvents + tableEvents).sortedBy { it.y }

            for (ev in events) {
                if (ev.isHeader) {
                    val candidate = formatGroupLabel(ev.header!!, fileMeta)
                    if (candidate != currentGroup) {
                        currentGroup = candidate
                        currentWeekday = null
                    }
                    continue
                }

                val table = ev.table!!
                if (table.colCount < 5) continue

                // Support postgraduate 5-column per-weekday tables where header row cell [0][0] IS the weekday
                val isAspStyle = fileMeta.isAsp || (table.colCount == 5 && table.rows.firstOrNull()?.firstOrNull()?.let { detectWeekday(it) != null } == true)

                for (row in table.rows) {
                    if (row.size < 5) continue
                    val c0 = cleanText(row.getOrNull(0))
                    val c1 = cleanText(row.getOrNull(1))
                    val c2 = cleanText(row.getOrNull(2))
                    val c3 = cleanText(row.getOrNull(3))
                    val c4 = cleanText(row.getOrNull(4))
                    val c5 = cleanText(row.getOrNull(5))

                    val headerWeekday = detectWeekday(c0)
                    val joinedLower = "$c1 $c2 $c3 $c4".lowercase()
                    val isHeaderRow = joinedLower.contains("время") && joinedLower.contains("дисциплин")
                    if (isHeaderRow) {
                        if (headerWeekday != null) currentWeekday = headerWeekday
                        continue
                    }

                    if (headerWeekday != null) {
                        currentWeekday = headerWeekday
                    }

                    val cTime: String
                    val cSubj: String
                    val cFmt: String
                    val cTeacher: String
                    val cRoom: String

                    if (isAspStyle) {
                        cTime = c1
                        cSubj = c2
                        cFmt = ""
                        cTeacher = c3
                        cRoom = c4
                    } else {
                        cTime = c1
                        cSubj = c2
                        cFmt = c3
                        cTeacher = c4
                        cRoom = c5
                    }

                    if (cSubj.isBlank() || cSubj == "-" || currentWeekday == null) {
                        if (headerWeekday == null && parseTimePairs(cTime).isEmpty()) {
                            val candidateHeader = row
                                .flatMap { it.split('\n') }
                                .map { cleanText(it) }
                                .firstOrNull { looksLikeGroupHeader(it) }
                            if (candidateHeader != null) {
                                val candidate = formatGroupLabel(candidateHeader, fileMeta)
                                if (candidate != currentGroup) {
                                    currentGroup = candidate
                                    currentWeekday = null
                                }
                            }
                        }
                        continue
                    }

                    val groupKey = currentGroup ?: if (fileMeta.isAsp) {
                        if (fileMeta.course > 0) "Аспирантура · ${fileMeta.course} курс" else "Аспирантура"
                    } else {
                        if (fileMeta.course > 0) "${fileMeta.course} курс" else fileMeta.name.removeSuffix(".pdf")
                    }

                    val timePairs = parseTimePairs(cTime)
                    if (timePairs.isEmpty()) {
                        val candidateHeader = row
                            .flatMap { it.split('\n') }
                            .map { cleanText(it) }
                            .firstOrNull { looksLikeGroupHeader(it) }
                        if (candidateHeader != null) {
                            val candidate = formatGroupLabel(candidateHeader, fileMeta)
                            if (candidate != currentGroup) {
                                currentGroup = candidate
                                currentWeekday = null
                            }
                        }
                        continue
                    }

                    val roomLow = cRoom.lowercase()
                    val isOnline = cFmt.lowercase().contains("онлайн") || ONLINE_MARKERS.any { roomLow.contains(it) }
                    val room = buildString {
                        val base = cRoom.ifBlank { if (isOnline) "Онлайн" else "-" }
                        append(base)
                        if (isOnline && base != "-" && !base.lowercase().contains("онлайн")) {
                            append(" (онлайн)")
                        }
                    }

                    val (startBound, endBound) = parseDateBounds("$cSubj $cTeacher", today.year, today)
                    val lessonType = detectLessonType(cSubj, isSession = false)
                    val additional = if (cFmt.isNotBlank() && !cFmt.equals("очно", ignoreCase = true)) cFmt else ""

                    for ((st, en) in timePairs) {
                        result.getOrPut(groupKey) { mutableListOf() }.add(
                            RecurringLesson(
                                weekday = currentWeekday,
                                number = lessonNumberFor(st),
                                startTime = st,
                                endTime = en,
                                subject = cSubj,
                                teacher = cTeacher.ifBlank { "-" },
                                room = room,
                                type = lessonType,
                                additional = additional,
                                startBound = startBound,
                                endBound = endBound
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    private fun parseSessionPages(
        pages: List<PdfPage>,
        fileMeta: PdfFileMeta,
        today: LocalDate
    ): Map<String, List<SessionLesson>> {
        val result = LinkedHashMap<String, MutableList<SessionLesson>>()
        var currentGroup: String? = null

        for (page in pages) {
            // Avoid resetting weekday only when header matches exactly; session pages also skip irrelevant lines
            val headerEvents = page.linesOutsideTables
                .filter { looksLikeGroupHeader(it.text) }
                .map { Event(it.topY, isHeader = true, header = it.text, table = null) }
            val tableEvents = page.tables
                .map { Event(it.topY, isHeader = false, header = null, table = it) }
            val events = (headerEvents + tableEvents).sortedBy { it.y }

            for (ev in events) {
                if (ev.isHeader) {
                    currentGroup = formatGroupLabel(ev.header!!, fileMeta)
                    continue
                }
                val table = ev.table!!
                if (table.colCount < 4) continue

                var dateIdx = 0
                var subjIdx = 1
                var teacherIdx = 2
                var timeIdx = 3
                var roomIdx = 4

                for (row in table.rows) {
                    if (row.size < 4) continue
                    val rowLow = row.map { cleanText(it).lowercase() }
                    val hdrDate = rowLow.indexOfFirst { it.contains("дата") }
                    val hdrSubj = rowLow.indexOfFirst { it.contains("дисциплин") }
                    if (hdrDate >= 0 && hdrSubj >= 0) {
                        dateIdx = hdrDate
                        subjIdx = hdrSubj
                        rowLow.indexOfFirst { it.contains("преподав") }.takeIf { it >= 0 }?.let { teacherIdx = it }
                        rowLow.indexOfFirst { it.contains("врем") }.takeIf { it >= 0 }?.let { timeIdx = it }
                        rowLow.indexOfFirst { it.contains("аудит") || it == "ауд" }.takeIf { it >= 0 }?.let { roomIdx = it }
                        continue
                    }

                    val cDate = cleanText(row.getOrNull(dateIdx))
                    val cSubj = cleanText(row.getOrNull(subjIdx))
                    val cTeacher = cleanText(row.getOrNull(teacherIdx))
                    val cTime = cleanText(row.getOrNull(timeIdx))
                    val cRoom = cleanText(row.getOrNull(roomIdx))

                    val parsedDate = parseRuDate(cDate, today)
                    if (parsedDate == null) {
                        // In Word session PDFs, direction headings often sit as a line inside a gap row
                        // alongside "Зачетная неделя ..." / "Экзаменационная сессия ..."
                        val candidateHeader = row
                            .flatMap { it.split('\n') }
                            .map { cleanText(it) }
                            .firstOrNull { looksLikeGroupHeader(it) }
                        if (candidateHeader != null) {
                            currentGroup = formatGroupLabel(candidateHeader, fileMeta)
                        }
                        continue
                    }
                    if (cSubj.isBlank()) continue
                    val groupKey = currentGroup
                        ?: if (fileMeta.course > 0) "${fileMeta.course} курс (сессия)" else fileMeta.name.removeSuffix(".pdf")

                    val timePairs = parseTimePairs(cTime).ifEmpty {
                        listOf(LocalTime(9, 50) to LocalTime(11, 25))
                    }

                    for ((st, en) in timePairs) {
                        result.getOrPut(groupKey) { mutableListOf() }.add(
                            SessionLesson(
                                date = parsedDate,
                                number = lessonNumberFor(st),
                                startTime = st,
                                endTime = en,
                                subject = cSubj,
                                teacher = cTeacher.ifBlank { "-" },
                                room = cRoom.ifBlank { "-" },
                                type = detectLessonType(cSubj, isSession = true),
                                additional = "Сессия"
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    private fun buildSnapshot(
        regularByGroup: Map<String, List<RecurringLesson>>,
        sessionByGroup: Map<String, List<SessionLesson>>,
        courseByGroup: MutableMap<String, Int>,
        today: LocalDate
    ): Snapshot {
        val regularNames = regularByGroup.keys.toList()
        val mergedSessions = LinkedHashMap<String, MutableList<SessionLesson>>()

        for ((sessionName, items) in sessionByGroup) {
            val target = matchSessionGroup(sessionName, regularNames, courseByGroup[sessionName] ?: 0)
            mergedSessions.getOrPut(target) { mutableListOf() }.addAll(items)
            courseByGroup.getOrPut(target) { courseByGroup[sessionName] ?: 0 }
        }

        val allNames = (regularByGroup.keys + mergedSessions.keys).distinct().sorted()
        val groups = mutableListOf<GroupDto>()
        val groupSchedules = LinkedHashMap<String, List<DayScheduleDto>>()
        val teacherDaysMap = LinkedHashMap<String, LinkedHashMap<LocalDate, MutableList<LessonDto>>>()

        for (groupName in allNames) {
            val groupId = sanitizeId(groupName)
            val days = materializeDays(
                recurring = regularByGroup[groupName].orEmpty(),
                sessions = mergedSessions[groupName].orEmpty(),
                groupName = groupName,
                today = today
            )
            if (days.isEmpty()) continue
            groups.add(GroupDto(id = groupId, name = groupName, course = courseByGroup[groupName] ?: 0))
            groupSchedules[groupId] = days

            for (day in days) {
                for (lesson in day.lessons) {
                    for (unit in lesson.otUnits) {
                        val rawTeacher = unit.teacher.trim()
                        for (cleanTeacher in splitAndCleanTeachers(rawTeacher)) {
                            teacherDaysMap
                                .getOrPut(cleanTeacher) { LinkedHashMap() }
                                .getOrPut(day.date) { mutableListOf() }
                                .add(
                                    lesson.copy(
                                        subject = unit.subject?.takeIf { it.isNotBlank() } ?: lesson.subject,
                                        otUnits = listOf(unit)
                                    )
                                )
                        }
                    }
                }
            }
        }

        val teachers = mutableListOf<TeacherDto>()
        val teacherSchedules = LinkedHashMap<String, List<DayScheduleDto>>()
        for (teacherName in teacherDaysMap.keys.sorted()) {
            val teacherId = sanitizeId(teacherName)
            val tDays = teacherDaysMap[teacherName]!!.entries
                .sortedBy { it.key }
                .map { (date, lessons) ->
                    DayScheduleDto(
                        date = date,
                        scheduleType = LessonsScheduleTypeDto.COMMON,
                        lessons = lessons.sortedWith(compareBy({ it.startTime }, { it.number }, { it.subject }))
                    )
                }
            teachers.add(TeacherDto(id = teacherId, name = teacherName))
            teacherSchedules[teacherId] = tDays
        }

        return Snapshot(groups, teachers, groupSchedules, teacherSchedules)
    }

    private fun materializeDays(
        recurring: List<RecurringLesson>,
        sessions: List<SessionLesson>,
        groupName: String,
        today: LocalDate,
        horizonDays: Int = 35
    ): List<DayScheduleDto> {
        val byDate = LinkedHashMap<LocalDate, MutableList<LessonDto>>()

        val daysFromMonday = today.dayOfWeek.ordinal
        val startDate = today.minus(daysFromMonday, DateTimeUnit.DAY)
        val endDate = today.plus(horizonDays, DateTimeUnit.DAY)

        var cur = startDate
        while (cur <= endDate) {
            val wd = cur.dayOfWeek
            for (tpl in recurring) {
                if (tpl.weekday != wd) continue
                if (tpl.startBound != null && cur < tpl.startBound) continue
                if (tpl.endBound != null && cur > tpl.endBound) continue
                val cleanSubj = cleanSubjectText(tpl.subject)
                val units = splitTeacherUnits(tpl.teacher, groupName, tpl.room, tpl.additional)
                byDate.getOrPut(cur) { mutableListOf() }.add(
                    LessonDto(
                        date = cur,
                        number = tpl.number,
                        startTime = tpl.startTime,
                        endTime = tpl.endTime,
                        subject = cleanSubj,
                        otUnits = units,
                        type = tpl.type,
                        state = LessonStateDto.COMMON
                    )
                )
            }
            cur = cur.plus(1, DateTimeUnit.DAY)
        }

        for (item in sessions) {
            val cleanSubj = cleanSubjectText(item.subject)
            val units = splitTeacherUnits(item.teacher, groupName, item.room, item.additional)
            byDate.getOrPut(item.date) { mutableListOf() }.add(
                LessonDto(
                    date = item.date,
                    number = item.number,
                    startTime = item.startTime,
                    endTime = item.endTime,
                    subject = cleanSubj,
                    otUnits = units,
                    type = item.type,
                    state = LessonStateDto.COMMON
                )
            )
        }

        return byDate.entries
            .sortedBy { it.key }
            .map { (date, lessons) ->
                val sorted = lessons.sortedWith(compareBy({ it.startTime }, { it.number }, { it.subject }))
                val seen = HashSet<String>()
                val dedup = sorted.filter { l ->
                    val u = l.otUnits.first()
                    val sig = "${l.startTime}|${l.endTime}|${l.subject}|${u.teacher}|${u.room}|${l.type}"
                    seen.add(sig)
                }
                val merged = dedup
                    .groupBy { it.startTime to it.endTime }
                    .values
                    .map { slotLessons ->
                        if (slotLessons.size == 1) {
                            slotLessons.first()
                        } else {
                            val first = slotLessons.first()
                            val combinedUnits = slotLessons.flatMap { l ->
                                l.otUnits.map { u ->
                                    if (u.subject.isNullOrBlank()) u.copy(subject = l.subject) else u
                                }
                            }.distinctBy { "${it.subject}|${it.teacher}|${it.room}|${it.additional}" }
                            first.copy(
                                subject = combinedUnits.first().subject ?: first.subject,
                                otUnits = combinedUnits
                            )
                        }
                    }
                    .sortedWith(compareBy({ it.startTime }, { it.number }, { it.subject }))
                DayScheduleDto(
                    date = date,
                    scheduleType = LessonsScheduleTypeDto.COMMON,
                    lessons = merged
                )
            }
    }

    private fun matchSessionGroup(sessionName: String, regularNames: List<String>, sessionCourse: Int): String {
        fun norm(s: String) = NON_ALNUM_REGEX.replace(s.lowercase(), "")
        fun isMaster(s: String) = MASTER_MARKER_REGEX.containsMatchIn(s.lowercase())
        fun subgroupOf(s: String) = Regex("""(?:группа|гр\.?)\s*(\d)""", RegexOption.IGNORE_CASE).find(s)?.groupValues?.get(1)
        fun profileOf(s: String): String? {
            val l = s.lowercase()
            return when {
                l.contains("rcs") || l.contains("russian") -> "rcs"
                l.contains("усп") -> "usp"
                l.contains("науки") -> "sci"
                l.contains("управления") -> "mgmt"
                else -> null
            }
        }

        val sn = norm(sessionName)
        regularNames.firstOrNull { norm(it) == sn }?.let { return it }

        val sc = if (sessionCourse > 0) sessionCourse else extractCourse(sessionName.lowercase())
        val sCode = extractGroupCode(sessionName)
        val sMaster = isMaster(sessionName)
        val sSub = subgroupOf(sessionName)
        val sProf = profileOf(sessionName)
        val sWords = WORD_REGEX.findAll(sessionName.lowercase()).map { it.value }.toSet()

        var best = sessionName
        var bestScore = 0
        for (rn in regularNames) {
            if (isMaster(rn) != sMaster) continue
            val rc = extractCourse(rn.lowercase())
            if (sc > 0 && rc > 0 && sc != rc) continue
            val rSub = subgroupOf(rn)
            if (sSub != null && rSub != null && sSub != rSub) continue
            val rProf = profileOf(rn)
            if (sProf != null && rProf != null && sProf != rProf) continue
            val rCode = extractGroupCode(rn)
            val rWords = WORD_REGEX.findAll(rn.lowercase()).map { it.value }.toSet()
            var score = sWords.intersect(rWords).size * 10
            if (sCode != null && rCode != null && sCode == rCode) {
                score += 25
            }
            if (sSub != null && rSub == sSub) score += 20
            if (sProf != null && rProf == sProf) score += 20
            if (score > bestScore) {
                bestScore = score
                best = rn
            }
        }
        return if (bestScore >= 10) best else sessionName
    }

    private data class Event(
        val y: Double,
        val isHeader: Boolean,
        val header: String?,
        val table: PdfTable?
    )

    companion object {
        private const val MEMORY_TTL_MS = 15 * 60_000L
        private const val LISTING_TTL_MS = 3 * 60 * 60_000L
        private const val PDF_TTL_MS = 12 * 60 * 60_000L

        private val DOWNLOAD_LINK_REGEX = Regex("""^(?:https?://sfedu\.ru)?/s7/schedule/3/1/\d+/download$""", RegexOption.IGNORE_CASE)
        private val SESSION_KEYWORDS = listOf("зима", "лето", "сесс", "экзам")
        private val ONLINE_MARKERS = listOf("тимс", "mteams", "teams", "яндекс", "zoom")

        private val WEEKDAY_MAP = linkedMapOf(
            "понедельник" to DayOfWeek.MONDAY,
            "вторник" to DayOfWeek.TUESDAY,
            "среда" to DayOfWeek.WEDNESDAY,
            "четверг" to DayOfWeek.THURSDAY,
            "пятница" to DayOfWeek.FRIDAY,
            "суббота" to DayOfWeek.SATURDAY,
            "воскресенье" to DayOfWeek.SUNDAY,
            "понед" to DayOfWeek.MONDAY,
            "втор" to DayOfWeek.TUESDAY,
            "сред" to DayOfWeek.WEDNESDAY,
            "четв" to DayOfWeek.THURSDAY,
            "пятн" to DayOfWeek.FRIDAY,
            "субб" to DayOfWeek.SATURDAY
        )

        private val RU_MONTHS = linkedMapOf(
            "январ" to 1, "феврал" to 2, "март" to 3, "апрел" to 4, "ма" to 5,
            "июн" to 6, "июл" to 7, "август" to 8, "сентябр" to 9,
            "октябр" to 10, "ноябр" to 11, "декабр" to 12
        )

        private val SKIP_HEADER_MARKERS = listOf(
            "утверждаю", "директор", "сердюкова", "институт философии",
            "расписание", "учебный год", "история (1 поток)", "история (2 поток)",
            "основы российской государственности", "зачетная неделя", "экзаменационная сессия",
            "дисциплина", "преподаватель", "форма обучения", "время",
            "понедельник", "вторник", "среда", "четверг", "пятница", "суббота",
            "аудитория", "ауд", "семестр", "дата", "зимняя сессия", "летняя сессия",
            "поток):", "- 04.09", "25.09", "17.11", "теология –", "молодежью –"
        )

        private val DIRECTION_WORDS = listOf(
            "философ", "политолог", "культуролог", "религиовед", "теолог",
            "социальная работа", "организация работы с молодеж", "искусства и гуманитарные"
        )

        private val COURSE_REGEX_1 = Regex("""([1-6])[\s_]*(?:курс|к\b|маг|асп)""")
        private val COURSE_REGEX_2 = Regex("""(?:маг|асп|м)[\s_\-.]{0,3}([1-6])(?:\.\d+|(?![0-9]))""")
        private val COURSE_REGEX_3 = Regex("""\b([1-6])\.\d+\b""")
        private val GROUP_CODE_REGEX = Regex("""\b([1-6]\.\d+)\b""")
        private val WORD_BREAK_1 = Regex("""обучени\s*/?\s*я""", RegexOption.IGNORE_CASE)
        private val WORD_BREAK_2 = Regex("""янде\s*/?\s*кс""", RegexOption.IGNORE_CASE)
        private val WORD_BREAK_NL = Regex("""([А-Яа-яЁё])\s*\n\s*([А-Яа-яЁё]{1,2}\b)""")
        private val CODE_ALPHA_GAP = Regex("""(\b[1-6]\.\d)([А-Яа-яЁё])""")
        private val NON_RU_REGEX = Regex("""[^а-яё]""")
        private val NON_ALNUM_REGEX = Regex("""[^а-яёa-z0-9]""")
        private val TIME_PAIR_REGEX = Regex("""(\d{1,2})[.,](\d{2})\s*-\s*(\d{1,2})[.,](\d{2})""")
        private val TIME_SINGLE_REGEX = Regex("""(\d{1,2})[.,](\d{2})""")
        private val RU_DATE_REGEX = Regex("""(\d{1,2})\s+([а-яё]+)(?:\s+(\d{4}))?""")
        private val BOUND_FROM_REGEX = Regex("""(?:^|[\s,(])с\s+(\d{1,2})\.(\d{1,2})(?:\.(\d{2,4}))?""")
        private val BOUND_TO_REGEX = Regex("""(?:^|[\s,(])(?:до|по)\s+(\d{1,2})\.(\d{1,2})(?:\.(\d{2,4}))?""")
        private val SPEC_CODE_REGEX = Regex("""\b\d{2}\.0[1-9]\.\d{2}\b""")
        private val RU_WORD_4 = Regex("""[А-Яа-яЁё]{4,}""")
        private val PURE_RU_HEADER = Regex("""^[А-ЯЁа-яё][А-ЯЁа-яё\s\-]{4,50}(?:\s+[1-6]\.?)?$""")
        private val LESSON_NOTE_REJECT = Regex("""\(\s*[лскэз](?:\s*,\s*[лскэз])?\s*\)|(?:^|[\s,(])(?:с|до|по)\s+\d{1,2}\.\d{1,2}""")
        private val MASTER_PREFIX_CHECK = Regex("""\bм\s*\d|\bмаг""", RegexOption.IGNORE_CASE)
        private val MASTER_MARKER_REGEX = Regex("""\bмаг|\bм\s*\d|04\.\d{2}\b|master|rcs|program""")
        private val WORD_REGEX = Regex("""[а-яёa-z]{5,}""")
        private val PAREN_REGEX = Regex("""\([^)]*\)""")
        private val SLUG_NON_WORD = Regex("""[^\p{L}\p{N}\-]+""")
        private val SLUG_UNDERSCORES = Regex("""_+""")

        private val LESSON_TYPE_CONSULT_SESSION = Regex("""\(\s*к\s*\)|консульт""")
        private val LESSON_TYPE_EXAM_SESSION = Regex("""\(\s*э\s*\)|экзам""")
        private val LESSON_TYPE_CREDIT_SESSION = Regex("""\(\s*з\s*\)|зачет|зачёт""")
        private val LESSON_TYPE_LS = Regex("""\(\s*л\s*,\s*с\s*\)|\(\s*с\s*,\s*л\s*\)""")
        private val LESSON_TYPE_LECTURE = Regex("""\(\s*л\s*\)|лекц""")
        private val LESSON_TYPE_PRACTICE = Regex("""\(\s*с\s*\)|семинар|\(\s*пр\s*\)|практик""")

        fun cleanText(raw: String?): String {
            if (raw.isNullOrEmpty()) return ""
            var s = raw.replace('\u00A0', ' ').replace("\u00AD", "")
            s = WORD_BREAK_1.replace(s, "обучения")
            s = WORD_BREAK_2.replace(s, "яндекс")
            s = WORD_BREAK_NL.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}" }
            s = CODE_ALPHA_GAP.replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
            return Regex("""\s+""").replace(s, " ").trim()
        }

        fun extractCourse(text: String): Int {
            COURSE_REGEX_1.find(text)?.let { return it.groupValues[1].toInt() }
            COURSE_REGEX_2.find(text)?.let { return it.groupValues[1].toInt() }
            COURSE_REGEX_3.find(text)?.let { return it.groupValues[1].toInt() }
            // Filename pattern like "асп.2.pdf"
            Regex("""(?:асп|маг)[._\-](\d)\b""").find(text)?.let { return it.groupValues[1].toInt() }
            return 0
        }

        private fun extractGroupCode(text: String): String? =
            GROUP_CODE_REGEX.find(text)?.groupValues?.get(1)

        fun detectWeekday(raw: String): DayOfWeek? {
            val norm = NON_RU_REGEX.replace(raw.lowercase(), "")
            if (norm.isEmpty()) return null
            return WEEKDAY_MAP.entries.firstOrNull { (prefix, _) -> norm.startsWith(prefix) }?.value
        }

        fun parseTimePairs(raw: String): List<Pair<LocalTime, LocalTime>> {
            if (raw.isBlank()) return emptyList()
            val s = raw.replace('—', '-').replace('–', '-').replace(':', '.')
            val pairs = mutableListOf<Pair<LocalTime, LocalTime>>()
            for (m in TIME_PAIR_REGEX.findAll(s)) {
                val sh = m.groupValues[1].toInt()
                val sm = m.groupValues[2].toInt()
                val eh = m.groupValues[3].toInt()
                val em = m.groupValues[4].toInt()
                if (sh in 0..23 && sm in 0..59 && eh in 0..23 && em in 0..59) {
                    pairs.add(LocalTime(sh, sm) to LocalTime(eh, em))
                }
            }
            if (pairs.isNotEmpty()) return pairs
            TIME_SINGLE_REGEX.find(s)?.let { m ->
                val sh = m.groupValues[1].toInt()
                val sm = m.groupValues[2].toInt()
                if (sh in 0..23 && sm in 0..59) {
                    val startMin = sh * 60 + sm
                    val endMin = (startMin + 90).coerceAtMost(23 * 60 + 59)
                    return listOf(LocalTime(sh, sm) to LocalTime(endMin / 60, endMin % 60))
                }
            }
            return emptyList()
        }

        private fun lessonNumberFor(start: LocalTime): Int {
            val minutes = start.hour * 60 + start.minute
            val slots = listOf(
                1 to 8 * 60,
                2 to 9 * 60 + 50,
                3 to 11 * 60 + 55,
                4 to 13 * 60 + 45,
                5 to 15 * 60 + 50,
                6 to 17 * 60 + 40,
                7 to 19 * 60 + 25
            )
            return slots.minByOrNull { kotlin.math.abs(minutes - it.second) }?.first ?: 1
        }

        private fun detectLessonType(subject: String, isSession: Boolean): LessonTypeDto {
            val low = subject.lowercase()
            if (isSession) {
                return when {
                    LESSON_TYPE_CONSULT_SESSION.containsMatchIn(low) -> LessonTypeDto.CONSULTATION
                    LESSON_TYPE_EXAM_SESSION.containsMatchIn(low) -> LessonTypeDto.EXAM
                    LESSON_TYPE_CREDIT_SESSION.containsMatchIn(low) -> LessonTypeDto.CREDIT
                    else -> LessonTypeDto.EXAM
                }
            }
            return when {
                LESSON_TYPE_LS.containsMatchIn(low) -> LessonTypeDto.LECTURE
                LESSON_TYPE_LECTURE.containsMatchIn(low) -> LessonTypeDto.LECTURE
                LESSON_TYPE_PRACTICE.containsMatchIn(low) -> LessonTypeDto.PRACTICE
                low.contains("лаб") -> LessonTypeDto.LABORATORY
                low.contains("экзам") -> LessonTypeDto.EXAM
                low.contains("консульт") -> LessonTypeDto.CONSULTATION
                low.contains("зачет") || low.contains("зачёт") -> LessonTypeDto.CREDIT
                else -> LessonTypeDto.COMMON
            }
        }

        private fun parseRuDate(raw: String, today: LocalDate): LocalDate? {
            val s = cleanText(raw).lowercase()
            val m = RU_DATE_REGEX.find(s) ?: return null
            val day = m.groupValues[1].toIntOrNull() ?: return null
            val monWord = m.groupValues[2]
            val month = RU_MONTHS.entries.firstOrNull { monWord.startsWith(it.key) }?.value ?: return null
            val explicitYear = m.groupValues[3].toIntOrNull()
            val year = explicitYear ?: if (today.monthNumber >= 11 && month <= 3) today.year + 1 else today.year
            return runCatching { LocalDate(year, month, day) }.getOrNull()
        }

        private fun parseDateBounds(text: String, refYear: Int, today: LocalDate): Pair<LocalDate?, LocalDate?> {
            val low = text.lowercase()
            fun makeDate(d: Int, mo: Int, yRaw: String?): LocalDate? {
                val y = when {
                    yRaw.isNullOrBlank() -> if (today.monthNumber >= 11 && mo <= 2) refYear + 1 else refYear
                    else -> {
                        val yi = yRaw.toIntOrNull() ?: refYear
                        if (yi < 100) 2000 + yi else yi
                    }
                }
                return runCatching { LocalDate(y, mo, d) }.getOrNull()
            }
            val startBound = BOUND_FROM_REGEX.find(low)?.let {
                makeDate(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])
            }
            val endBound = BOUND_TO_REGEX.find(low)?.let {
                makeDate(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])
            }
            return startBound to endBound
        }

        fun looksLikeGroupHeader(line: String): Boolean {
            val s = cleanText(line)
            if (s.length < 5 || s.length > 130) return false
            val low = s.lowercase()
            if (SKIP_HEADER_MARKERS.any { low.contains(it) }) return false
            if (LESSON_NOTE_REJECT.containsMatchIn(low)) return false
            if (SPEC_CODE_REGEX.containsMatchIn(s)) return true
            if (GROUP_CODE_REGEX.containsMatchIn(s) && RU_WORD_4.containsMatchIn(s)) return true
            if (PURE_RU_HEADER.matches(s) && DIRECTION_WORDS.any { low.contains(it) }) return true
            return false
        }

        private fun canonicalTrackSuffix(shortDir: String?): String? = when (shortDir) {
            "Философия" -> "1"
            "Культурология" -> "2"
            "Политология" -> "3"
            "Искусства и гум. науки" -> "4"
            "Социальная работа" -> "5"
            "ОРМ" -> "6"
            else -> null
        }

        private fun formatGroupLabel(header: String, fileMeta: PdfFileMeta): String {
            var clean = cleanText(header).trim(' ', '.', ';', '-')
            val low = clean.lowercase()

            // Remove redundant leading/trailing specialty codes (e.g. 41.03.04, 39.04.02)
            clean = SPEC_CODE_REGEX.replace(clean, " ")
            // Remove leading course duplicates like "1 ", "2. ", "3. " before direction names
            clean = Regex("""^[1-4]\.?\s+(?=[А-ЯЁа-яё])""").replace(clean, "")
            // Remove glued punctuation around track codes (e.g. "2.2. Культурология" -> "2.2 Культурология")
            clean = Regex("""(\b[1-6]\.\d)\.+(?=\s|$)""").replace(clean) { it.groupValues[1] }
            clean = Regex("""\s+""").replace(clean, " ").trim(' ', '.', ';', '-', ':')

            // Extract optional track code (e.g. "1.3", "2.1") and program subtitle in «...»
            val trackCode = extractGroupCode(clean)
            val quoteTitle = Regex("""[«"]([^»"]+)[»"]""").find(clean)?.groupValues?.get(1)?.trim()
            val subgroup = Regex("""(?:группа|гр\.?)\s*(\d)""", RegexOption.IGNORE_CASE).find(clean)?.groupValues?.get(1)
                ?: Regex("""\(\s*(\d)\s*\)\s*$""").find(clean)?.groupValues?.get(1)

            // Shorten common long direction names consistently
            val shortDir = when {
                low.contains("искусства и гуманитарные") -> "Искусства и гум. науки"
                low.contains("организация работы с молодеж") || low.contains("организация работы с молодёж") -> "ОРМ"
                low.contains("социальная работа") -> "Социальная работа"
                low.contains("политолог") -> "Политология"
                low.contains("культуролог") || low.contains("russian cultural") || low.contains("rcs") ||
                    low.contains("управление социо") || low.contains("арт мене") -> "Культурология"
                low.contains("религиовед") -> "Религиоведение"
                low.contains("теолог") -> "Теология"
                low.contains("философ") -> "Философия"
                low.contains("теория и история культуры") -> "Теория и история культуры"
                else -> null
            }

            val resolvedCourse = trackCode?.substringBefore('.')?.toIntOrNull()
                ?: fileMeta.course.takeIf { it > 0 }

            if (fileMeta.isAsp) {
                val base = shortDir ?: clean.replace(Regex("""^\d+(?:\.\d+)*\.?\s*"""), "").trim()
                val level = if (fileMeta.course > 0) "Асп. ${fileMeta.course}" else "Асп."
                return "$base $level".trim().ellipsize(48)
            }

            if (fileMeta.isMaster) {
                val base = shortDir ?: clean.replace(Regex("""\bМ\s*[1-6]\.\d+\b""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""[«"][^»"]+[»"]"""), "")
                    .replace(Regex("""\s+"""), " ")
                    .trim(' ', '.', ';', '-', ':')
                val profileTag = when {
                    low.contains("russian cultural") || low.contains("rcs") -> "RCS"
                    low.contains("философия науки") -> "науки"
                    low.contains("философия управления") -> "управления"
                    low.contains("управление социокультур") || low.contains("управление социо") -> "УСП"
                    fileMeta.isSession && shortDir == "Культурология" -> "УСП"
                    low.contains("управление и эмпаурмент") -> null
                    low.contains("национальная политика") -> null
                    low.contains("доказательная социальная") -> null
                    quoteTitle != null && shortDir == null -> "«${quoteTitle.ellipsize(20)}»"
                    else -> null
                }
                val codePart = trackCode ?: resolvedCourse?.let { c ->
                    canonicalTrackSuffix(shortDir)?.let { "$c.$it" } ?: c.toString()
                }
                val level = if (codePart != null) "М $codePart" else "М"
                val suffix = if (profileTag != null) " ($profileTag)" else ""
                return "$base $level$suffix".trim().ellipsize(48)
            }

            // Bachelor / regular / session — short, sortable by direction then code/course
            val base = shortDir ?: clean.replace(GROUP_CODE_REGEX, "")
                .replace(Regex("""(?:группа|гр\.?)\s*\d""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\(\s*\d\s*\)\s*$"""), "")
                .replace(Regex("""\s+"""), " ")
                .trim(' ', '.', ';', '-', ':')
                .toTitleIfAllCaps()
            val resolvedCode = trackCode ?: if (resolvedCourse != null) {
                canonicalTrackSuffix(shortDir)?.let { "$resolvedCourse.$it" } ?: resolvedCourse.toString()
            } else null
            val grpSuffix = if (subgroup != null) " (гр. $subgroup)" else ""
            return buildString {
                append(base)
                if (resolvedCode != null) append(" $resolvedCode")
                append(grpSuffix)
            }.trim().ellipsize(48)
        }

        private fun String.ellipsize(maxLen: Int): String =
            if (length > maxLen) take(maxLen - 1).trimEnd() + "…" else this

        private fun String.toTitleIfAllCaps(): String {
            val letters = filter { it.isLetter() }
            if (letters.length >= 4 && letters.all { it.isUpperCase() }) {
                return lowercase().replaceFirstChar { it.uppercaseChar() }
            }
            return this
        }

        private val DUPLICATE_TYPE_TAG_REGEX = Regex("""(\(\s*[лскэз](?:\s*,\s*[лскэз])?\s*\))(?:\s*\1)+""", RegexOption.IGNORE_CASE)
        private val GLUED_DATE_PREP_REGEX = Regex("""(\b[сС])(\d{1,2}\.\d{1,2})""")
        private val TEACHER_WITH_NOTE_REGEX = Regex("""([А-ЯЁ][а-яё\-]+(?:\s+[А-ЯЁ]\.\s*[А-ЯЁ]\.|\s+[А-ЯЁ][а-яё]+\s+[А-ЯЁ][а-яё]+))\s*(?:\(([^)]+)\))?""")

        private fun cleanSubjectText(raw: String): String {
            var s = cleanText(raw)
            s = GLUED_DATE_PREP_REGEX.replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
            s = DUPLICATE_TYPE_TAG_REGEX.replace(s) { it.groupValues[1] }
            s = Regex("""([а-яё])(\([лскэз])""", RegexOption.IGNORE_CASE).replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
            return s.trim()
        }

        private fun splitTeacherUnits(
            rawTeacher: String,
            groupName: String,
            room: String,
            baseAdditional: String
        ): List<OneTimeUnitDto> {
            val cleaned = cleanText(rawTeacher)
            if (cleaned.isBlank() || cleaned == "-") {
                return listOf(OneTimeUnitDto(teacher = "-", group = groupName, room = room, additional = baseAdditional))
            }
            val matches = TEACHER_WITH_NOTE_REGEX.findAll(cleaned).toList()
            if (matches.size >= 2) {
                return matches.map { m ->
                    val tName = m.groupValues[1].trim()
                    val note = m.groupValues[2].trim()
                    val add = listOf(baseAdditional, note).filter { it.isNotBlank() }.joinToString(" · ")
                    OneTimeUnitDto(teacher = tName, group = groupName, room = room, additional = add)
                }.distinctBy { "${it.teacher}|${it.additional}" }
            }
            val split = splitAndCleanTeachers(cleaned)
            if (split.size >= 2) {
                return split.map { tName ->
                    OneTimeUnitDto(teacher = tName, group = groupName, room = room, additional = baseAdditional)
                }
            }
            return listOf(OneTimeUnitDto(teacher = cleaned, group = groupName, room = room, additional = baseAdditional))
        }

        private val TEACHER_NOISE_WORDS = listOf("онлайн", "очно", "дист", "mteams", "teams", "яндекс", "zoom", "платформа")
        private val GLUED_INITIAL_REGEX = Regex("""([а-яё]{2,})([А-ЯЁ]\.)""")
        private val TEACHER_SPLIT_REGEX = Regex("""[/,;\n]+""")
        private val HAS_LETTER_REGEX = Regex("""[А-Яа-яЁёA-Za-z]{2,}""")

        fun splitAndCleanTeachers(raw: String): List<String> {
            val stripped = PAREN_REGEX.replace(raw, " ")
            return TEACHER_SPLIT_REGEX.split(stripped)
                .map { part ->
                    var s = cleanText(part)
                    // Fix glued surname + initials like "ПападопулосК.Н." -> "Пападопулос К.Н."
                    s = GLUED_INITIAL_REGEX.replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
                    // Collapse repeated dots and trim stray trailing punctuation
                    s = Regex("""\.{2,}""").replace(s, ".")
                    s = s.trim(' ', ',', ';', '/', '-', '—', '–')
                    s
                }
                .filter { s ->
                    if (s.isBlank() || s.length > 60) return@filter false
                    if (!HAS_LETTER_REGEX.containsMatchIn(s)) return@filter false
                    val low = s.lowercase()
                    if (TEACHER_NOISE_WORDS.any { low == it || (low.length <= 20 && low.contains(it)) }) return@filter false
                    true
                }
                .distinct()
        }

        fun sanitizeId(raw: String): String {
            val normalized = raw.trim().lowercase()
            val slug = SLUG_UNDERSCORES.replace(SLUG_NON_WORD.replace(normalized, "_"), "_").trim('_')
            // Deterministic 32-bit FNV-1a hex suffix across all KMP targets
            var hash = 0x811c9dc5u
            for (b in normalized.encodeToByteArray()) {
                hash = hash xor (b.toUByte().toUInt())
                hash *= 0x01000193u
            }
            val hex = hash.toString(16).padStart(8, '0').take(6)
            return if (slug.isEmpty()) hex else "${slug.take(40)}_$hex"
        }
    }
}

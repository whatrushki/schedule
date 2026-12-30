package app.what.schedule.rkk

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
 * Local & cloud-sync KMP schedule client for Rostov College of Culture
 * (https://rk-culture.ru/raspisanie_zanyatiy_ochniki).
 *
 * Parses Word-exported specialty PDF tables via the shared pure-Kotlin [PdfReader]
 * from `:libs:schedule:core`.
 */
class RKKScheduleClient(
    private val client: HttpClient,
    private val baseUrl: String = "https://rk-culture.ru",
    private val fileCache: FileCache = NoOpFileCache(),
    pdfReader: PdfReader? = null,
    private val log: ((String) -> Unit)? = null
) : ScheduleClient {

    private val reader: PdfReader = pdfReader ?: NoOpPdfReader()
    private val listingUrl = "$baseUrl/raspisanie_zanyatiy_ochniki"

    data class Snapshot(
        val groups: List<GroupDto>,
        val teachers: List<TeacherDto>,
        val groupSchedules: Map<String, List<DayScheduleDto>>,
        val teacherSchedules: Map<String, List<DayScheduleDto>>
    )

    data class PdfFileMeta(
        val url: String,
        val title: String
    )

    private data class RawSlot(
        val weekday: DayOfWeek,
        val number: Int,
        val startTime: LocalTime,
        val endTime: LocalTime,
        val leftSubject: String,
        val rightSubject: String,
        val teachers: List<String>,
        val rooms: List<String>
    ) {
        val teacher: String get() = teachers.firstOrNull().orEmpty()
        val room: String get() = rooms.firstOrNull().orEmpty()
        val hasAnySubject: Boolean get() = leftSubject.isNotBlank() || rightSubject.isNotBlank()
        val hasAnyContent: Boolean get() = hasAnySubject || teachers.isNotEmpty() || rooms.isNotEmpty()
    }

    private data class RecurringLesson(
        val weekday: DayOfWeek,
        val number: Int,
        val startTime: LocalTime,
        val endTime: LocalTime,
        val subject: String,
        val units: List<OneTimeUnitDto>,
        val type: LessonTypeDto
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
        val htmlBytes = fetchWithCache("rkk_listing.html", listingUrl, LISTING_TTL_MS, forceRefresh)
        val files = parseFileList(htmlBytes.decodeToString())
        log?.invoke("Found ${files.size} PDF files on $listingUrl")
        if (files.isEmpty()) {
            return Snapshot(emptyList(), emptyList(), emptyMap(), emptyMap())
        }

        val byGroup = LinkedHashMap<String, MutableList<RecurringLesson>>()
        val courseByGroup = HashMap<String, Int>()

        for (meta in files) {
            val cacheKey = "rkk_${sanitizeId(meta.title)}.pdf"
            val pdfBytes = runCatching {
                fetchWithCache(cacheKey, meta.url, PDF_TTL_MS, forceRefresh)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                log?.invoke("Failed to download ${meta.title}: ${err.message}")
            }.getOrNull() ?: continue

            val pages = runCatching { reader.readPages(pdfBytes) }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    log?.invoke("Failed to parse PDF ${meta.title}: ${err.message}")
                }.getOrNull() ?: continue

            val parsed = parsePages(pages)
            log?.invoke("${meta.title.take(50)}: ${parsed.size} groups, ${parsed.values.sumOf { it.size }} lessons")
            parsed.forEach { (groupName, lessons) ->
                byGroup.getOrPut(groupName) { mutableListOf() }.addAll(lessons)
                courseByGroup.getOrPut(groupName) { extractCourse(groupName) }
            }
        }

        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        return buildSnapshot(byGroup, courseByGroup, today)
    }

    internal fun parseDocumentsForTest(
        docs: List<Pair<PdfFileMeta, ByteArray>>,
        today: LocalDate = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    ): Snapshot {
        val byGroup = LinkedHashMap<String, MutableList<RecurringLesson>>()
        val courseByGroup = HashMap<String, Int>()
        for ((meta, bytes) in docs) {
            val pages = reader.readPages(bytes)
            val parsed = parsePages(pages)
            println("DOC ${meta.title}: ${parsed.size} groups -> ${parsed.keys}")
            parsed.forEach { (groupName, lessons) ->
                byGroup.getOrPut(groupName) { mutableListOf() }.addAll(lessons)
                courseByGroup.getOrPut(groupName) { extractCourse(groupName) }
            }
        }
        return buildSnapshot(byGroup, courseByGroup, today)
    }

    internal fun parseFileList(html: String): List<PdfFileMeta> {
        val doc = Ksoup.parse(html)
        val container = doc.selectFirst("#block-rk-culture-theme-content, main, section#main") ?: doc.body()
        val seen = HashSet<String>()
        val result = mutableListOf<PdfFileMeta>()
        for (a in container.select("a[href]")) {
            val href = a.attr("href").trim()
            if (!href.lowercase().contains(".pdf")) continue
            if (!seen.add(href)) continue
            val title = cleanText(a.text()).ifBlank { href.substringAfterLast('/') }
            val absUrl = when {
                href.startsWith("http://") || href.startsWith("https://") -> href
                href.startsWith("/") -> "$baseUrl$href"
                else -> "$baseUrl/$href"
            }
            result.add(PdfFileMeta(url = absUrl, title = title))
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
        fileCache.get(cacheKey)?.let { if (it.size > 200) return it }
        throw lastError ?: IllegalStateException("Failed to fetch $url")
    }

    private fun parsePages(pages: List<PdfPage>): Map<String, List<RecurringLesson>> {
        val result = LinkedHashMap<String, MutableList<RecurringLesson>>()
        var currentGroup: String? = null
        var currentWeekday: DayOfWeek? = null

        for (page in pages) {
            for (table in page.tables.sortedBy { it.topY }) {
                if (table.colCount < 4 || table.rows.isEmpty()) continue

                val rawSlots = mutableListOf<RawSlot>()
                var roomColIdx = table.colCount - 1

                for (row in table.rows) {
                    if (row.size < 4) continue
                    val joinedRow = row.joinToString(" ") { cleanText(it) }
                    val joinedLower = joinedRow.lowercase()

                    if (joinedLower.contains("занят") || (joinedLower.contains("учебн") && joinedLower.contains("ауд"))) {
                        // Header row: extract group name & room column index
                        detectWeekday(row.firstOrNull().orEmpty())?.let { currentWeekday = it }
                        val audIdx = row.indexOfLast { cleanText(it).lowercase().startsWith("ауд") }
                        if (audIdx >= 3) roomColIdx = audIdx

                        val headerParts = row
                            .drop(1)
                            .filterIndexed { i, _ -> (i + 1) != audIdx }
                            .map { cleanText(it) }
                            .filter { it.isNotBlank() }
                        val grpIdx = headerParts.indexOfFirst { looksLikeGroupName(it) }
                        if (grpIdx >= 0) {
                            var rawGroup = headerParts[grpIdx]
                            // Merge split letter suffix like ["1 Актер", "«А»"]
                            val nextPart = headerParts.getOrNull(grpIdx + 1)
                            if (nextPart != null && nextPart.length <= 5 && Regex("""^[«"'(]?[А-ЯЁA-Zа-яёa-z][»"')]*$""").matches(nextPart)) {
                                rawGroup = "$rawGroup $nextPart"
                            }
                            val normalized = formatGroupLabel(rawGroup)
                            if (normalized != currentGroup) {
                                flushSlots(currentGroup, rawSlots, result)
                                rawSlots.clear()
                                currentGroup = normalized
                            }
                        }
                        continue
                    }

                    val groupKey = currentGroup ?: continue
                    val wd = detectWeekday(row.getOrNull(0).orEmpty())
                    if (wd != null) currentWeekday = wd
                    val weekday = currentWeekday ?: continue

                    val slotNum = parseSlotNumber(row.getOrNull(1).orEmpty())
                    val timePair = parseFirstTimePair(row.getOrNull(2).orEmpty())
                        ?: slotNum?.let { DEFAULT_SLOTS[it] }
                        ?: continue
                    val resolvedNum = slotNum ?: slotNumberFor(timePair.first)

                    val roomCandidates = row
                        .drop(roomColIdx.coerceAtMost(row.lastIndex))
                        .map { cleanRoom(it) }
                        .filter { it.isNotBlank() }

                    val middleEnd = roomColIdx.coerceIn(3, row.size)
                    val middleRaw = (3 until middleEnd).map { cleanCell(row.getOrNull(it).orEmpty()) }

                    // Fixed column positions inside RKK Word tables:
                    //   6 cols: [wd, slot, time, subject, teacher, room]
                    //   7 cols: [wd, slot, time, leftSubj, rightSubj, teacher, room]
                    //   8-9 cols: scan non-empty cells left-to-right separating subjects/teachers/rooms
                    var leftSubj = ""
                    var rightSubj = ""
                    val teachers = mutableListOf<String>()
                    val extraRooms = mutableListOf<String>()

                    if (middleRaw.size == 2) {
                        // 6-col layout (no subgroup column)
                        val cSubj = middleRaw[0]
                        val cTeach = middleRaw[1]
                        if (cSubj.isNotBlank()) {
                            when {
                                isRoomToken(cSubj) -> extraRooms.add(cleanRoom(cSubj))
                                looksLikeTeacher(cSubj) -> teachers.addAll(splitTeachers(cSubj))
                                else -> leftSubj = cSubj
                            }
                        }
                        if (cTeach.isNotBlank()) {
                            when {
                                isRoomToken(cTeach) -> extraRooms.add(cleanRoom(cTeach))
                                looksLikeTeacher(cTeach) -> teachers.addAll(splitTeachers(cTeach))
                                else -> if (leftSubj.isBlank()) leftSubj = cTeach
                            }
                        }
                    } else if (middleRaw.size == 3) {
                        // 7-col layout (explicit left & right subgroup columns + teacher column)
                        val cLeft = middleRaw[0]
                        val cRight = middleRaw[1]
                        val cTeach = middleRaw[2]
                        if (cLeft.isNotBlank()) {
                            when {
                                isRoomToken(cLeft) -> extraRooms.add(cleanRoom(cLeft))
                                looksLikeTeacher(cLeft) -> teachers.addAll(splitTeachers(cLeft))
                                else -> leftSubj = cLeft
                            }
                        }
                        if (cRight.isNotBlank()) {
                            when {
                                isRoomToken(cRight) -> extraRooms.add(cleanRoom(cRight))
                                looksLikeTeacher(cRight) -> teachers.addAll(splitTeachers(cRight))
                                else -> rightSubj = cRight
                            }
                        }
                        if (cTeach.isNotBlank()) {
                            when {
                                isRoomToken(cTeach) -> extraRooms.add(cleanRoom(cTeach))
                                looksLikeTeacher(cTeach) -> teachers.addAll(splitTeachers(cTeach))
                                else -> if (rightSubj.isBlank()) rightSubj = cTeach
                            }
                        }
                    } else {
                        // 8-9 col layout: classify each cell cleanly
                        val subjParts = mutableListOf<String>()
                        for (cell in middleRaw) {
                            if (cell.isBlank()) continue
                            when {
                                isRoomToken(cell) -> extraRooms.add(cleanRoom(cell))
                                looksLikeTeacher(cell) -> teachers.addAll(splitTeachers(cell))
                                else -> subjParts.add(cell)
                            }
                        }
                        leftSubj = subjParts.getOrNull(0).orEmpty()
                        rightSubj = subjParts.getOrNull(1).orEmpty()
                    }

                    val allRooms = (roomCandidates + extraRooms).flatMap { splitRooms(it) }

                    rawSlots.add(
                        RawSlot(
                            weekday = weekday,
                            number = resolvedNum,
                            startTime = timePair.first,
                            endTime = timePair.second,
                            leftSubject = leftSubj,
                            rightSubject = rightSubj,
                            teachers = teachers.distinct(),
                            rooms = allRooms
                        )
                    )
                    currentGroup = groupKey
                }

                flushSlots(currentGroup, rawSlots, result)
                rawSlots.clear()
            }
        }
        return result
    }

    private fun isContinuationWord(text: String): Boolean {
        val s = text.trim()
        if (s.isEmpty() || s.length > 24) return false
        return s.first().isLowerCase() && !s.lowercase().startsWith("уп ") && !s.lowercase().startsWith("пп ")
    }

    private fun appendSubj(base: String, cont: String): String =
        if (base.isBlank()) cont.trim() else "${base.trim()} ${cont.trim()}"

    private fun makeUnit(
        groupName: String,
        subject: String,
        teacher: String,
        room: String,
        subgroupLabel: String? = null
    ): OneTimeUnitDto = OneTimeUnitDto(
        teacher = teacher.ifBlank { "-" },
        group = groupName,
        room = room.ifBlank { "-" },
        additional = subgroupLabel.orEmpty(),
        subject = subject
    )

    private fun flushSlots(
        groupName: String?,
        rawSlots: List<RawSlot>,
        out: MutableMap<String, MutableList<RecurringLesson>>
    ) {
        if (groupName.isNullOrBlank() || rawSlots.isEmpty()) return
        val target = out.getOrPut(groupName) { mutableListOf() }

        fun emitSingle(slot: RawSlot, endTime: LocalTime, subj: String, teacher: String, room: String) {
            val clean = cleanSubject(subj)
            if (clean.isBlank()) return
            target.add(
                RecurringLesson(
                    weekday = slot.weekday,
                    number = slot.number,
                    startTime = slot.startTime,
                    endTime = endTime,
                    subject = clean,
                    units = listOf(makeUnit(groupName, clean, teacher, room)),
                    type = detectLessonType(clean)
                )
            )
        }

        fun emitMerged(
            slot: RawSlot,
            endTime: LocalTime,
            left: Triple<String, String, String>,
            right: Triple<String, String, String>
        ) {
            val lSubj = cleanSubject(left.first)
            val rSubj = cleanSubject(right.first)
            val units = buildList {
                if (lSubj.isNotBlank()) add(makeUnit(groupName, lSubj, left.second, left.third, "1 подгр."))
                if (rSubj.isNotBlank()) add(makeUnit(groupName, rSubj, right.second, right.third, "2 подгр."))
            }
            if (units.isEmpty()) return
            val primarySubject = units.first().subject ?: lSubj.ifBlank { rSubj }
            target.add(
                RecurringLesson(
                    weekday = slot.weekday,
                    number = slot.number,
                    startTime = slot.startTime,
                    endTime = endTime,
                    subject = primarySubject,
                    units = units,
                    type = detectLessonType(primarySubject)
                )
            )
        }

        var i = 0
        while (i < rawSlots.size) {
            val cur = rawSlots[i]
            val next = rawSlots.getOrNull(i + 1)
            val isPair = next != null &&
                next.weekday == cur.weekday &&
                next.number == cur.number + 1 &&
                cur.number % 2 == 1

            if (!isPair) {
                val hasBoth = cur.leftSubject.isNotBlank() && cur.rightSubject.isNotBlank()
                if (hasBoth) {
                    emitMerged(
                        cur, cur.endTime,
                        Triple(cur.leftSubject, cur.teachers.getOrNull(0).orEmpty(), cur.rooms.getOrNull(0).orEmpty()),
                        Triple(cur.rightSubject, cur.teachers.getOrNull(1).orEmpty(), cur.rooms.getOrNull(1).orEmpty())
                    )
                } else {
                    val subj = cur.leftSubject.ifBlank { cur.rightSubject }
                    emitSingle(cur, cur.endTime, subj, cur.teacher, cur.room)
                }
                i += 1
                continue
            }

            // Glue wrapped lowercase continuation fragments from row 2 onto row 1 (e.g. "Композиция и постановка" + "танца")
            var l1 = cur.leftSubject
            var r1 = cur.rightSubject
            var l2 = next.leftSubject
            var r2 = next.rightSubject
            if (l1.isNotBlank() && isContinuationWord(l2)) {
                l1 = appendSubj(l1, l2)
                l2 = ""
            }
            if (r1.isNotBlank() && isContinuationWord(r2)) {
                r1 = appendSubj(r1, r2)
                r2 = ""
            }

            val t1 = cur.teacher
            val t2 = next.teacher
            val rm1 = cur.room
            val rm2 = next.room

            when {
                // Case 1: Whole-class 90-min lesson in row 1, empty row 2 (or teacher/room carried on row 2)
                l1.isNotBlank() && r1.isBlank() && l2.isBlank() && r2.isBlank() -> {
                    emitSingle(cur, next.endTime, l1, t1.ifBlank { t2 }, rm1.ifBlank { rm2 })
                }

                // Case 2: Whole-class 90-min lesson whose text landed on row 2 (centered inside merged Word cell)
                l1.isBlank() && r1.isBlank() && l2.isNotBlank() && r2.isBlank() && t1.isBlank() && rm1.isBlank() -> {
                    emitSingle(cur, next.endTime, l2, t2, rm2)
                }

                // Case 3: Both subgroups have a full 90-min lesson spanning rows 1+2
                // Row 1 holds left subgroup's teacher/room, row 2 holds right subgroup's teacher/room
                l1.isNotBlank() && r1.isNotBlank() && l2.isBlank() && r2.isBlank() -> {
                    emitMerged(
                        cur, next.endTime,
                        Triple(l1, t1, rm1),
                        Triple(r1, t2.ifBlank { t1 }, rm2.ifBlank { rm1 })
                    )
                }

                // Case 4: Left subgroup spans 2 rows (e.g. Иностранный язык in Ср 5-6),
                // while right subgroup has two 1-hour lessons (Классический танец + УП классический танец)
                l1.isNotBlank() && l2.isBlank() && r1.isNotBlank() && r2.isNotBlank() -> {
                    val leftT = t1
                    val leftRm = rm1
                    val rightT = t2
                    val rightRm = rm2
                    emitMerged(cur, cur.endTime, Triple(l1, leftT, leftRm), Triple(r1, rightT, rightRm))
                    emitMerged(next, next.endTime, Triple(l1, leftT, leftRm), Triple(r2, rightT, rightRm))
                }

                // Case 5: Right subgroup spans 2 rows (e.g. Информатика in Пн 7-8),
                // while left subgroup has two 1-hour lessons (Народный танец + УП народный танец)
                l1.isNotBlank() && l2.isNotBlank() && r1.isBlank() && r2.isNotBlank() -> {
                    val leftT = t1
                    val leftRm = rm1
                    val rightT = t2
                    val rightRm = rm2
                    emitMerged(cur, cur.endTime, Triple(l1, leftT, leftRm), Triple(r2, rightT, rightRm))
                    emitMerged(next, next.endTime, Triple(l2, leftT, leftRm), Triple(r2, rightT, rightRm))
                }

                // Case 6: Right subgroup spans 2 rows (text on row 1), left subgroup has two 1-hour lessons
                l1.isNotBlank() && l2.isNotBlank() && r1.isNotBlank() && r2.isBlank() -> {
                    val leftT = t1
                    val leftRm = rm1
                    val rightT = t2
                    val rightRm = rm2
                    emitMerged(cur, cur.endTime, Triple(l1, leftT, leftRm), Triple(r1, rightT, rightRm))
                    emitMerged(next, next.endTime, Triple(l2, leftT, leftRm), Triple(r1, rightT, rightRm))
                }

                // Case 7: Two independent 45-min rows (whole-class or per-row subgroups)
                else -> {
                    if (l1.isNotBlank() && r1.isNotBlank()) {
                        emitMerged(
                            cur, cur.endTime,
                            Triple(l1, cur.teachers.getOrNull(0).orEmpty(), cur.rooms.getOrNull(0).orEmpty()),
                            Triple(r1, cur.teachers.getOrNull(1).orEmpty(), cur.rooms.getOrNull(1).orEmpty())
                        )
                    } else if (l1.isNotBlank() || r1.isNotBlank()) {
                        emitSingle(cur, cur.endTime, l1.ifBlank { r1 }, t1, rm1)
                    }

                    if (l2.isNotBlank() && r2.isNotBlank()) {
                        emitMerged(
                            next, next.endTime,
                            Triple(l2, next.teachers.getOrNull(0).orEmpty(), next.rooms.getOrNull(0).orEmpty()),
                            Triple(r2, next.teachers.getOrNull(1).orEmpty(), next.rooms.getOrNull(1).orEmpty())
                        )
                    } else if (l2.isNotBlank() || r2.isNotBlank()) {
                        emitSingle(next, next.endTime, l2.ifBlank { r2 }, t2, rm2)
                    }
                }
            }

            i += 2
        }
    }

    private fun buildUnits(
        groupName: String,
        teachers: List<String>,
        rooms: List<String>
    ): List<OneTimeUnitDto> {
        val count = maxOf(teachers.size, rooms.size, 1)
        if (count == 1) {
            return listOf(
                OneTimeUnitDto(
                    teacher = teachers.firstOrNull()?.ifBlank { null } ?: "-",
                    group = groupName,
                    room = rooms.firstOrNull()?.ifBlank { null } ?: "-"
                )
            )
        }
        return (0 until count).map { idx ->
            OneTimeUnitDto(
                teacher = teachers.getOrNull(idx) ?: teachers.firstOrNull() ?: "-",
                group = groupName,
                room = rooms.getOrNull(idx) ?: rooms.firstOrNull() ?: "-"
            )
        }
    }

    private fun buildSnapshot(
        byGroup: Map<String, List<RecurringLesson>>,
        courseByGroup: Map<String, Int>,
        today: LocalDate
    ): Snapshot {
        val sortedNames = byGroup.keys.sorted()
        val groups = mutableListOf<GroupDto>()
        val groupSchedules = LinkedHashMap<String, List<DayScheduleDto>>()
        val teacherDaysMap = LinkedHashMap<String, LinkedHashMap<LocalDate, MutableList<LessonDto>>>()

        val daysFromMonday = today.dayOfWeek.ordinal
        val startDate = today.minus(daysFromMonday, DateTimeUnit.DAY)
        val endDate = today.plus(35, DateTimeUnit.DAY)

        for (groupName in sortedNames) {
            val templates = byGroup[groupName].orEmpty()
            if (templates.isEmpty()) continue
            val groupId = sanitizeId(groupName)

            val days = mutableListOf<DayScheduleDto>()
            var cur = startDate
            while (cur <= endDate) {
                val wd = cur.dayOfWeek
                val dayLessons = templates
                    .filter { it.weekday == wd }
                    .sortedWith(compareBy({ it.startTime }, { it.number }, { it.subject }))
                    .map { tpl ->
                        LessonDto(
                            date = cur,
                            number = tpl.number,
                            startTime = tpl.startTime,
                            endTime = tpl.endTime,
                            subject = tpl.subject,
                            otUnits = tpl.units,
                            type = tpl.type,
                            state = LessonStateDto.COMMON
                        )
                    }
                    .distinctBy { l ->
                        "${l.startTime}|${l.endTime}|${l.subject}|${l.otUnits.joinToString { "${it.teacher}:${it.room}" }}"
                    }
                if (dayLessons.isNotEmpty()) {
                    days.add(
                        DayScheduleDto(
                            date = cur,
                            scheduleType = LessonsScheduleTypeDto.COMMON,
                            lessons = dayLessons
                        )
                    )
                    for (lesson in dayLessons) {
                        for (unit in lesson.otUnits) {
                            val teacher = unit.teacher.trim()
                            if (isValidTeacherName(teacher)) {
                                teacherDaysMap
                                    .getOrPut(teacher) { LinkedHashMap() }
                                    .getOrPut(cur) { mutableListOf() }
                                    .add(lesson.copy(otUnits = listOf(unit)))
                            }
                        }
                    }
                }
                cur = cur.plus(1, DateTimeUnit.DAY)
            }

            if (days.isNotEmpty()) {
                groups.add(GroupDto(id = groupId, name = groupName, course = courseByGroup[groupName] ?: 0))
                groupSchedules[groupId] = days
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

    companion object {
        private const val MEMORY_TTL_MS = 15 * 60_000L
        private const val LISTING_TTL_MS = 6 * 60 * 60_000L
        private const val PDF_TTL_MS = 12 * 60 * 60_000L

        private val DEFAULT_SLOTS = mapOf(
            1 to (LocalTime(8, 0) to LocalTime(8, 45)),
            2 to (LocalTime(8, 45) to LocalTime(9, 30)),
            3 to (LocalTime(9, 40) to LocalTime(10, 20)),
            4 to (LocalTime(10, 20) to LocalTime(11, 10)),
            5 to (LocalTime(11, 20) to LocalTime(12, 5)),
            6 to (LocalTime(12, 5) to LocalTime(12, 50)),
            7 to (LocalTime(13, 20) to LocalTime(14, 5)),
            8 to (LocalTime(14, 5) to LocalTime(14, 50)),
            9 to (LocalTime(15, 0) to LocalTime(15, 45)),
            10 to (LocalTime(15, 45) to LocalTime(16, 30))
        )

        private val WEEKDAY_MAP = linkedMapOf(
            "понедельник" to DayOfWeek.MONDAY,
            "вторник" to DayOfWeek.TUESDAY,
            "среда" to DayOfWeek.WEDNESDAY,
            "четверг" to DayOfWeek.THURSDAY,
            "пятница" to DayOfWeek.FRIDAY,
            "суббота" to DayOfWeek.SATURDAY,
            "понед" to DayOfWeek.MONDAY,
            "втор" to DayOfWeek.TUESDAY,
            "сред" to DayOfWeek.WEDNESDAY,
            "четв" to DayOfWeek.THURSDAY,
            "пятн" to DayOfWeek.FRIDAY,
            "субб" to DayOfWeek.SATURDAY
        )

        private val NON_RU_REGEX = Regex("""[^а-яё]""")
        private val TIME_PAIR_REGEX = Regex("""(\d{1,2})[.,:](\d{2})\s*[-–—]\s*(\d{1,2})[.,:](\d{2})""")
        private val GROUP_PARSE_REGEX = Regex("""^([1-5])\s*([А-ЯЁа-яёA-Za-z]+)(.*)$""")
        private val WORD_WRAP_HYPHEN = Regex("""([А-ЯЁа-яё])-\s*\n\s*([А-ЯЁа-яё])""")
        private val WORD_WRAP_SPLIT = Regex("""([А-ЯЁа-яё]{2,})\s*\n\s*([а-яё]{1,3})\b""")
        private val SURNAME_ONLY_REGEX = Regex("""^[А-ЯЁ][а-яё]+(?:-[А-ЯЁ]?[а-яё]+)?(?:\s+[А-ЯЁ]\.?\s*[А-ЯЁ]\.?)?$""")
        private val TEACHER_MULTI_REGEX = Regex("""^[А-ЯЁ][а-яё]+(?:-[А-ЯЁ]?[а-яё]+)?(?:\s*[/\\,]\s*[А-ЯЁ][а-яё]+(?:-[А-ЯЁ]?[а-яё]+)?)+$""")
        private val SUBJECT_KEYWORDS = listOf(
            "язык", "истори", "культур", "математ", "информат", "физ", "бж", "тан", "мастер",
            "режис", "сцен", "речь", "движ", "грим", "акроб", "иллюз", "пантом", "конфер",
            "ансамбл", "хореогр", "муз", "рисун", "фото", "видео", "библиот", "право", "обществ",
            "литерат", "проект", "педагог", "метод", "работа", "час", "уп ", "пп ", "звук",
            "акуст", "фоногр", "монтаж", "цирк", "эстрад", "эквилибр", "изобр", "психол", "филос",
            "эконо", "менедж", "основ", "безоп", "практик", "фольк", "этно", "театр", "введен",
            "аэробик", "биолог", "географ", "хими", "эколог", "физик", "вокал", "пение", "хор",
            "сольф", "гармон", "ритмик", "пластик", "костюм", "артист", "реперт", "импровиз",
            "дириж", "классик", "джаз", "степ", "модерн", "дуэт", "аранжир", "декор", "бутаф",
            "реклам", "маркет", "продюс", "докумен", "архив", "информ", "библиогр", "краевед",
            "каталог", "логист", "дизайн", "редак", "оператор", "освещ", "драматург", "филолог",
            "журнал", "стилист", "сценар", "репетиц", "постанов", "фехт", "жонгл", "фокус",
            "индив", "урок", "тренинг", "лекц", "семин", "экзам", "зачет", "зачёт", "консульт",
            "подгр", "инструм", "композ", "аккомпан", "партнер", "партнёр", "народн", "эстетик",
            "этика", "слово", "выступл", "коммент", "сбор", "курс", "астроном", "информац",
            "обработк", "управлен", "обслужив", "обеспеч", "творчеств", "искусств", "музей",
            "песня", "античн", "эпох", "современ"
        )
        private val ROOM_MARKERS = setOf(
            "общ", "клуб", "театр", "грим", "к.з.", "к.з", "кз", "т.к.", "т.к", "тк", "спорт",
            "с.з.", "с.з", "сз", "акт", "зал", "студ", "фойе", "онлайн", "библ", "2к", "1к"
        )

        fun cleanText(raw: String?): String {
            if (raw.isNullOrEmpty()) return ""
            var s = raw.replace('\u00A0', ' ').replace("\u00AD", "")
            s = WORD_WRAP_HYPHEN.replace(s) { "${it.groupValues[1]}-${it.groupValues[2]}" }
            s = WORD_WRAP_SPLIT.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}" }
            return Regex("""\s+""").replace(s, " ").trim()
        }

        private fun cleanCell(raw: String): String {
            var s = cleanText(raw)
            if (s == "?" || s == "-") return ""
            s = s.replace(Regex("""\.{2,}"""), ".")
            return s.trim(' ', ';')
        }

        private fun cleanSubject(raw: String): String =
            cleanText(raw).trim(' ', '-', ';', ',')

        private fun cleanRoom(raw: String): String {
            var s = cleanText(raw)
            if (s == "?" || s == "-") return ""
            // Fix doubled trailing letter from PDF wrapping like "общ щ" -> "общ"
            s = Regex("""^общ\s*щ$""", RegexOption.IGNORE_CASE).replace(s, "общ")
            s = Regex("""^теат\s*р$""", RegexOption.IGNORE_CASE).replace(s, "театр")
            s = Regex("""^грим\s*м$""", RegexOption.IGNORE_CASE).replace(s, "грим")
            s = Regex("""^т\.?к\.?$""", RegexOption.IGNORE_CASE).replace(s, "Т.к.")
            return s
        }

        private fun splitRooms(raw: String): List<String> =
            raw.split(Regex("""[/\\]+"""))
                .map { it.trim() }
                .filter { it.isNotBlank() && it != "?" && it != "-" }

        private fun isRoomToken(cell: String): Boolean {
            val low = cell.lowercase().trim()
            if (low.isBlank() || low.length > 16) return false
            if (low in ROOM_MARKERS) return true
            if (Regex("""^\d{1,3}[а-яёa-z]?$""").matches(low)) return true
            if (Regex("""^\d{1,3}\s*[/\\]\s*(?:\d{1,3}|2к|1к|общ|клуб|театр)$""").matches(low)) return true
            return false
        }

        private fun looksLikeTeacher(cell: String): Boolean {
            val s = cleanText(cell)
            if (s.length < 3 || s.length > 60) return false
            val low = s.lowercase()
            if (SUBJECT_KEYWORDS.any { low.contains(it) }) return false
            if (low.contains("классный час") || low.contains("доп работа") || low.contains("бж")) return false
            return SURNAME_ONLY_REGEX.matches(s) || TEACHER_MULTI_REGEX.matches(s)
        }

        private fun splitTeachers(raw: String): List<String> =
            raw.split(Regex("""[/\\,;]+"""))
                .map { cleanText(it).trim(' ', '-', ',', ';', '.') }
                .filter { isValidTeacherName(it) }

        private fun isValidTeacherName(name: String): Boolean {
            if (name.isBlank() || name == "-" || name == "?" || name.length < 3 || name.length > 55) return false
            val low = name.lowercase()
            if (low in ROOM_MARKERS) return false
            if (SUBJECT_KEYWORDS.any { low.contains(it) }) return false
            return Regex("""[А-ЯЁа-яё]{3,}""").containsMatchIn(name)
        }

        private fun looksLikeGroupName(raw: String): Boolean {
            val s = cleanText(raw)
            if (s.length !in 3..24) return false
            val low = s.lowercase()
            if (low.contains("учебн") || low.contains("занят") || low.contains("ауд") || low.contains("понед")) return false
            return GROUP_PARSE_REGEX.matches(s)
        }

        /**
         * Formats group names specialty-first so alphabetical sorting cleanly groups
         * every specialty together: e.g. "2ХТ «А»" -> "ХТ 2 «А»", "4ТТ" -> "ТТ 4".
         */
        fun formatGroupLabel(raw: String): String {
            val s = cleanText(raw).replace("Актер", "Актёр")
            val m = GROUP_PARSE_REGEX.matchEntire(s) ?: return s
            val course = m.groupValues[1]
            val specialty = m.groupValues[2].trim()
            val rest = m.groupValues[3].trim()
            return buildString {
                append(specialty)
                append(' ')
                append(course)
                if (rest.isNotBlank()) {
                    append(' ')
                    append(rest)
                }
            }
        }

        private fun extractCourse(groupName: String): Int =
            Regex("""\b([1-5])\b""").find(groupName)?.groupValues?.get(1)?.toIntOrNull() ?: 0

        private fun detectWeekday(raw: String): DayOfWeek? {
            val norm = NON_RU_REGEX.replace(raw.lowercase(), "")
            if (norm.isEmpty()) return null
            return WEEKDAY_MAP.entries.firstOrNull { (prefix, _) -> norm.startsWith(prefix) }?.value
        }

        private fun parseSlotNumber(raw: String): Int? =
            Regex("""\b(10|[1-9])\b""").find(cleanText(raw))?.groupValues?.get(1)?.toIntOrNull()

        private fun parseFirstTimePair(raw: String): Pair<LocalTime, LocalTime>? {
            val m = TIME_PAIR_REGEX.find(raw) ?: return null
            val sh = m.groupValues[1].toIntOrNull() ?: return null
            val sm = m.groupValues[2].toIntOrNull() ?: return null
            val eh = m.groupValues[3].toIntOrNull() ?: return null
            val em = m.groupValues[4].toIntOrNull() ?: return null
            if (sh !in 0..23 || sm !in 0..59 || eh !in 0..23 || em !in 0..59) return null
            return LocalTime(sh, sm) to LocalTime(eh, em)
        }

        private fun slotNumberFor(start: LocalTime): Int {
            val min = start.hour * 60 + start.minute
            return DEFAULT_SLOTS.entries.minByOrNull {
                kotlin.math.abs(min - (it.value.first.hour * 60 + it.value.first.minute))
            }?.key ?: 1
        }

        private fun detectLessonType(subject: String): LessonTypeDto {
            val low = subject.lowercase()
            return when {
                low.startsWith("уп ") || low.contains("практик") -> LessonTypeDto.PRACTICE
                low.contains("экзам") -> LessonTypeDto.EXAM
                low.contains("зачет") || low.contains("зачёт") -> LessonTypeDto.CREDIT
                low.contains("консульт") -> LessonTypeDto.CONSULTATION
                else -> LessonTypeDto.COMMON
            }
        }

        fun sanitizeId(raw: String): String {
            val normalized = raw.trim().lowercase()
            val slug = Regex("""_+""").replace(Regex("""[^\p{L}\p{N}\-]+""").replace(normalized, "_"), "_").trim('_')
            var hash = 0x811c9dc5u
            for (b in normalized.encodeToByteArray()) {
                hash = hash xor b.toUByte().toUInt()
                hash *= 0x01000193u
            }
            val hex = hash.toString(16).padStart(8, '0').take(6)
            return if (slug.isEmpty()) hex else "${slug.take(40)}_$hex"
        }
    }
}

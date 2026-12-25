package app.what.schedule.rksi.parser

import app.what.schedule.core.models.LessonDto
import app.what.schedule.core.models.LessonStateDto
import app.what.schedule.core.models.LessonTimeDto
import app.what.schedule.core.models.LessonTypeDto
import app.what.schedule.core.models.OneTimeUnitDto
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

private val TIME_RANGE_REGEX = Regex("""(\d{1,2})[:.](\d{2})\s*[-–—]\s*(\d{1,2})[:.](\d{2})""")
private val SINGLE_TIME_REGEX = Regex("""(\d{1,2})[:.](\d{2})""")

object RKSIReplacementsParser {

    private data class SheetMeta(
        val isClassHourSheet: Boolean,
        val isExamSheet: Boolean,
        val lessonNumber: Int,
        val headerStartTime: LocalTime?,
        val headerEndTime: LocalTime?
    )

    private fun parseSheetMeta(sheetName: String, firstRow: List<String>?): SheetMeta {
        val headerText = firstRow?.joinToString(" ").orEmpty()
        val isExamSheet = sheetName.contains("экзам", ignoreCase = true) ||
            sheetName.contains("консульт", ignoreCase = true) ||
            headerText.contains("экзам", ignoreCase = true) ||
            headerText.contains("консульт", ignoreCase = true)
        val isClassHourSheet = !isExamSheet && (
            sheetName.contains("кл", ignoreCase = true) ||
                sheetName.contains("классн", ignoreCase = true)
            )
        val lessonNumber = when {
            isClassHourSheet -> 0
            "Пара" !in sheetName -> 0
            else -> sheetName.split(" ").last().toIntOrNull() ?: 0
        }

        var startTime: LocalTime? = null
        var endTime: LocalTime? = null
        if (headerText.isNotBlank()) {
            val rangeMatch = TIME_RANGE_REGEX.find(headerText)
            if (rangeMatch != null) {
                startTime = safeLocalTime(rangeMatch.groupValues[1], rangeMatch.groupValues[2])
                endTime = safeLocalTime(rangeMatch.groupValues[3], rangeMatch.groupValues[4])
            } else if (isExamSheet) {
                val singleMatch = SINGLE_TIME_REGEX.find(headerText)
                if (singleMatch != null) {
                    val s = safeLocalTime(singleMatch.groupValues[1], singleMatch.groupValues[2])
                    if (s != null) {
                        startTime = s
                        val endTotalMin = (s.hour * 60 + s.minute + 90).coerceAtMost(23 * 60 + 59)
                        endTime = LocalTime(endTotalMin / 60, endTotalMin % 60)
                    }
                }
            }
        }

        return SheetMeta(
            isClassHourSheet = isClassHourSheet,
            isExamSheet = isExamSheet,
            lessonNumber = lessonNumber,
            headerStartTime = startTime,
            headerEndTime = endTime
        )
    }

    private fun safeLocalTime(h: String, m: String): LocalTime? = runCatching {
        LocalTime(h.toInt(), m.toInt())
    }.getOrNull()

    private fun isHeaderLabelRow(auditory: String, rawGroups: String): Boolean {
        val cleanAud = auditory.trim().lowercase()
        val cleanGrp = rawGroups.trim().lowercase()
        return cleanAud == "ауд." || cleanAud == "ауд" || cleanAud == "аудитория" ||
            cleanGrp == "группа" || cleanGrp == "группы"
    }

    fun extractEntities(
        sheets: Map<String, List<List<String>>>,
        columns: Int
    ): Pair<Set<String>, Set<String>> {
        val groups = linkedSetOf<String>()
        val teachers = linkedSetOf<String>()
        sheets.values.forEach { rows ->
            var emptyRows = 0
            rows.forEachIndexed { rowIndex, row ->
                if (rowIndex == 0 || emptyRows > 5) return@forEachIndexed
                if (row.isEmpty() || row.all { it.isBlank() }) {
                    emptyRows++
                    return@forEachIndexed
                }
                for (i in 0 until columns) {
                    val firstCellIndex = i * 3
                    val auditory = row.getOrNull(firstCellIndex)?.trim().orEmpty()
                    val rawGroups = row.getOrNull(firstCellIndex + 1)?.trim().orEmpty()
                    val rawTeacher = row.getOrNull(firstCellIndex + 2)?.trim().orEmpty()
                    if (auditory.isEmpty() || rawGroups.isEmpty() || rawTeacher.isEmpty()) continue
                    if (isHeaderLabelRow(auditory, rawGroups)) continue
                    rawGroups.split(',', '+', '/')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it.any { ch -> ch.isLetter() } }
                        .forEach { groups.add(it) }
                    rawTeacher.split(',', '+', ';', '/')
                        .map { it.replace("__", "_").trim() }
                        .filter { it.isNotEmpty() && it.any { ch -> ch.isLetter() } }
                        .forEach { teachers.add(it) }
                }
            }
        }
        return groups to teachers
    }

    fun parse(
        sheets: Map<String, List<List<String>>>,
        columns: Int,
        date: LocalDate,
        predicate: (teacher: String, group: String) -> Boolean
    ): List<LessonDto> {
        val lessons = mutableListOf<LessonDto>()

        sheets.forEach { (sheetName, rows) ->
            var emptyRows = 0
            var rowIndex = -1
            val otUnits = mutableListOf<OneTimeUnitDto>()

            val meta = parseSheetMeta(sheetName, rows.firstOrNull())

            for (row in rows) {
                rowIndex++
                if (rowIndex == 0) continue
                if (emptyRows > 5) break

                if (row.isEmpty() || row.all { it.isBlank() }) {
                    emptyRows++
                } else {
                    (0 until columns).mapNotNull { i ->
                        val firstCellIndex = i * 3
                        val auditory = row.getOrNull(firstCellIndex)?.trim()?.ifEmpty { null } ?: return@mapNotNull null
                        val teacher = row.getOrNull(firstCellIndex + 2)?.trim()?.ifEmpty { null } ?: return@mapNotNull null
                        val rawGroups = row.getOrNull(firstCellIndex + 1)?.trim()?.ifEmpty { null } ?: return@mapNotNull null
                        if (isHeaderLabelRow(auditory, rawGroups)) return@mapNotNull null
                        val groups = rawGroups
                            .split(',', '+', '/')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && predicate(teacher, it) }
                            .ifEmpty { null } ?: return@mapNotNull null

                        groups.map { groupName ->
                            OneTimeUnitDto(
                                teacher = teacher.replace("__", "_"),
                                group = groupName,
                                room = try { auditory.toFloat().toInt().toString() } catch (_: Exception) { auditory },
                                additional = if (columns == 1) "2" else "1"
                            )
                        }
                    }.let { otUnits.addAll(it.flatten()) }

                    if (otUnits.isNotEmpty()) {
                        val isClassHour = !meta.isExamSheet && (meta.lessonNumber == 0 || meta.isClassHourSheet)
                        val defaultStartTime = meta.headerStartTime
                            ?: if (isClassHour) LocalTime(13, 5) else LocalTime(0, 0)
                        val defaultEndTime = meta.headerEndTime
                            ?: if (isClassHour) LocalTime(14, 5) else LocalTime(0, 0)
                        val subject = when {
                            meta.isExamSheet -> "Экзамен / консультация"
                            isClassHour -> "Классный час"
                            else -> ""
                        }
                        val type = when {
                            meta.isExamSheet -> LessonTypeDto.EXAM
                            isClassHour -> LessonTypeDto.CLASS_HOUR
                            else -> LessonTypeDto.OTHER
                        }
                        lessons.add(
                            LessonDto(
                                date = date,
                                number = if (isClassHour) 0 else meta.lessonNumber,
                                startTime = defaultStartTime,
                                endTime = defaultEndTime,
                                otUnits = otUnits.toList(),
                                subject = subject,
                                type = type
                            )
                        )
                        otUnits.clear()
                    }
                }
            }
        }

        val mergedLessons = lessons.groupBy { Triple(it.date, it.number, it.startTime) }
            .map { (_, groupLessons) ->
                groupLessons.first().copy(
                    otUnits = groupLessons.flatMap { it.otUnits }.distinct()
                )
            }

        return mergedLessons
    }

    private fun normalize(name: String): String = name
        .replace(" ", "")
        .replace("-", "")
        .replace("—", "")
        .replace("–", "")
        .replace(".", "")
        .replace("c", "с", ignoreCase = true)
        .replace("a", "а", ignoreCase = true)
        .replace("e", "е", ignoreCase = true)
        .replace("o", "о", ignoreCase = true)
        .replace("p", "р", ignoreCase = true)
        .replace("x", "х", ignoreCase = true)
        .trim()
        .lowercase()

    private fun surnameAndInitials(raw: String): Pair<String, String>? {
        val parts = raw.replace('\u00A0', ' ').trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        val surname = normalize(parts[0])
        if (parts.size == 1) return surname to ""
        val initials = parts.drop(1).flatMap { part ->
            part.split('.').mapNotNull { token ->
                val trimmed = token.trim()
                if (trimmed.isNotEmpty()) normalize(trimmed.first().toString()) else null
            }
        }.joinToString("")
        return surname to initials
    }

    private fun isSameTeacher(baseTeacher: String?, repTeacher: String?): Boolean {
        if (baseTeacher.isNullOrBlank() || repTeacher.isNullOrBlank()) return false
        val cleanBase = normalize(baseTeacher)
        val cleanRep = normalize(repTeacher)
        if (cleanBase == cleanRep || cleanBase.startsWith(cleanRep) || cleanRep.startsWith(cleanBase)) return true

        val parsedBase = surnameAndInitials(baseTeacher) ?: return false
        val parsedRep = surnameAndInitials(repTeacher) ?: return false
        if (parsedBase.first != parsedRep.first || parsedBase.second.isEmpty() || parsedRep.second.isEmpty()) return false
        return if (parsedBase.second.length >= 2 && parsedRep.second.length >= 2) {
            parsedBase.second == parsedRep.second
        } else {
            parsedBase.second.startsWith(parsedRep.second) || parsedRep.second.startsWith(parsedBase.second)
        }
    }

    fun applyReplacements(
        baseLessons: List<LessonDto>,
        replacements: List<LessonDto>,
        timeSchedule: List<LessonTimeDto>,
        subjectResolver: ((teacher: String, group: String) -> String?)? = null
    ): List<LessonDto> {
        val cleanBaseLessons = baseLessons.groupBy { Triple(it.date, it.startTime, it.subject) }
            .map { (_, groupLessons) ->
                groupLessons.first().copy(
                    otUnits = groupLessons.flatMap { it.otUnits }.distinct()
                )
            }

        if (replacements.isEmpty()) {
            return cleanBaseLessons.sortedWith(compareBy({ it.startTime }, { it.number }))
        }

        val cleanReplacements = replacements.groupBy { it.date to it.number }
            .map { (_, groupLessons) ->
                groupLessons.first().copy(
                    otUnits = groupLessons.flatMap { it.otUnits }.distinct()
                )
            }

        val minTime = LocalTime(0, 0)
        val unionSchedule = mutableMapOf<Int, Pair<LessonDto?, LessonDto?>>()
        cleanReplacements.forEach { unionSchedule[it.number] = it to null }
        cleanBaseLessons.forEach { unionSchedule[it.number] = unionSchedule[it.number]?.first to it }

        return unionSchedule.mapNotNull { (_, pair) ->
            val replacement = pair.first
            val lesson = pair.second

            if (replacement == null && lesson != null) {
                // Пары нет в планшетке замен, хотя для группы были замены в этот день -> пара отменена
                lesson.copy(state = LessonStateDto.REMOVED)
            } else if (replacement != null && lesson == null) {
                // Добавленная пара
                val lessonTime = timeSchedule.firstOrNull { it.number == replacement.number }
                val repTeacher = replacement.otUnits.firstOrNull()?.teacher.orEmpty().trim()
                val repGroup = replacement.otUnits.firstOrNull()?.group.orEmpty().trim()
                val resolvedSubject = if (repTeacher.isNotEmpty()) subjectResolver?.invoke(repTeacher, repGroup) else null

                val isExam = replacement.type == LessonTypeDto.EXAM ||
                    replacement.subject.contains("экзам", ignoreCase = true) ||
                    replacement.subject.contains("консульт", ignoreCase = true)
                val isClassHour = !isExam && (
                    replacement.number == 0 ||
                        replacement.subject.contains("Классный", ignoreCase = true) ||
                        replacement.type == LessonTypeDto.CLASS_HOUR
                    )

                val subject = when {
                    isClassHour -> "Классный час"
                    replacement.subject.isNotBlank() -> replacement.subject
                    !resolvedSubject.isNullOrBlank() -> resolvedSubject
                    else -> "Предмет не указан"
                }

                val classHourStart = LocalTime(13, 5)
                val classHourEnd = LocalTime(14, 5)
                val start = if (isExam && replacement.startTime != minTime) {
                    replacement.startTime
                } else {
                    lessonTime?.start
                        ?: if (isClassHour) classHourStart else replacement.startTime.takeIf { it != minTime } ?: minTime
                }
                val end = if (isExam && replacement.endTime != minTime) {
                    replacement.endTime
                } else {
                    lessonTime?.end
                        ?: if (isClassHour) classHourEnd else replacement.endTime.takeIf { it != minTime } ?: minTime
                }

                replacement.copy(
                    number = if (isClassHour) 0 else replacement.number,
                    state = if (isExam) LessonStateDto.COMMON else LessonStateDto.ADDED,
                    startTime = start,
                    endTime = end,
                    subject = subject,
                    type = when {
                        isExam -> LessonTypeDto.EXAM
                        isClassHour -> LessonTypeDto.CLASS_HOUR
                        else -> replacement.type
                    }
                )
            } else if (replacement != null && lesson != null) {
                val isClassHour = replacement.number == 0 ||
                    replacement.subject.contains("Классный", ignoreCase = true) ||
                    replacement.type == LessonTypeDto.CLASS_HOUR ||
                    lesson.number == 0 ||
                    lesson.type == LessonTypeDto.CLASS_HOUR ||
                    lesson.subject.contains("Классный", ignoreCase = true)

                val classHourStart = LocalTime(13, 5)
                val classHourEnd = LocalTime(14, 5)

                if (lesson.equalsWithReplacement(replacement)) {
                    // Преподаватель и аудитория совпадают с базовым расписанием -> пара НЕ изменена
                    if (isClassHour) {
                        val start = lesson.startTime.takeIf { it != minTime } ?: classHourStart
                        val end = lesson.endTime.takeIf { it != minTime } ?: classHourEnd
                        lesson.copy(number = 0, type = LessonTypeDto.CLASS_HOUR, startTime = start, endTime = end)
                    } else {
                        lesson
                    }
                } else {
                    // Преподаватель или аудитория изменились -> пара изменена
                    val lessonTime = timeSchedule.firstOrNull { it.number == replacement.number }
                    val repTeacher = replacement.otUnits.firstOrNull()?.teacher.orEmpty().trim()
                    val repGroup = replacement.otUnits.firstOrNull()?.group.orEmpty().trim()
                    val sameTeacher = lesson.otUnits.any { isSameTeacher(it.teacher, repTeacher) }

                    val subject = when {
                        isClassHour -> "Классный час"
                        replacement.subject.isNotBlank() -> replacement.subject
                        sameTeacher -> lesson.subject.ifEmpty { "Предмет не указан" }
                        else -> {
                            val resolved = if (repTeacher.isNotEmpty()) subjectResolver?.invoke(repTeacher, repGroup) else null
                            if (!resolved.isNullOrBlank()) resolved else "Предмет не указан"
                        }
                    }

                    val targetType = when {
                        isClassHour -> LessonTypeDto.CLASS_HOUR
                        sameTeacher -> lesson.type
                        else -> LessonTypeDto.COMMON
                    }

                    val start = lesson.startTime.takeIf { it != minTime }
                        ?: (lessonTime?.start ?: if (isClassHour) classHourStart else replacement.startTime.takeIf { it != minTime } ?: minTime)
                    val end = lesson.endTime.takeIf { it != minTime }
                        ?: (lessonTime?.end ?: if (isClassHour) classHourEnd else replacement.endTime.takeIf { it != minTime } ?: minTime)

                    replacement.copy(
                        number = if (isClassHour) 0 else replacement.number,
                        state = LessonStateDto.CHANGED,
                        startTime = start,
                        endTime = end,
                        subject = subject,
                        type = targetType
                    )
                }
            } else {
                null
            }
        }.sortedWith(compareBy({ it.startTime }, { it.number }))
    }
}

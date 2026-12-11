package app.what.tools.sync

import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.GroupDto
import app.what.schedule.core.models.LessonDto
import app.what.schedule.core.models.LessonStateDto
import app.what.schedule.core.models.OneTimeUnitDto
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import java.io.File
import kotlinx.serialization.encodeToString

private data class CombinedSlotKey(
    val date: LocalDate,
    val startTime: LocalTime,
    val teacherKey: String,
    val locationKey: String
)

private val COMBINED_ROOM_PREFIX_REGEX = Regex("""(?:^|(?<=[\s,;]))(?:ауд\.?|каб\.?|aud\.?)\s*""", RegexOption.IGNORE_CASE)
private val COMBINED_TEACHER_TITLE_REGEX = Regex("""^(?:(?:ст\.?\s*преп\.?|преп\.?|доц\.?|проф\.?|асс\.?|зав\.?\s*каф\.?)\s+)+""", RegexOption.IGNORE_CASE)
private val COMBINED_DORM_ROOM_REGEX = Regex("""^общ\.?\s*(?:№\s*)?(\d+)(?:\s*[-—–./]\s*[0-9а-яa-z]+)?$""")
private val COMBINED_GYM_ROOM_REGEX = Regex("""^с[/\\.]?\s*з\.?\s*(?:№\s*)?\d*$""")
private val COMBINED_BRACKETS_REGEX = Regex("""\[.*?\]""")
private val COMBINED_TEACHER_SPLIT_REGEX = Regex("""[,;\n/]""")
private val COMBINED_WHITESPACE_REGEX = Regex("""\s+""")
private val COMBINED_IGNORED_MARKERS = setOf(
    "-", "—", "–", "_",
    "вакансия", "исключен", "ремонт", "кпк", "нет", "свободно", "занято"
)

private fun normalizeCombinedText(raw: String): String = raw
    .replace('\u00A0', ' ')
    .replace("c", "с", ignoreCase = true)
    .replace("a", "а", ignoreCase = true)
    .replace("e", "е", ignoreCase = true)
    .replace("o", "о", ignoreCase = true)
    .replace("p", "р", ignoreCase = true)
    .replace("x", "х", ignoreCase = true)
    .replace("k", "к", ignoreCase = true)
    .replace("m", "м", ignoreCase = true)
    .replace("t", "т", ignoreCase = true)
    .replace("h", "н", ignoreCase = true)
    .replace("b", "в", ignoreCase = true)
    .lowercase()
    .replace('ё', 'е')

private fun extractTeacherKeys(rawTeacher: String): List<String> {
    return COMBINED_TEACHER_SPLIT_REGEX.split(rawTeacher)
        .mapNotNull { part ->
            val cleaned = COMBINED_TEACHER_TITLE_REGEX.replace(
                COMBINED_BRACKETS_REGEX.replace(part, "")
                    .replace('\u00A0', ' ')
                    .replace(COMBINED_WHITESPACE_REGEX, " ")
                    .trim(),
                ""
            ).trim()
            val normalizedMarker = normalizeCombinedText(cleaned)
            if (cleaned.isBlank() ||
                normalizedMarker in COMBINED_IGNORED_MARKERS ||
                normalizedMarker.startsWith("вакансия") ||
                normalizedMarker.startsWith("исключен")
            ) {
                return@mapNotNull null
            }

            val tokens = cleaned.split(COMBINED_WHITESPACE_REGEX)
                .flatMap { token -> token.split('.') }
                .map { normalizeCombinedText(it).trim() }
                .filter { it.isNotBlank() }

            if (tokens.isEmpty()) return@mapNotNull null
            val surname = tokens.first().replace("-", "").replace("—", "")
            if (surname.isBlank()) return@mapNotNull null
            val initials = tokens.drop(1).take(2).mapNotNull { it.firstOrNull() }.joinToString("")
            "$surname|$initials"
        }
        .distinct()
}

private fun normalizeRoomKey(rawRoom: String): String {
    val trimmed = COMBINED_ROOM_PREFIX_REGEX.replace(rawRoom.replace('\u00A0', ' '), "")
        .trim()
        .removeSuffix(".0")
    if (trimmed.isBlank() || trimmed == "-" || trimmed == "—" || trimmed == "–" || trimmed == "_") {
        return ""
    }
    val normalizedText = normalizeCombinedText(trimmed)
    COMBINED_DORM_ROOM_REGEX.matchEntire(normalizedText)?.let { match ->
        return "общ${match.groupValues[1]}"
    }
    if (COMBINED_GYM_ROOM_REGEX.matches(normalizedText)) {
        return "с/з"
    }
    return normalizedText
        .replace(COMBINED_WHITESPACE_REGEX, "")
        .replace("-", "")
        .replace("—", "")
        .replace("–", "")
        .replace(".", "")
}

private fun normalizeGroupKey(rawGroup: String): String =
    normalizeCombinedText(rawGroup)
        .replace(COMBINED_WHITESPACE_REGEX, "")
        .replace("-", "")
        .replace("—", "")
        .replace("–", "")

private fun buildSlotKeysForUnit(
    dayDate: LocalDate,
    lesson: LessonDto,
    unit: OneTimeUnitDto
): List<CombinedSlotKey> {
    val teacherKeys = extractTeacherKeys(unit.teacher)
    if (teacherKeys.isEmpty()) return emptyList()

    val online = unit.onlineUrl?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
    val roomKey = normalizeRoomKey(unit.room)
    val buildingKey = normalizeCombinedText(unit.additional)
        .replace(COMBINED_WHITESPACE_REGEX, "")
        .trim()
        .let { if (it in COMBINED_IGNORED_MARKERS || it.isBlank()) "" else it }
    val subjectRaw = unit.subject?.takeIf { it.isNotBlank() } ?: lesson.subject
    val subjectKey = normalizeCombinedText(subjectRaw)
        .replace(COMBINED_WHITESPACE_REGEX, " ")
        .trim()

    val locationKey = when {
        online != null -> "url:$online"
        roomKey.isNotEmpty() -> if (buildingKey.isNotEmpty()) "room:$buildingKey:$roomKey" else "room:$roomKey"
        subjectKey.isNotEmpty() -> "subj:$subjectKey"
        else -> return emptyList()
    }

    return teacherKeys.map { teacherKey ->
        CombinedSlotKey(
            date = dayDate,
            startTime = lesson.startTime,
            teacherKey = teacherKey,
            locationKey = locationKey
        )
    }
}

/**
 * Пост-обработка групповых расписаний: находит совмещённые пары (совпадают дата, время начала,
 * преподаватель и аудитория/онлайн-ссылка/предмет) и заполняет `LessonDto.combinedGroups`
 * списком остальных групп (без текущей группы и отменённых пар).
 */
fun enrichCombinedLessons(
    groupSchedules: List<Pair<GroupDto, List<DayScheduleDto>>>
): List<Pair<GroupDto, List<DayScheduleDto>>> {
    if (groupSchedules.size < 2) return groupSchedules

    // Проход 1: индекс (дата, время, преподаватель, аудитория) -> группы в этом слоте
    val slotIndex = HashMap<CombinedSlotKey, LinkedHashMap<String, String>>()

    for ((group, days) in groupSchedules) {
        val displayName = group.name.trim().ifEmpty { group.id.trim() }
        val groupKey = normalizeGroupKey(displayName)
        if (groupKey.isEmpty()) continue

        for (day in days) {
            for (lesson in day.lessons) {
                if (lesson.state == LessonStateDto.REMOVED) continue
                for (unit in lesson.otUnits) {
                    for (slotKey in buildSlotKeysForUnit(day.date, lesson, unit)) {
                        val groupsInSlot = slotIndex.getOrPut(slotKey) { LinkedHashMap() }
                        groupsInSlot.putIfAbsent(groupKey, displayName)
                    }
                }
            }
        }
    }

    // Проход 2: проставляем каждой паре список параллельных групп
    return groupSchedules.map { (group, days) ->
        val displayName = group.name.trim().ifEmpty { group.id.trim() }
        val currentGroupKey = normalizeGroupKey(displayName)

        val enrichedDays = days.map { day ->
            val enrichedLessons = day.lessons.map { lesson ->
                if (lesson.state == LessonStateDto.REMOVED) {
                    if (lesson.combinedGroups.isEmpty()) lesson else lesson.copy(combinedGroups = emptyList())
                } else {
                    val combined = LinkedHashMap<String, String>()
                    for (unit in lesson.otUnits) {
                        for (slotKey in buildSlotKeysForUnit(day.date, lesson, unit)) {
                            val groupsInSlot = slotIndex[slotKey] ?: continue
                            for ((otherKey, otherName) in groupsInSlot) {
                                if (otherKey != currentGroupKey) {
                                    combined.putIfAbsent(otherKey, otherName)
                                }
                            }
                        }
                    }
                    val sortedNames = combined.values.sorted()
                    if (sortedNames == lesson.combinedGroups) lesson
                    else lesson.copy(combinedGroups = sortedNames)
                }
            }
            day.copy(lessons = enrichedLessons)
        }
        group to enrichedDays
    }
}

fun writeEnrichedGroupSchedules(
    groupsDir: File,
    fetched: List<Pair<GroupDto, List<DayScheduleDto>>>,
    institutionTag: String
): Int {
    val enriched = enrichCombinedLessons(fetched)
    var combinedLessonsCount = 0
    for ((group, schedule) in enriched) {
        if (schedule.isEmpty()) continue
        combinedLessonsCount += schedule.sumOf { day -> day.lessons.count { it.combinedGroups.isNotEmpty() } }
        val safeId = sanitizeFileName(group.id.ifEmpty { group.name })
        File(groupsDir, "$safeId.json").writeText(json.encodeToString(schedule))
    }
    println("  [$institutionTag] Enriched ${enriched.size} group schedules ($combinedLessonsCount combined lesson entries)")
    return enriched.size
}

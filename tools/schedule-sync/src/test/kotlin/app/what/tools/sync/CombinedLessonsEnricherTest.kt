package app.what.tools.sync

import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.GroupDto
import app.what.schedule.core.models.LessonDto
import app.what.schedule.core.models.LessonStateDto
import app.what.schedule.core.models.LessonTypeDto
import app.what.schedule.core.models.LessonsScheduleTypeDto
import app.what.schedule.core.models.OneTimeUnitDto
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CombinedLessonsEnricherTest {

    private val testDate = LocalDate(2026, 12, 9)

    private fun lesson(
        number: Int = 1,
        startTime: LocalTime = LocalTime(9, 0),
        endTime: LocalTime = LocalTime(10, 30),
        subject: String = "Базы данных",
        teacher: String,
        group: String,
        room: String = "204",
        state: LessonStateDto = LessonStateDto.COMMON,
        extraUnits: List<OneTimeUnitDto> = emptyList()
    ) = LessonDto(
        date = testDate,
        number = number,
        startTime = startTime,
        endTime = endTime,
        subject = subject,
        otUnits = listOf(OneTimeUnitDto(teacher = teacher, group = group, room = room)) + extraUnits,
        type = LessonTypeDto.LECTURE,
        state = state
    )

    private fun day(vararg lessons: LessonDto) = DayScheduleDto(
        date = testDate,
        scheduleType = LessonsScheduleTypeDto.COMMON,
        lessons = lessons.toList()
    )

    @Test
    fun `combines parallel groups with matching teacher and room ignoring self and subgroups`() {
        val g1 = GroupDto(id = "1", name = "ИС-31")
        val g2 = GroupDto(id = "2", name = "ИС-32")
        val g3 = GroupDto(id = "3", name = "ПО-31")

        val input = listOf(
            g1 to listOf(
                day(
                    lesson(
                        teacher = "Арутюнян М.М.",
                        group = "ИС-31",
                        room = "204",
                        extraUnits = listOf(
                            OneTimeUnitDto(teacher = "Арутюнян М.М.", group = "ИС-31 (2 п/г)", room = "204")
                        )
                    )
                )
            ),
            g2 to listOf(
                day(
                    lesson(
                        teacher = "Арутюнян Марина Михайловна",
                        group = "ИС-32",
                        room = "ауд. 204"
                    )
                )
            ),
            g3 to listOf(
                day(
                    lesson(
                        teacher = "Арутюнян М.М.",
                        group = "ПО-31",
                        room = "204"
                    )
                )
            )
        )

        val result = enrichCombinedLessons(input).toMap()

        assertEquals(listOf("ИС-32", "ПО-31"), result[g1]!!.first().lessons.first().combinedGroups)
        assertEquals(listOf("ИС-31", "ПО-31"), result[g2]!!.first().lessons.first().combinedGroups)
        assertEquals(listOf("ИС-31", "ИС-32"), result[g3]!!.first().lessons.first().combinedGroups)
    }

    @Test
    fun `does not combine different rooms, different initials, vacancies, or removed lessons`() {
        val g1 = GroupDto(id = "1", name = "ИС-31")
        val g2 = GroupDto(id = "2", name = "ИС-32")
        val g3 = GroupDto(id = "3", name = "ИС-33")
        val g4 = GroupDto(id = "4", name = "ИС-34")
        val g5 = GroupDto(id = "5", name = "ИС-35")

        val input = listOf(
            // Active in room 101 with Иванов А.А.
            g1 to listOf(day(lesson(teacher = "Иванов А.А.", group = "ИС-31", room = "101"))),
            // Same surname & room, different initials -> NOT combined
            g2 to listOf(day(lesson(teacher = "Иванов П.С.", group = "ИС-32", room = "101"))),
            // Same teacher & time, different room -> NOT combined
            g3 to listOf(day(lesson(teacher = "Иванов А.А.", group = "ИС-33", room = "305"))),
            // Same teacher & room, but REMOVED -> does NOT combine with g1
            g4 to listOf(day(lesson(teacher = "Иванов А.А.", group = "ИС-34", room = "101", state = LessonStateDto.REMOVED))),
            // Vacancy without teacher
            g5 to listOf(day(lesson(teacher = "Вакансия", group = "ИС-35", room = "101")))
        )

        val result = enrichCombinedLessons(input).toMap()

        for (g in listOf(g1, g2, g3, g4, g5)) {
            assertTrue(
                result[g]!!.first().lessons.first().combinedGroups.isEmpty(),
                "Expected no combined groups for ${g.name}"
            )
        }
    }

    @Test
    fun `legacy LessonDto json without combinedGroups deserializes with emptyList`() {
        val raw = """
            {
              "date": "2026-12-09",
              "number": 1,
              "startTime": "09:00",
              "endTime": "10:30",
              "subject": "Математика",
              "otUnits": [{"teacher": "Петров И.И.", "group": "ИС-31", "room": "101"}],
              "type": "LECTURE"
            }
        """.trimIndent()
        val parser = Json { ignoreUnknownKeys = true }
        val parsed = parser.decodeFromString<LessonDto>(raw)
        assertTrue(parsed.combinedGroups.isEmpty())
    }
}

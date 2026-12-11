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
        additional: String = "",
        state: LessonStateDto = LessonStateDto.COMMON,
        extraUnits: List<OneTimeUnitDto> = emptyList()
    ) = LessonDto(
        date = testDate,
        number = number,
        startTime = startTime,
        endTime = endTime,
        subject = subject,
        otUnits = listOf(OneTimeUnitDto(teacher = teacher, group = group, room = room, additional = additional)) + extraUnits,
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
    fun `combines dormitory slot variants like Общ№1-1 and Общ1-2 for the same teacher`() {
        val is33 = GroupDto(id = "69", name = "ИС-33")
        val is37 = GroupDto(id = "73", name = "ИС-37")
        val is31 = GroupDto(id = "67", name = "ИС-31")
        val isDorm2 = GroupDto(id = "99", name = "ИС-99")

        val input = listOf(
            is33 to listOf(
                day(
                    lesson(number = 4, startTime = LocalTime(13, 10), endTime = LocalTime(14, 40), teacher = "Трифанкова А.А.", group = "ИС-33", room = "Общ№1-1"),
                    lesson(number = 5, startTime = LocalTime(15, 0), endTime = LocalTime(16, 30), teacher = "Трифанкова А.А.", group = "ИС-33", room = "Общ1-2")
                )
            ),
            is37 to listOf(
                day(
                    lesson(number = 4, startTime = LocalTime(13, 10), endTime = LocalTime(14, 40), teacher = "Трифанкова А.А.", group = "ИС-37", room = "Общ№1-2"),
                    lesson(number = 5, startTime = LocalTime(15, 0), endTime = LocalTime(16, 30), teacher = "Трифанкова А.А.", group = "ИС-37", room = "Общ№1-1")
                )
            ),
            // Different teacher at the same time in dorm 1 must stay separate
            is31 to listOf(
                day(lesson(number = 4, startTime = LocalTime(13, 10), endTime = LocalTime(14, 40), teacher = "Кошкина А.А.", group = "ИС-31", room = "Общ1-1"))
            ),
            // Different dorm building must stay separate
            isDorm2 to listOf(
                day(lesson(number = 4, startTime = LocalTime(13, 10), endTime = LocalTime(14, 40), teacher = "Трифанкова А.А.", group = "ИС-99", room = "Общ№2-1"))
            )
        )

        val result = enrichCombinedLessons(input).toMap()

        assertEquals(listOf("ИС-37"), result[is33]!!.first().lessons[0].combinedGroups)
        assertEquals(listOf("ИС-37"), result[is33]!!.first().lessons[1].combinedGroups)
        assertEquals(listOf("ИС-33"), result[is37]!!.first().lessons[0].combinedGroups)
        assertEquals(listOf("ИС-33"), result[is37]!!.first().lessons[1].combinedGroups)
        assertTrue(result[is31]!!.first().lessons.first().combinedGroups.isEmpty())
        assertTrue(result[isDorm2]!!.first().lessons.first().combinedGroups.isEmpty())
    }

    @Test
    fun `combines gym sections, normalizes yo to e, ignores placeholders and separates buildings`() {
        val g1 = GroupDto(id = "1", name = "ИКС-22")
        val g2 = GroupDto(id = "2", name = "ИС-22")
        val g3 = GroupDto(id = "3", name = "ИКС-31")
        val g4 = GroupDto(id = "4", name = "ИКС-32")

        val input = listOf(
            g1 to listOf(
                day(
                    lesson(number = 5, startTime = LocalTime(15, 0), endTime = LocalTime(16, 30), subject = "ФИЗКУЛЬТУРА", teacher = "Ерёменко Э.Н.", group = "ИКС-22", room = "с/з4", additional = "1"),
                    lesson(number = 1, startTime = LocalTime(8, 0), endTime = LocalTime(9, 30), subject = "Математика", teacher = "Исключён", group = "ИКС-22", room = "109", additional = "1")
                )
            ),
            g2 to listOf(
                day(
                    lesson(number = 5, startTime = LocalTime(15, 0), endTime = LocalTime(16, 30), subject = "ФИЗКУЛЬТУРА", teacher = "ст. преп. Еременко Э.Н.", group = "ИС-22", room = "с/з3", additional = "1"),
                    lesson(number = 1, startTime = LocalTime(8, 0), endTime = LocalTime(9, 30), subject = "Математика", teacher = "Исключён", group = "ИС-22", room = "109", additional = "1")
                )
            ),
            // Same room number in DIFFERENT buildings must NOT combine
            g3 to listOf(
                day(lesson(number = 2, startTime = LocalTime(9, 40), endTime = LocalTime(11, 10), subject = "Физика", teacher = "Иванов И.И.", group = "ИКС-31", room = "204", additional = "1"))
            ),
            g4 to listOf(
                day(lesson(number = 2, startTime = LocalTime(9, 40), endTime = LocalTime(11, 10), subject = "Физика", teacher = "Иванов И.И.", group = "ИКС-32", room = "204", additional = "8"))
            )
        )

        val result = enrichCombinedLessons(input).toMap()

        assertEquals(listOf("ИС-22"), result[g1]!!.first().lessons[0].combinedGroups)
        assertTrue(result[g1]!!.first().lessons[1].combinedGroups.isEmpty())
        assertEquals(listOf("ИКС-22"), result[g2]!!.first().lessons[0].combinedGroups)
        assertTrue(result[g2]!!.first().lessons[1].combinedGroups.isEmpty())
        assertTrue(result[g3]!!.first().lessons.first().combinedGroups.isEmpty())
        assertTrue(result[g4]!!.first().lessons.first().combinedGroups.isEmpty())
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

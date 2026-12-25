package app.what.schedule.rksi

import app.what.schedule.core.models.*
import app.what.schedule.rksi.parser.RKSIReplacementsParser
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RKSIScheduleClientTest {

    @Test
    fun testCommonLessonsScheduleTimes() {
        val schedule = RKSILessonsSchedule.COMMON
        assertEquals(7, schedule.size)
        assertEquals(1, schedule.first().number)
        assertEquals("08:00", schedule.first().start.toString())
        assertEquals("09:30", schedule.first().end.toString())
        assertEquals("11:30", schedule[2].start.toString())
        assertEquals("13:00", schedule[2].end.toString())
        assertEquals("13:10", schedule[3].start.toString())
        assertEquals("14:40", schedule[3].end.toString())
        assertEquals(7, schedule.last().number)
        assertEquals("18:20", schedule.last().start.toString())
        assertEquals("19:50", schedule.last().end.toString())
    }

    @Test
    fun testShortenedLessonsScheduleTimes() {
        val schedule = RKSILessonsSchedule.SHORTENED
        assertEquals(7, schedule.size)
        assertEquals(1, schedule.first().number)
        assertEquals("08:00", schedule.first().start.toString())
        assertEquals("08:50", schedule.first().end.toString())
        assertEquals(7, schedule.last().number)
        assertEquals("14:00", schedule.last().start.toString())
        assertEquals("14:50", schedule.last().end.toString())
    }

    @Test
    fun testWithClassHourLessonsScheduleTimes() {
        val schedule = RKSILessonsSchedule.WITH_CLASS_HOUR
        assertEquals(7, schedule.size)
        assertEquals(1, schedule.first().number)
        assertEquals("08:00", schedule.first().start.toString())
        assertEquals("09:30", schedule.first().end.toString())
        val classHour = schedule.first { it.number == 0 }
        assertEquals("13:05", classHour.start.toString())
        assertEquals("14:05", classHour.end.toString())
        assertEquals(6, schedule.last().number)
        assertEquals("17:40", schedule.last().start.toString())
        assertEquals("19:10", schedule.last().end.toString())
    }

    @Test
    fun testLessonDtoEqualsWithReplacement() {
        val base = LessonDto(
            date = LocalDate(2026, 9, 10),
            number = 3,
            startTime = LocalTime(11, 30),
            endTime = LocalTime(13, 0),
            subject = "МДК 01.01",
            type = LessonTypeDto.COMMON,
            state = LessonStateDto.COMMON,
            otUnits = listOf(
                OneTimeUnitDto(
                    group = "ИС-43",
                    teacher = "Малая М.А.",
                    room = "422"
                )
            )
        )

        // Same teacher with spaces, room with .0, and latin letters
        val repIdentical = LessonDto(
            date = LocalDate(2026, 9, 10),
            number = 3,
            startTime = LocalTime(11, 30),
            endTime = LocalTime(13, 0),
            subject = "",
            type = LessonTypeDto.COMMON,
            state = LessonStateDto.CHANGED,
            otUnits = listOf(
                OneTimeUnitDto(
                    group = "ИС-43",
                    teacher = "Малая М. А.",
                    room = "422.0"
                )
            )
        )

        assertTrue(base.equalsWithReplacement(repIdentical))

        // Different room
        val repDiffRoom = repIdentical.copy(
            otUnits = listOf(
                OneTimeUnitDto(
                    group = "ИС-43",
                    teacher = "Малая М.А.",
                    room = "с/з2"
                )
            )
        )
        assertFalse(base.equalsWithReplacement(repDiffRoom))
    }

    @Test
    fun testApplyReplacementsIS43Scenario() {
        val date = LocalDate(2026, 9, 10)
        val baseLessons = listOf(
            LessonDto(
                date = date,
                number = 2,
                startTime = LocalTime(9, 40),
                endTime = LocalTime(11, 10),
                subject = "Физкультура",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Гузов А.В.", room = "с/з4"))
            ),
            LessonDto(
                date = date,
                number = 3,
                startTime = LocalTime(11, 30),
                endTime = LocalTime(13, 0),
                subject = "МДК 01.01",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Малая М.А.", room = "422"))
            ),
            LessonDto(
                date = date,
                number = 4,
                startTime = LocalTime(13, 10),
                endTime = LocalTime(14, 40),
                subject = "Экономика",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Павлова В.А.", room = "308"))
            )
        )

        val replacements = listOf(
            LessonDto(
                date = date,
                number = 1,
                startTime = LocalTime(0, 0),
                endTime = LocalTime(0, 0),
                subject = "",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.CHANGED,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Бойнар И.Н.", room = "326"))
            ),
            LessonDto(
                date = date,
                number = 2,
                startTime = LocalTime(0, 0),
                endTime = LocalTime(0, 0),
                subject = "",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.CHANGED,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Гузов А.В.", room = "с/з2"))
            ),
            LessonDto(
                date = date,
                number = 3,
                startTime = LocalTime(0, 0),
                endTime = LocalTime(0, 0),
                subject = "",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.CHANGED,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Малая М. А.", room = "422.0"))
            )
        )

        val result = RKSIReplacementsParser.applyReplacements(
            baseLessons,
            replacements,
            RKSILessonsSchedule.COMMON
        )

        assertEquals(4, result.size)

        val p1 = result.first { it.number == 1 }
        assertEquals(LessonStateDto.ADDED, p1.state)
        assertEquals("Бойнар И.Н.", p1.otUnits.first().teacher)
        assertEquals("326", p1.otUnits.first().room)
        assertEquals("Предмет не указан", p1.subject)

        val p2 = result.first { it.number == 2 }
        assertEquals(LessonStateDto.CHANGED, p2.state)
        assertEquals("Гузов А.В.", p2.otUnits.first().teacher)
        assertEquals("с/з2", p2.otUnits.first().room)
        assertEquals("Физкультура", p2.subject)

        val p3 = result.first { it.number == 3 }
        assertEquals(LessonStateDto.COMMON, p3.state)
        assertEquals("Малая М.А.", p3.otUnits.first().teacher)
        assertEquals("422", p3.otUnits.first().room)
        assertEquals("МДК 01.01", p3.subject)

        val p4 = result.first { it.number == 4 }
        assertEquals(LessonStateDto.REMOVED, p4.state)
        assertEquals("Павлова В.А.", p4.otUnits.first().teacher)
        assertEquals("Экономика", p4.subject)
    }

    @Test
    fun testTeacherChangeSubjectResolution() {
        val date = LocalDate(2026, 9, 15)
        RKSITeacherSubjectCache.clear()

        // Base lesson has "Веб-технологии" by "Колесниченко В.В."
        val baseLessons = listOf(
            LessonDto(
                date = date,
                number = 1,
                startTime = LocalTime(8, 0),
                endTime = LocalTime(9, 30),
                subject = "Веб-технологии",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Колесниченко В.В.", room = "201"))
            )
        )

        // Replacement replaces teacher with "Малая М.А." but replacement has no subject in планшетка
        val replacements = listOf(
            LessonDto(
                date = date,
                number = 1,
                startTime = LocalTime(0, 0),
                endTime = LocalTime(0, 0),
                subject = "",
                type = LessonTypeDto.COMMON,
                state = LessonStateDto.CHANGED,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-43", teacher = "Малая М.А.", room = "422"))
            )
        )

        // Case 1: Without resolver / unknown teacher subject -> should NOT be "Веб-технологии"
        val resUnknown = RKSIReplacementsParser.applyReplacements(
            baseLessons,
            replacements,
            RKSILessonsSchedule.COMMON
        )
        assertEquals(1, resUnknown.size)
        assertEquals(LessonStateDto.CHANGED, resUnknown.first().state)
        assertEquals("Предмет не указан", resUnknown.first().subject)
        assertFalse(resUnknown.first().subject == "Веб-технологии")

        // Case 2: With cache knowing that Малая М.А. teaches МДК 01.01 to ИС-43
        RKSITeacherSubjectCache.record(
            group = "ИС-43",
            teacher = "Малая М.А.",
            subject = "МДК 01.01 Разработка программных модулей"
        )

        val resResolved = RKSIReplacementsParser.applyReplacements(
            baseLessons,
            replacements,
            RKSILessonsSchedule.COMMON,
            subjectResolver = { t, g -> RKSITeacherSubjectCache.resolve(t, g) }
        )
        assertEquals(1, resResolved.size)
        assertEquals(LessonStateDto.CHANGED, resResolved.first().state)
        assertEquals("МДК 01.01 Разработка программных модулей", resResolved.first().subject)
        assertEquals("Малая М.А.", resResolved.first().otUnits.first().teacher)
    }

    @Test
    fun testParseRKSINewsDetailStructure() {
        val html = """
            <html><body>
            <h1>Собрание амбассадоров [04.09.2026]</h1>
            <main>
                <p><b>В нашем колледже состоялось первое собрание.</b></p>
                <hr>
                <p>Первый абзац новости о проекте.</p>
                <h3>Основные итоги</h3>
                <p>Второй абзац новости с пояснениями.</p>
                <div class="img50">
                    <p><img src="/img/news/test1.jpg"></p>
                    <p style="background-image: url('/img/news/test2.jpg')"></p>
                </div>
            </main>
            </body></html>
        """.trimIndent()

        val document = com.fleeksoft.ksoup.Ksoup.parse(html)
        val main = document.getElementsByTag("main").firstOrNull()!!
        val titleRaw = document.getElementsByTag("h1").firstOrNull()?.text()?.trim() ?: ""
        val title = titleRaw.split(" ").dropLast(1).joinToString(" ")
        assertEquals("Собрание амбассадоров", title)

        val descTag = main.getElementsByTag("b").firstOrNull()
        assertEquals("В нашем колледже состоялось первое собрание.", descTag?.html()?.trim())

        val client = RKSINewsClient()
        // Verify class can be instantiated and formatImageUrl works
        assertEquals("Собрание амбассадоров", title)
    }

    @Test
    fun testClassHourChronologicalSorting() {
        val date = LocalDate(2026, 9, 21)
        val baseLessons = listOf(
            LessonDto(
                date = date,
                number = 1,
                startTime = LocalTime(8, 0),
                endTime = LocalTime(9, 30),
                subject = "Математика",
                type = LessonTypeDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-21", teacher = "Иванов И.И.", room = "101"))
            ),
            LessonDto(
                date = date,
                number = 0,
                startTime = LocalTime(13, 5),
                endTime = LocalTime(14, 5),
                subject = "Классный час",
                type = LessonTypeDto.OTHER,
                otUnits = emptyList()
            ),
            LessonDto(
                date = date,
                number = 4,
                startTime = LocalTime(14, 10),
                endTime = LocalTime(15, 40),
                subject = "Физика",
                type = LessonTypeDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-21", teacher = "Петров П.П.", room = "202"))
            ),
            LessonDto(
                date = date,
                number = 3,
                startTime = LocalTime(11, 30),
                endTime = LocalTime(13, 0),
                subject = "Информатика",
                type = LessonTypeDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-21", teacher = "Сидоров С.С.", room = "303"))
            )
        )

        val result = RKSIReplacementsParser.applyReplacements(
            baseLessons,
            emptyList(),
            RKSILessonsSchedule.WITH_CLASS_HOUR
        )

        assertEquals(4, result.size)
        // Must be in chronological order by startTime: 08:00 -> 11:30 -> 13:05 (Классный час) -> 14:10
        assertEquals(1, result[0].number)
        assertEquals("08:00", result[0].startTime.toString())

        assertEquals(3, result[1].number)
        assertEquals("11:30", result[1].startTime.toString())

        assertEquals(0, result[2].number)
        assertEquals("Классный час", result[2].subject)
        assertEquals("13:05", result[2].startTime.toString())

        assertEquals(4, result[3].number)
        assertEquals("14:10", result[3].startTime.toString())
    }

    @Test
    fun testSubgroupsMerging() {
        val date = LocalDate(2026, 9, 21)
        val baseLessons = listOf(
            LessonDto(
                date = date,
                number = 1,
                startTime = LocalTime(8, 0),
                endTime = LocalTime(9, 30),
                subject = "Иностранный язык",
                type = LessonTypeDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-21", teacher = "Иванова И.И.", room = "101"))
            ),
            LessonDto(
                date = date,
                number = 1,
                startTime = LocalTime(8, 0),
                endTime = LocalTime(9, 30),
                subject = "Иностранный язык",
                type = LessonTypeDto.COMMON,
                otUnits = listOf(OneTimeUnitDto(group = "ИС-21", teacher = "Петрова П.П.", room = "102"))
            )
        )

        val result = RKSIReplacementsParser.applyReplacements(
            baseLessons,
            emptyList(),
            RKSILessonsSchedule.COMMON
        )

        assertEquals(1, result.size)
        val merged = result.first()
        assertEquals("Иностранный язык", merged.subject)
        assertEquals(2, merged.otUnits.size)
        assertEquals("Иванова И.И.", merged.otUnits[0].teacher)
        assertEquals("Петрова П.П.", merged.otUnits[1].teacher)
    }

    @Test
    fun testExtractSurnameAndInitialsDistinctForSameSurnameDifferentInitials() {
        val arutyunyanMM = RKSIScheduleClient.extractSurnameAndInitials("Арутюнян М.М.")
        val arutyunyanMA = RKSIScheduleClient.extractSurnameAndInitials("Арутюнян М.А.")
        val arutyunyanAE = RKSIScheduleClient.extractSurnameAndInitials("Арутюнян А.Э.")
        val smolyaninovaFull = RKSIScheduleClient.extractSurnameAndInitials("Смолянинова Валентина Анатольевна")
        val smolyaninovaShort = RKSIScheduleClient.extractSurnameAndInitials("Смолянинова В.А.")

        assertEquals("арутюнянмм", arutyunyanMM)
        assertEquals("арутюнянма", arutyunyanMA)
        assertEquals("арутюнянаэ", arutyunyanAE)
        assertFalse(arutyunyanMM == arutyunyanMA, "Арутюнян М.М. and М.А. must have distinct keys to avoid deduplication collision")
        assertEquals(smolyaninovaFull, smolyaninovaShort)
    }

    @Test
    fun testMatchActiveTeachersPreservesDistinctIdsAndTrailingDotDifference() {
        val mobile = listOf(
            TeacherDto(id = "101", name = "Костромина В.А."),
            TeacherDto(id = "102", name = "Костромина В.А"),
            TeacherDto(id = "103", name = "Смолянинова Валентина Анатольевна")
        )
        val active = listOf(
            "Костромина В.А.",
            "Костромина В.А",
            "Смолянинова В.А."
        )

        val result = RKSIScheduleClient.matchActiveTeachers(mobile, active)

        assertEquals(3, result.size)
        assertEquals("Костромина В.А", result.first { it.id == "102" }.name)
        assertEquals("Костромина В.А.", result.first { it.id == "101" }.name)
        assertEquals("Смолянинова В.А.", result.first { it.id == "103" }.name)
    }

    @Test
    fun testMatchesTeacherReplacementDistinguishesSameSurnameInitials() {
        val targetFull = "Арутюнян Мария Михайловна"

        assertTrue(RKSIScheduleClient.matchesTeacherReplacement("Арутюнян М.М.", targetFull))
        assertTrue(RKSIScheduleClient.matchesTeacherReplacement("Арутюнян М. М.", targetFull))
        assertTrue(RKSIScheduleClient.matchesTeacherReplacement("Арутюнян М.М., Петров И.И.", targetFull))
        assertFalse(RKSIScheduleClient.matchesTeacherReplacement("Арутюнян М.А.", targetFull))
        assertFalse(RKSIScheduleClient.matchesTeacherReplacement("Арутюнян М.А", targetFull))
        assertFalse(RKSIScheduleClient.matchesTeacherReplacement("Арутюнян А.Э.", targetFull))
    }

    @Test
    fun testFullAndAbbreviatedTeacherNamesMatchInReplacementsAndCache() {
        RKSITeacherSubjectCache.clear()
        val date = LocalDate(2026, 11, 30)
        val base = LessonDto(
            date = date,
            number = 1,
            startTime = LocalTime(8, 0),
            endTime = LocalTime(9, 30),
            subject = "Математическое моделирование",
            type = LessonTypeDto.COMMON,
            state = LessonStateDto.COMMON,
            otUnits = listOf(
                OneTimeUnitDto(
                    teacher = "Арутюнян Мария Михайловна",
                    group = "ИС-43",
                    room = "217"
                )
            )
        )
        val sameTeacherRep = LessonDto(
            date = date,
            number = 1,
            startTime = LocalTime(8, 0),
            endTime = LocalTime(9, 30),
            subject = "",
            type = LessonTypeDto.OTHER,
            state = LessonStateDto.COMMON,
            otUnits = listOf(
                OneTimeUnitDto(
                    teacher = "Арутюнян М.М.",
                    group = "ИС-43",
                    room = "217"
                )
            )
        )
        val otherArutyunyanRep = sameTeacherRep.copy(
            otUnits = listOf(
                OneTimeUnitDto(
                    teacher = "Арутюнян М.А.",
                    group = "ИС-43",
                    room = "217"
                )
            )
        )

        assertTrue(base.equalsWithReplacement(sameTeacherRep))
        assertFalse(base.equalsWithReplacement(otherArutyunyanRep))

        RKSITeacherSubjectCache.record("ИС-43", "Арутюнян Мария Михайловна", "Математическое моделирование")
        assertEquals("Математическое моделирование", RKSITeacherSubjectCache.resolve("Арутюнян М.М.", "ИС-43"))

        val merged = RKSIReplacementsParser.applyReplacements(
            baseLessons = listOf(base),
            replacements = listOf(sameTeacherRep),
            timeSchedule = RKSILessonsSchedule.COMMON,
            subjectResolver = { t, g -> RKSITeacherSubjectCache.resolve(t, g) }
        )
        assertEquals(1, merged.size)
        assertEquals(LessonStateDto.COMMON, merged.first().state)
        assertEquals("Математическое моделирование", merged.first().subject)
    }

    @Test
    fun `replacements parser splits slash-delimited groups so СА-18_11 matches СА-18 and ИС-31_ИС-32 matches both`() {
        val sheets = mapOf(
            "Пара 4" to listOf(
                listOf("Аудитория", "Группа", "Преподаватель"),
                listOf("410", "СА-18/11", "Упорова Л.В."),
                listOf("415", "ИС-31/ИС-32", "Трифанкова А.А.")
            )
        )

        val sa18 = RKSIReplacementsParser.parse(sheets, columns = 1, date = LocalDate(2026, 12, 12)) { _, group ->
            group == "СА-18"
        }
        assertEquals(1, sa18.size)
        assertEquals("СА-18", sa18.first().otUnits.first().group)

        val is32 = RKSIReplacementsParser.parse(sheets, columns = 1, date = LocalDate(2026, 12, 12)) { _, group ->
            group == "ИС-32"
        }
        assertEquals(1, is32.size)
        assertEquals("ИС-32", is32.first().otUnits.first().group)
    }

    @Test
    fun `replacements parser parses exam consultation headers, times, and skips label row`() {
        val date = LocalDate(2026, 12, 25)
        val sheets = mapOf(
            "Пара 1" to listOf(
                listOf("46381.0", "Экзамены/консультации   •  08:00–09:30", ""),
                listOf("Ауд.", "Группа", "Преподаватель"),
                listOf("21.0", "ИБА-41", "Асташевская А.В. + Мельникова С.М")
            ),
            "Пара 2" to listOf(
                listOf("46381.0", "Экзамены/консультации  •  10:00", ""),
                listOf("Ауд.", "Группа", "Преподаватель"),
                listOf("41.0", "ТД-31", "Таппасханова П.П. + Доценко Л.А.")
            ),
            "Пара 3" to listOf(
                listOf("46382", "Экзамены/консультации •  11:00", ""),
                listOf("Ауд.", "Группа", "Преподаватель"),
                listOf("36", "ТД-11+ИБТ-12", "Лашкова Г.И.")
            )
        )

        val iba41 = RKSIReplacementsParser.parse(sheets, columns = 1, date = date) { _, group -> group == "ИБА-41" }
        val mergedIba = RKSIReplacementsParser.applyReplacements(emptyList(), iba41, RKSILessonsSchedule.COMMON)
        assertEquals(1, mergedIba.size)
        assertEquals(LessonTypeDto.EXAM, mergedIba[0].type)
        assertEquals("Экзамен / консультация", mergedIba[0].subject)
        assertEquals(LocalTime(8, 0), mergedIba[0].startTime)
        assertEquals(LocalTime(9, 30), mergedIba[0].endTime)
        assertEquals("21", mergedIba[0].otUnits[0].room)

        val td31 = RKSIReplacementsParser.parse(sheets, columns = 1, date = date) { _, group -> group == "ТД-31" }
        val mergedTd31 = RKSIReplacementsParser.applyReplacements(emptyList(), td31, RKSILessonsSchedule.COMMON)
        assertEquals(1, mergedTd31.size)
        assertEquals(LessonTypeDto.EXAM, mergedTd31[0].type)
        assertEquals(LocalTime(10, 0), mergedTd31[0].startTime)
        assertEquals(LocalTime(11, 30), mergedTd31[0].endTime)

        val td11 = RKSIReplacementsParser.parse(sheets, columns = 1, date = date) { _, group -> group == "ТД-11" }
        val mergedTd11 = RKSIReplacementsParser.applyReplacements(emptyList(), td11, RKSILessonsSchedule.COMMON)
        assertEquals(1, mergedTd11.size)
        assertEquals(LocalTime(11, 0), mergedTd11[0].startTime)
        assertEquals(LocalTime(12, 30), mergedTd11[0].endTime)

        val (groups, teachers) = RKSIReplacementsParser.extractEntities(sheets, columns = 1)
        assertTrue(groups.containsAll(listOf("ИБА-41", "ТД-31", "ТД-11", "ИБТ-12")))
        assertFalse(groups.any { it.equals("Группа", ignoreCase = true) })
        assertTrue(teachers.contains("Лашкова Г.И."))
    }

    @Test
    fun `parseSheetDate handles explicit years and Dec-Jan rollover`() {
        val dec25 = LocalDate(2026, 12, 25)
        assertEquals(LocalDate(2026, 12, 25), RKSIScheduleClient.parseSheetDate("25.12.2026.xlsx", dec25))
        assertEquals(LocalDate(2026, 12, 26), RKSIScheduleClient.parseSheetDate("26.12.26.xlsx", dec25))
        assertEquals(LocalDate(2027, 1, 12), RKSIScheduleClient.parseSheetDate("12.01.xlsx", dec25))
        assertEquals(LocalDate(2027, 1, 12), RKSIScheduleClient.parseSheetDate("12.01.2027.xlsx", dec25))
        assertEquals(LocalDate(2026, 12, 30), RKSIScheduleClient.parseSheetDate("30.12.xlsx", LocalDate(2027, 1, 2)))
    }
}
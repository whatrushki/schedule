package app.what.schedule.rkk

import app.what.schedule.core.pdf.JvmPdfReader
import io.ktor.client.HttpClient
import kotlinx.datetime.LocalDate
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RKKParserTest {

    @Test
    fun formatsAndSortsGroupNamesCleanly() {
        assertEquals("Актёр 1 «А»", RKKScheduleClient.formatGroupLabel("1 Актер «А»"))
        assertEquals("ХТ 2 «А»", RKKScheduleClient.formatGroupLabel("2ХТ «А»"))
        assertEquals("ТТ 4", RKKScheduleClient.formatGroupLabel("4ТТ"))
        assertEquals("БИД 2", RKKScheduleClient.formatGroupLabel("2 БИД"))
        assertEquals("ИЭ 3", RKKScheduleClient.formatGroupLabel("3 ИЭ"))
    }

    @Test
    fun parsesCachedRkkPdfsIfPresent() {
        val dir = File(
            System.getProperty("user.home"),
            ".gemini/antigravity/brain/3fa16b36-401c-45c2-b34a-cc123128c734/scratch"
        )
        if (!dir.isDirectory) return
        val files = (1..10).map { File(dir, "rkk_$it.pdf") }.filter { it.isFile }
        if (files.isEmpty()) return

        val client = RKKScheduleClient(client = HttpClient(), pdfReader = JvmPdfReader())
        val docs = files.map { f -> RKKScheduleClient.PdfFileMeta(f.toURI().toString(), f.name) to f.readBytes() }
        val snap = client.parseDocumentsForTest(docs, today = LocalDate(2026, 12, 30))

        println("RKK TOTAL: ${snap.groups.size} groups, ${snap.teachers.size} teachers")
        snap.groups.forEach { g ->
            val days = snap.groupSchedules[g.id].orEmpty()
            println("  GROUP: [${g.course}] ${g.name} -> ${days.size} days, ${days.sumOf { it.lessons.size }} lessons")
        }
        println("RKK TEACHERS (${snap.teachers.size}): ${snap.teachers.take(30).map { it.name }}")
        val sample = snap.groups.firstOrNull()
        if (sample != null) {
            println("SAMPLE ${sample.name}:")
            snap.groupSchedules[sample.id].orEmpty().take(2).forEach { d ->
                println("  ${d.date}:")
                d.lessons.forEach { l ->
                    println("    #${l.number} ${l.startTime}-${l.endTime} ${l.subject} | ${l.otUnits.joinToString { "${it.teacher} (${it.room})" }}")
                }
            }
        }
        val xt1a = snap.groups.first { it.name == "ХТ 1 «А»" }
        val xt1aDays = snap.groupSchedules[xt1a.id].orEmpty()
        println("=== ХТ 1 «А» (Mon..Wed of 2026-12-28) ===")
        xt1aDays.filter { it.date in listOf(LocalDate(2026, 12, 28), LocalDate(2026, 12, 29), LocalDate(2026, 12, 30)) }.forEach { d ->
            println("  ${d.date}:")
            d.lessons.forEach { l ->
                val unitsStr = l.otUnits.joinToString(" || ") { u ->
                    "[${u.additional}] ${u.subject ?: l.subject} | ${u.teacher} | ${u.room}"
                }
                println("    #${l.number} ${l.startTime}-${l.endTime} ($unitsStr)")
            }
        }
        val mon = xt1aDays.first { it.date == LocalDate(2026, 12, 28) }
        val tue = xt1aDays.first { it.date == LocalDate(2026, 12, 29) }
        val wed = xt1aDays.first { it.date == LocalDate(2026, 12, 30) }
        // Mon 1-2 ОБЖ (08:00-09:30), 7-8 merged subgroups
        assertTrue(mon.lessons.any { it.startTime.toString() == "08:00" && it.endTime.toString() == "09:30" && it.subject == "ОБЖ" }, "Expected ОБЖ 08:00-09:30 on Mon: ${mon.lessons}")
        assertTrue(mon.lessons.any { it.startTime.toString() == "13:20" && it.otUnits.size == 2 }, "Expected merged 2-unit lesson at 13:20 on Mon: ${mon.lessons}")
        // Tue 3-4 Информатика + Композиция и постановка танца (09:40-11:10) merged!
        assertTrue(tue.lessons.any { it.startTime.toString() == "09:40" && it.endTime.toString() == "11:10" && it.otUnits.size == 2 && it.otUnits[1].subject == "Композиция и постановка танца" }, "Expected merged Tue 09:40-11:10 with full wrapped title: ${tue.lessons}")
        // Wed 5-6 Иностранный язык + Классический танец merged!
        assertTrue(wed.lessons.any { it.startTime.toString() == "11:20" && it.otUnits.size == 2 }, "Expected merged Wed 11:20 lesson: ${wed.lessons}")
        assertTrue(snap.groups.size >= 30, "Expected >=30 RKK groups, got ${snap.groups.size}: ${snap.groups.map { it.name }}")
        assertTrue(snap.teachers.size >= 20, "Expected >=20 RKK teachers, got ${snap.teachers.size}")
    }
}

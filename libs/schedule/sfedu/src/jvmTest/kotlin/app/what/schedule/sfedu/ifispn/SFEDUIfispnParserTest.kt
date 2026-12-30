package app.what.schedule.sfedu.ifispn

import app.what.schedule.core.pdf.JvmPdfReader
import io.ktor.client.HttpClient
import kotlinx.datetime.LocalDate
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class SFEDUIfispnParserTest {

    @Test
    fun parsesHelperFunctions() {
        assertTrue(SFEDUIfispnScheduleClient.extractCourse("1_курс_осень_2026.pdf") == 1)
        assertTrue(SFEDUIfispnScheduleClient.extractCourse("2_маг_осень_2026.pdf") == 2)
        assertTrue(SFEDUIfispnScheduleClient.extractCourse("асп_1__2026_осенний_семестр.pdf") == 1)
        assertTrue(SFEDUIfispnScheduleClient.looksLikeGroupHeader("1.3 ПОЛИТОЛОГИЯ 41.03.04"))
        assertTrue(SFEDUIfispnScheduleClient.looksLikeGroupHeader("2.1 Философия-47.03.01"))
        assertTrue(!SFEDUIfispnScheduleClient.looksLikeGroupHeader("ДИСЦИПЛИНА"))
        assertTrue(!SFEDUIfispnScheduleClient.looksLikeGroupHeader("Институт философии и социально-политических наук"))
    }

    @Test
    fun parsesCachedIfispnPdfsIfPresent() {
        val cacheDir = File(System.getenv("TEMP") ?: return, "ifispn_cache")
        if (!cacheDir.isDirectory) return
        val files = cacheDir.listFiles { f -> f.extension.equals("pdf", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?: return
        if (files.isEmpty()) return

        val reader = JvmPdfReader()
        val client = SFEDUIfispnScheduleClient(client = HttpClient(), pdfReader = reader, log = ::println)

        val docs = files.map { file ->
            val lower = file.name.lowercase()
            val meta = SFEDUIfispnScheduleClient.PdfFileMeta(
                url = "https://sfedu.ru/test/${file.name}",
                name = file.name,
                isSession = listOf("зима", "лето", "сесс", "экзам").any { lower.contains(it) },
                isMaster = lower.contains("маг"),
                isAsp = lower.contains("асп"),
                course = SFEDUIfispnScheduleClient.extractCourse(lower)
            )
            val bytes = file.readBytes()
            meta to bytes
        }

        val snap = client.parseDocumentsForTest(docs, today = LocalDate(2026, 12, 29))
        println("TOTAL: ${snap.groups.size} groups, ${snap.teachers.size} teachers")
        snap.groups.forEach { g ->
            val days = snap.groupSchedules[g.id].orEmpty()
            val sessionCount = days.sumOf { d -> d.lessons.count { it.otUnits.first().additional == "Сессия" } }
            val sessionDates = days.filter { d -> d.lessons.any { it.otUnits.first().additional == "Сессия" } }.map { it.date }
            println("  GROUP: [${g.course}] ${g.name} -> ${days.size} days, ${days.sumOf { it.lessons.size }} lessons, session=$sessionCount $sessionDates")
        }
        val sampleGroup = snap.groups.firstOrNull { it.name.contains("ПОЛИТОЛОГИЯ", ignoreCase = true) }
        if (sampleGroup != null) {
            val days = snap.groupSchedules[sampleGroup.id].orEmpty()
            println("SAMPLE ${sampleGroup.name}:")
            days.take(2).forEach { d ->
                println("  ${d.date}:")
                d.lessons.take(4).forEach { l ->
                    val u = l.otUnits.first()
                    println("    #${l.number} ${l.startTime}-${l.endTime} [${l.type}] ${l.subject} | ${u.teacher} | ${u.room}")
                }
            }
            val sessionDays = days.filter { d -> d.lessons.any { it.otUnits.first().additional == "Сессия" } }
            println("  SESSION DAYS: ${sessionDays.size}")
            sessionDays.forEach { d ->
                d.lessons.filter { it.otUnits.first().additional == "Сессия" }.forEach { l ->
                    println("    ${d.date} ${l.startTime}-${l.endTime} [${l.type}] ${l.subject} | ${l.otUnits.first().teacher} | ${l.otUnits.first().room}")
                }
            }
        }
        val rcsGroups = snap.groups.filter { it.name.contains("RCS", ignoreCase = true) }
        // Restore clean test without noisy per-page dumps
        assertTrue(snap.groups.first { it.name == "Политология 2.3 (гр. 1)" }.let { snap.groupSchedules[it.id].orEmpty().sumOf { d -> d.lessons.count { l -> l.otUnits.first().additional == "Сессия" } } } == 8)
        assertTrue(snap.groups.first { it.name == "Политология 2.3 (гр. 2)" }.let { snap.groupSchedules[it.id].orEmpty().sumOf { d -> d.lessons.count { l -> l.otUnits.first().additional == "Сессия" } } } == 8)
        assertTrue(snap.groups.first { it.name == "Религиоведение 2" }.let { snap.groupSchedules[it.id].orEmpty().sumOf { d -> d.lessons.count { l -> l.otUnits.first().additional == "Сессия" } } } == 4)
        assertTrue(snap.groups.first { it.name == "Теология 2" }.let { snap.groupSchedules[it.id].orEmpty().sumOf { d -> d.lessons.count { l -> l.otUnits.first().additional == "Сессия" } } } == 4)
        assertTrue(snap.groups.first { it.name == "Культурология М 2.2 (УСП)" }.let { snap.groupSchedules[it.id].orEmpty().sumOf { d -> d.lessons.count { l -> l.otUnits.first().additional == "Сессия" } } } == 6)
        assertTrue(snap.groups.first { it.name == "Культурология М 2.2 (RCS)" }.let { snap.groupSchedules[it.id].orEmpty().sumOf { d -> d.lessons.count { l -> l.otUnits.first().additional == "Сессия" } } } >= 4)
        val mergedMultiUnitCount = snap.groupSchedules.values.flatten().flatMap { it.lessons }.count { it.otUnits.size > 1 }
        println("IFISPN MERGED MULTI-UNIT LESSONS: $mergedMultiUnitCount")
        val orm26 = snap.groups.first { it.name == "ОРМ 2.6" }
        println("ORM 2.6 (${orm26.id}) on Tue 2026-12-29 & Mon 2026-12-28:")
        snap.groupSchedules[orm26.id].orEmpty().filter { it.date in listOf(LocalDate(2026, 12, 28), LocalDate(2026, 12, 29), LocalDate(2026, 12, 30), LocalDate(2026, 12, 31)) }.forEach { d ->
            println("  ${d.date}:")
            d.lessons.forEach { l ->
                println("    #${l.number} ${l.startTime}-${l.endTime} [${l.type}] ${l.subject} | ${l.otUnits.joinToString(" || ") { "${it.teacher} (${it.room}, ${it.additional})" }}")
            }
        }
        val aspGroups = snap.groups.filter { it.name.contains("Асп.", ignoreCase = true) }
        println("ASP GROUPS: ${aspGroups.map { it.name }}")
        val phil1 = snap.groups.firstOrNull { it.name == "Философия 1.1" }
        assertTrue(phil1 != null, "Expected 'Философия 1.1' in groups: ${snap.groups.map { it.name }}")
        val pol = snap.groups.first { it.name == "Политология 1.3" }
        val polExams = snap.groupSchedules[pol.id].orEmpty().flatMap { it.lessons }.filter { it.otUnits.first().additional == "Сессия" }
        val dirtyTeachers = snap.teachers.filter { t ->
            val low = t.name.lowercase()
            t.name.contains('/') || t.name.contains("..") || t.name.contains(',') || low.contains("онлайн") || low.contains("очно")
        }
        println("TEACHERS (${snap.teachers.size}), DIRTY (${dirtyTeachers.size}): ${dirtyTeachers.map { it.name }}")
        assertTrue(dirtyTeachers.isEmpty(), "Found dirty teachers: ${dirtyTeachers.map { it.name }}")
        assertTrue(snap.groups.none { Regex("""\b[1-4]к\b""").containsMatchIn(it.name) || it.name.contains("курс") }, "Found redundant prefix/suffix in groups: ${snap.groups.map { it.name }}")
        assertTrue(snap.groups.map { it.name }.distinct().size == snap.groups.size, "Duplicate group labels found!")
        assertTrue(polExams.size in 2..6, "Expected 2..6 session entries for Политология 1.3, got ${polExams.size}: ${polExams.map { it.subject }}")
        assertTrue(rcsGroups.size == 2, "Expected 2 RCS master groups (1st & 2nd year), got ${rcsGroups.size}: ${rcsGroups.map { it.name }}")
        assertTrue(aspGroups.size == 3, "Expected 3 asp groups, got ${aspGroups.size}")
        assertTrue(snap.groups.size >= 40, "Expected >=40 groups, got ${snap.groups.size}")
        assertTrue(snap.teachers.size >= 80, "Expected >=80 teachers, got ${snap.teachers.size}")
    }
}

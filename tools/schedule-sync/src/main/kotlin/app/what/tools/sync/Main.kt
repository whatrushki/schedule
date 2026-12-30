package app.what.tools.sync

import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.GroupDto
import app.what.schedule.core.models.LessonDto
import app.what.schedule.core.models.LessonStateDto
import app.what.schedule.core.models.LessonsScheduleTypeDto
import app.what.schedule.core.models.TeacherDto
import app.what.schedule.dgtu.DGTUScheduleClient
import app.what.schedule.iubip.IUBIPScheduleClient
import app.what.schedule.rinh.RINHScheduleClient
import app.what.schedule.rkk.RKKScheduleClient
import app.what.schedule.rksi.RKSILessonsSchedule
import app.what.schedule.rksi.RKSIScheduleClient
import app.what.schedule.rksi.parser.JvmXlsxReader
import app.what.schedule.rgups.RGUPSScheduleClient
import app.what.schedule.rgups_tuapse.RGUPSTuapseScheduleClient
import app.what.schedule.sfedu.SFEDUScheduleClient
import app.what.schedule.sfedu.ifispn.SFEDUIfispnScheduleClient
import app.what.schedule.core.pdf.JvmPdfReader
import app.what.schedule.tvgu.TvGUScheduleClient
import com.fleeksoft.ksoup.Ksoup
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Collections

@Serializable
data class InstitutionMeta(
    val lastSync: String,
    val institution: String,
    val status: String = "SUCCESS",
    val errorMessage: String? = null,
    val groupCount: Int,
    val teacherCount: Int
)

val json = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun writeFailureMetaPreservingExisting(dir: File, institution: String, error: Throwable) {
    val metaFile = File(dir, "meta.json")
    val existingMeta = if (metaFile.exists()) {
        runCatching { json.decodeFromString<InstitutionMeta>(metaFile.readText()) }.getOrNull()
    } else null

    if (existingMeta == null || existingMeta.groupCount == 0) {
        val errorMeta = InstitutionMeta(
            lastSync = Clock.System.now().toString(),
            institution = institution,
            status = "FAILED",
            errorMessage = error.message ?: "Unknown error",
            groupCount = 0,
            teacherCount = 0
        )
        metaFile.writeText(json.encodeToString(errorMeta))
    } else {
        println("  [$institution] Retaining existing valid metadata with ${existingMeta.groupCount} groups instead of overwriting with FAILED.")
    }
}

class ConsecutiveFailureBreaker(
    private val institution: String,
    private val maxConsecutiveFailures: Int
) {
    private val consecutiveFailures = AtomicInteger(0)
    private val totalSuccesses = AtomicInteger(0)

    fun recordSuccess() {
        consecutiveFailures.set(0)
        totalSuccesses.incrementAndGet()
    }

    fun recordFailure(error: Throwable, contextLabel: String? = null) {
        if (error is CancellationException) throw error
        val streak = consecutiveFailures.incrementAndGet()
        if (contextLabel != null && streak <= 10) {
            println("  [$institution] Failed $contextLabel: ${error.message}")
        }
        if (streak >= maxConsecutiveFailures) {
            throw IllegalStateException(
                "Aborted $institution after $streak consecutive failures (${totalSuccesses.get()} succeeded): ${error.message}",
                error
            )
        }
    }
}

suspend fun runInstitutionSync(
    dir: File,
    institution: String,
    timeoutMs: Long,
    failOnError: Boolean,
    block: suspend () -> Unit
) {
    try {
        withTimeout(timeoutMs) {
            block()
        }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        val timeoutError = IllegalStateException("$institution sync timed out after ${timeoutMs / 60_000} min", e)
        println("  [$institution] Error syncing: ${timeoutError.message}")
        writeFailureMetaPreservingExisting(dir, institution, timeoutError)
        if (failOnError) throw timeoutError
    } catch (e: Throwable) {
        println("  [$institution] Error syncing: ${e.message}")
        e.printStackTrace()
        writeFailureMetaPreservingExisting(dir, institution, e)
        if (failOnError) throw e
    }
}

fun main(args: Array<String>) = runBlocking(Dispatchers.IO) {
    val targetIndex = args.indexOf("--target")
    val target = if (targetIndex in 0 until args.size - 1) args[targetIndex + 1] else "all"
    val outIndex = args.indexOf("--out")
    val outPath = if (outIndex in 0 until args.size - 1) args[outIndex + 1] else ".github/schedule"
    val outDir = File(outPath)
    outDir.mkdirs()

    val filterIndex = args.indexOf("--filter").takeIf { it != -1 } ?: args.indexOf("--group")
    val filter = if (filterIndex in 0 until args.size - 1) args[filterIndex + 1] else null

    val failOnError = args.contains("--fail-on-error")
    val checkNewsOnly = args.contains("--check-news")

    println("=== Starting Schedule Sync ===")
    println("Target: $target")
    println("Filter: ${filter ?: "none"}")
    println("Check news only: $checkNewsOnly")
    println("Output: ${outDir.absolutePath}")
    println("Fail on error: $failOnError")

    val client = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = 25_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 25_000
        }
        defaultRequest {
            header(HttpHeaders.UserAgent, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
            header(HttpHeaders.Accept, "*/*; application/json")
            header(HttpHeaders.AcceptLanguage, "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
        }
        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
                isLenient = true
                explicitNulls = false
                coerceInputValues = true
            })
        }
        engine {
            endpoint {
                pipelineMaxSize = 1
                keepAliveTime = 15_000L
            }
            https {
                trustManager = object : javax.net.ssl.X509TrustManager {
                    override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
                    override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
                    override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
                }
            }
        }
    }

    try {
        if (checkNewsOnly) {
            checkNewsHealth(client, target, failOnError)
        } else {
            when (target.lowercase()) {
                "rksi" -> syncRksi(client, outDir, failOnError)
                "dgtu" -> syncDgtu(client, outDir, failOnError)
                "iubip" -> syncIubip(client, outDir, failOnError)
                "rinh" -> syncRinh(client, outDir, failOnError)
                "rkk" -> syncRkk(client, outDir, failOnError)
                "sfedu" -> syncSfedu(client, outDir, failOnError)
                "sfedu_ifispn" -> syncSfeduIfispn(client, outDir, failOnError)
                "rgups" -> syncRgups(client, outDir, failOnError)
                "rgups_tuapse" -> syncRgupsTuapse(client, outDir, failOnError)
                "tvgu" -> syncTvgu(client, outDir, failOnError, filter)
                "others" -> syncOthers(client, outDir, failOnError)
                "all" -> {
                    syncRksi(client, outDir, failOnError)
                    syncOthers(client, outDir, failOnError)
                }
                else -> {
                    println("Unknown target: $target. Use 'rksi', 'dgtu', 'iubip', 'rinh', 'rkk', 'sfedu', 'sfedu_ifispn', 'rgups', 'rgups_tuapse', 'tvgu', 'others', or 'all'.")
                }
            }
        }
    } finally {
        client.close()
        println("=== Schedule Sync Finished ===")
    }
}

private fun normalizeName(name: String): String = name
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

fun sanitizeFileName(name: String): String = name
    .replace(Regex("""[\\/:*?"<>|\r\n\t]"""), "_")
    .trim()
    .trimEnd('.')
    .ifEmpty { "unknown" }

suspend fun syncRksi(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing RKSI ---")
    val dir = File(rootDir, "rksi").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "rksi", timeoutMs = 10 * 60_000L, failOnError = failOnError) {
        val xlsxReader = JvmXlsxReader()
        val rksiClient = RKSIScheduleClient(
            client = client,
            xlsxReader = xlsxReader,
            log = { println("  [RKSI] $it") }
        )

        val nowStr = Clock.System.now().toString()
        println("  Fetching RKSI groups & teachers...")
        val groups = rksiClient.getGroups()
        val teachers = rksiClient.getTeachers()
        println("  Found ${groups.size} groups and ${teachers.size} teachers")
        if (groups.isEmpty()) {
            error("RKSI returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))
        File(dir, "teachers.json").writeText(json.encodeToString(teachers))

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        var teacherCount = 0
        val semaphore = Semaphore(6)
        val breaker = ConsecutiveFailureBreaker("RKSI", maxConsecutiveFailures = 20)

        println("  Fetching RKSI group schedules with replacements...")
        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(20)
                            val schedule = rksiClient.getGroupSchedule(group.name, showReplacements = true)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name} (${group.id})")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "RKSI")

        println("  Fetching RKSI teacher schedules with replacements...")
        coroutineScope {
            teachers.map { teacher ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(20)
                            val schedule = rksiClient.getTeacherSchedule(teacher.id, showReplacements = true)
                            if (schedule.isNotEmpty()) {
                                val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
                                File(teachersDir, "$safeId.json").writeText(json.encodeToString(schedule))
                                synchronized(teachersDir) { teacherCount++ }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "teacher ${teacher.name} (${teacher.id})")
                        }
                    }
                }
            }.awaitAll()
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "rksi",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [RKSI] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncOthers(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    syncDgtu(client, rootDir, failOnError)
    syncIubip(client, rootDir, failOnError)
    syncRinh(client, rootDir, failOnError)
    syncRkk(client, rootDir, failOnError)
    syncSfedu(client, rootDir, failOnError)
    syncSfeduIfispn(client, rootDir, failOnError)
    syncRgups(client, rootDir, failOnError)
    syncRgupsTuapse(client, rootDir, failOnError)
    syncTvgu(client, rootDir, failOnError)
}

suspend fun syncDgtu(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing DGTU ---")
    val dir = File(rootDir, "dgtu").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "dgtu", timeoutMs = 42 * 60_000L, failOnError = failOnError) {
        val dgtuClient = DGTUScheduleClient(client, log = { println("  [DGTU] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching DGTU groups & teachers...")
        val groups = dgtuClient.getGroups()
        val teachers = dgtuClient.getTeachers()
        println("  Found ${groups.size} groups and ${teachers.size} teachers")
        if (groups.isEmpty()) {
            error("DGTU returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))
        File(dir, "teachers.json").writeText(json.encodeToString(teachers))

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        var teacherCount = 0
        val semaphore = Semaphore(6)
        val breaker = ConsecutiveFailureBreaker("DGTU", maxConsecutiveFailures = 40)

        println("  Fetching DGTU group schedules...")
        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(20)
                            val schedule = dgtuClient.getGroupSchedule(group.name)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name} (${group.id})")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "DGTU")

        println("  Fetching DGTU teacher schedules...")
        coroutineScope {
            teachers.map { teacher ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(20)
                            val schedule = dgtuClient.getTeacherSchedule(teacher.id)
                            if (schedule.isNotEmpty()) {
                                val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
                                File(teachersDir, "$safeId.json").writeText(json.encodeToString(schedule))
                                synchronized(teachersDir) { teacherCount++ }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "teacher ${teacher.name} (${teacher.id})")
                        }
                    }
                }
            }.awaitAll()
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "dgtu",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [DGTU] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncIubip(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing IUBIP ---")
    val dir = File(rootDir, "iubip").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "iubip", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val iubipClient = IUBIPScheduleClient(client, log = { println("  [IUBIP] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching IUBIP groups & teachers...")
        val groups = iubipClient.getGroups()
        val teachers = iubipClient.getTeachers()
        println("  Found ${groups.size} groups and ${teachers.size} teachers")
        if (groups.isEmpty()) {
            error("IUBIP returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))
        File(dir, "teachers.json").writeText(json.encodeToString(teachers))

        val schedules = mutableMapOf<String, List<DayScheduleDto>>()
        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        val semaphore = Semaphore(5)
        val breaker = ConsecutiveFailureBreaker("IUBIP", maxConsecutiveFailures = 15)

        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = iubipClient.getGroupSchedule(group.name)
                            if (schedule.isNotEmpty()) {
                                synchronized(schedules) {
                                    schedules[group.name] = schedule
                                }
                                fetchedGroups.add(group to schedule)
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name}")
                        }
                    }
                }
            }.awaitAll()
        }
        writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "IUBIP")

        // Extract teacher schedules from all parsed group schedules in memory
        var teacherCount = 0
        teachers.forEach { teacher ->
            val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
            val allDays = mutableMapOf<LocalDate, MutableList<LessonDto>>()
            schedules.values.forEach { days ->
                days.forEach { day ->
                    val teacherLessons = day.lessons.filter { lesson ->
                        lesson.otUnits.any { it.teacher.equals(teacher.name, ignoreCase = true) }
                    }
                    if (teacherLessons.isNotEmpty()) {
                        allDays.getOrPut(day.date) { mutableListOf() }.addAll(teacherLessons)
                    }
                }
            }
            val teacherSchedule = allDays.map { (date, lessons) ->
                DayScheduleDto(
                    date = date,
                    scheduleType = LessonsScheduleTypeDto.COMMON,
                    lessons = lessons.distinctBy { it.startTime to it.subject }
                        .sortedWith(compareBy({ it.startTime }, { it.number }))
                )
            }.sortedBy { it.date }

            if (teacherSchedule.isNotEmpty()) {
                File(teachersDir, "$safeId.json").writeText(json.encodeToString(teacherSchedule))
                teacherCount++
            }
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "iubip",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [IUBIP] Sync complete! Saved ${schedules.size} group and $teacherCount teacher schedules.")
    }
}

suspend fun syncRinh(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing RINH ---")
    val dir = File(rootDir, "rinh").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "rinh", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val rinhClient = RINHScheduleClient(client, log = { println("  [RINH] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching RINH groups & teachers...")
        val groups = rinhClient.getGroups()
        val teachers = rinhClient.getTeachers()
        println("  Found ${groups.size} groups and ${teachers.size} teachers")
        if (groups.isEmpty()) {
            error("RINH returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))
        File(dir, "teachers.json").writeText(json.encodeToString(teachers))

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        var teacherCount = 0
        val semaphore = Semaphore(5)
        val breaker = ConsecutiveFailureBreaker("RINH", maxConsecutiveFailures = 15)

        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = rinhClient.getGroupSchedule(group.name)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name}")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "RINH")

        println("  Fetching RINH teacher schedules...")
        coroutineScope {
            teachers.map { teacher ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = rinhClient.getTeacherSchedule(teacher.name)
                            if (schedule.isNotEmpty()) {
                                val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
                                File(teachersDir, "$safeId.json").writeText(json.encodeToString(schedule))
                                synchronized(teachersDir) { teacherCount++ }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "teacher ${teacher.name}")
                        }
                    }
                }
            }.awaitAll()
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "rinh",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [RINH] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncSfedu(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing SFEDU ---")
    val dir = File(rootDir, "sfedu").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "sfedu", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val sfeduClient = SFEDUScheduleClient(client, log = { println("  [SFEDU] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching SFEDU groups & teachers...")
        val groups = sfeduClient.getGroups()
        val teachers = sfeduClient.getTeachers()
        println("  Found ${groups.size} groups and ${teachers.size} teachers")
        if (groups.isEmpty()) {
            error("SFEDU returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))
        File(dir, "teachers.json").writeText(json.encodeToString(teachers))

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        var teacherCount = 0
        val semaphore = Semaphore(5)
        val breaker = ConsecutiveFailureBreaker("SFEDU", maxConsecutiveFailures = 15)

        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = sfeduClient.getGroupSchedule(group.id)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name} (${group.id})")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "SFEDU")

        println("  Fetching SFEDU teacher schedules...")
        coroutineScope {
            teachers.map { teacher ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = sfeduClient.getTeacherSchedule(teacher.id)
                            if (schedule.isNotEmpty()) {
                                val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
                                File(teachersDir, "$safeId.json").writeText(json.encodeToString(schedule))
                                synchronized(teachersDir) { teacherCount++ }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "teacher ${teacher.name} (${teacher.id})")
                        }
                    }
                }
            }.awaitAll()
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "sfedu",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [SFEDU] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncRkk(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing RKK ---")
    val dir = File(rootDir, "rkk").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "rkk", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val rkkClient = RKKScheduleClient(
            client = client,
            pdfReader = JvmPdfReader(),
            log = { println("  [RKK] $it") }
        )
        val nowStr = Clock.System.now().toString()
        val snapshot = rkkClient.loadSnapshot(forceRefresh = true)
        println("  Found ${snapshot.groups.size} groups and ${snapshot.teachers.size} teachers")
        if (snapshot.groups.isEmpty()) {
            error("RKK returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(snapshot.groups))
        File(dir, "teachers.json").writeText(json.encodeToString(snapshot.teachers))

        val fetchedGroups = snapshot.groups.mapNotNull { group ->
            val sched = snapshot.groupSchedules[group.id] ?: return@mapNotNull null
            group to sched
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "RKK")

        var teacherCount = 0
        snapshot.teachers.forEach { teacher ->
            val sched = snapshot.teacherSchedules[teacher.id] ?: return@forEach
            val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
            File(teachersDir, "$safeId.json").writeText(json.encodeToString(sched))
            teacherCount++
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "rkk",
            status = "SUCCESS",
            groupCount = snapshot.groups.size,
            teacherCount = snapshot.teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [RKK] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncSfeduIfispn(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing SFEDU IFiSPN ---")
    val dir = File(rootDir, "sfedu_ifispn").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "sfedu_ifispn", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val ifispnClient = SFEDUIfispnScheduleClient(
            client = client,
            pdfReader = JvmPdfReader(),
            log = { println("  [SFEDU-IFiSPN] $it") }
        )
        val nowStr = Clock.System.now().toString()
        val snapshot = ifispnClient.loadSnapshot(forceRefresh = true)
        println("  Found ${snapshot.groups.size} groups and ${snapshot.teachers.size} teachers")
        if (snapshot.groups.isEmpty()) {
            error("SFEDU IFiSPN returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(snapshot.groups))
        File(dir, "teachers.json").writeText(json.encodeToString(snapshot.teachers))

        val fetchedGroups = snapshot.groups.mapNotNull { group ->
            val sched = snapshot.groupSchedules[group.id] ?: return@mapNotNull null
            group to sched
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "SFEDU-IFiSPN")

        var teacherCount = 0
        snapshot.teachers.forEach { teacher ->
            val sched = snapshot.teacherSchedules[teacher.id] ?: return@forEach
            val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
            File(teachersDir, "$safeId.json").writeText(json.encodeToString(sched))
            teacherCount++
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "sfedu_ifispn",
            status = "SUCCESS",
            groupCount = snapshot.groups.size,
            teacherCount = snapshot.teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [SFEDU-IFiSPN] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncRgups(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing RGUPS ---")
    val dir = File(rootDir, "rgups").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "rgups", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val rgupsClient = RGUPSScheduleClient(client, log = { println("  [RGUPS] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching RGUPS groups...")
        val groups = rgupsClient.getGroups()
        println("  Found ${groups.size} groups")
        if (groups.isEmpty()) {
            error("RGUPS returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        val teacherSchedules = mutableMapOf<String, MutableMap<LocalDate, MutableList<LessonDto>>>()
        val semaphore = Semaphore(5)
        val breaker = ConsecutiveFailureBreaker("RGUPS", maxConsecutiveFailures = 15)

        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = rgupsClient.getGroupSchedule(group.id)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)

                                synchronized(teacherSchedules) {
                                    schedule.forEach { daySchedule ->
                                        daySchedule.lessons.forEach { lesson ->
                                            lesson.otUnits.forEach { unit ->
                                                val teachers = unit.teacher.split(Regex("""[,;\n/]"""))
                                                    .map { it.replace(Regex("""\[.*?\]"""), "").replace(Regex("""\s+"""), " ").trim() }
                                                    .filter { it.isNotBlank() && it != "—" && it != "-" && it != "_" }

                                                val safeGroup = if (group.name.isBlank() || group.name == "_") "-" else group.name
                                                val safeRoom = if (unit.room.isBlank() || unit.room == "_") "-" else unit.room

                                                for (cleanTeacher in teachers) {
                                                    val teacherDays = teacherSchedules.getOrPut(cleanTeacher) { mutableMapOf() }
                                                    val dayLessons = teacherDays.getOrPut(daySchedule.date) { mutableListOf() }
                                                    dayLessons.add(
                                                        lesson.copy(
                                                            otUnits = listOf(unit.copy(teacher = cleanTeacher, group = safeGroup, room = safeRoom))
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name} (${group.id})")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "RGUPS")

        println("  [RGUPS] Aggregated ${teacherSchedules.size} teachers from all group schedules")
        val teachersList = teacherSchedules.keys.sorted().map { TeacherDto(id = sanitizeFileName(it), name = it) }
        File(dir, "teachers.json").writeText(json.encodeToString(teachersList))

        var teacherCount = 0
        teacherSchedules.forEach { (teacherName, daysMap) ->
            val teacherDays = daysMap.map { (date, lessons) ->
                val merged = lessons
                    .groupBy { Triple(it.number, it.startTime, it.subject) }
                    .map { (_, groupLessons) ->
                        val first = groupLessons.first()
                        val state = when {
                            groupLessons.any { it.state == LessonStateDto.CHANGED } -> LessonStateDto.CHANGED
                            groupLessons.all { it.state == LessonStateDto.REMOVED } -> LessonStateDto.REMOVED
                            else -> first.state
                        }
                        first.copy(
                            state = state,
                            otUnits = groupLessons.flatMap { it.otUnits }.distinctBy { it.group }
                        )
                    }
                    .sortedWith(compareBy({ it.startTime }, { it.number }))
                DayScheduleDto(
                    date = date,
                    scheduleType = LessonsScheduleTypeDto.COMMON,
                    lessons = merged
                )
            }.sortedBy { it.date }

            val safeTeacherId = sanitizeFileName(teacherName)
            File(teachersDir, "$safeTeacherId.json").writeText(json.encodeToString(teacherDays))
            teacherCount++
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "rgups",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachersList.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [RGUPS] Sync complete! Saved $groupCount group schedules and $teacherCount teacher schedules.")
    }
}

suspend fun syncRgupsTuapse(client: HttpClient, rootDir: File, failOnError: Boolean = false) {
    println("\n--- Syncing RGUPS Tuapse ---")
    val dir = File(rootDir, "rgups_tuapse").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "rgups_tuapse", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val tuapseClient = RGUPSTuapseScheduleClient(client, log = { println("  [Tuapse] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching RGUPS Tuapse groups & teachers...")
        val groups = tuapseClient.getGroups()
        val teachers = tuapseClient.getTeachers()
        println("  Found ${groups.size} groups and ${teachers.size} teachers")
        if (groups.isEmpty()) {
            error("RGUPS Tuapse returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))
        File(dir, "teachers.json").writeText(json.encodeToString(teachers))

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        var teacherCount = 0
        val semaphore = Semaphore(10)
        val breaker = ConsecutiveFailureBreaker("Tuapse", maxConsecutiveFailures = 15)

        coroutineScope {
            groups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            val schedule = tuapseClient.getGroupSchedule(group.id)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name}")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "Tuapse")

        coroutineScope {
            teachers.map { teacher ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            val schedule = tuapseClient.getTeacherSchedule(teacher.id)
                            if (schedule.isNotEmpty()) {
                                val safeId = sanitizeFileName(teacher.id.ifEmpty { teacher.name })
                                File(teachersDir, "$safeId.json").writeText(json.encodeToString(schedule))
                                synchronized(teachersDir) { teacherCount++ }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "teacher ${teacher.name}")
                        }
                    }
                }
            }.awaitAll()
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "rgups_tuapse",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachers.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [Tuapse] Sync complete! Saved $groupCount group and $teacherCount teacher schedules.")
    }
}

suspend fun syncTvgu(client: HttpClient, rootDir: File, failOnError: Boolean = false, filter: String? = null) {
    println("\n--- Syncing TvGU ---")
    val dir = File(rootDir, "tvgu").apply { mkdirs() }
    val groupsDir = File(dir, "groups").apply { mkdirs() }
    val teachersDir = File(dir, "teachers").apply { mkdirs() }

    runInstitutionSync(dir, "tvgu", timeoutMs = 15 * 60_000L, failOnError = failOnError) {
        val tvguClient = TvGUScheduleClient(client, log = { println("  [TvGU] $it") })
        val nowStr = Clock.System.now().toString()

        println("  Fetching TvGU groups...")
        val groups = tvguClient.getGroups()
        println("  Found ${groups.size} groups")
        if (groups.isEmpty()) {
            error("TvGU returned 0 groups")
        }

        File(dir, "groups.json").writeText(json.encodeToString(groups))

        val targetGroups = if (!filter.isNullOrBlank()) {
            val cleanFilter = filter.trim().lowercase()
            groups.filter { it.name.lowercase().contains(cleanFilter) || it.id.lowercase().contains(cleanFilter) }
        } else {
            groups
        }

        val fetchedGroups = Collections.synchronizedList(mutableListOf<Pair<GroupDto, List<DayScheduleDto>>>())
        val teacherSchedules = mutableMapOf<String, MutableMap<LocalDate, MutableList<LessonDto>>>()
        val semaphore = Semaphore(6)
        val breaker = ConsecutiveFailureBreaker("TvGU", maxConsecutiveFailures = 15)

        println("  Fetching TvGU schedules for ${targetGroups.size} groups (filter: ${filter ?: "all"})...")
        coroutineScope {
            targetGroups.map { group ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            delay(30)
                            val schedule = tvguClient.getGroupSchedule(group.name)
                            if (schedule.isNotEmpty()) {
                                fetchedGroups.add(group to schedule)

                                synchronized(teacherSchedules) {
                                    schedule.forEach { daySchedule ->
                                        daySchedule.lessons.forEach { lesson ->
                                            lesson.otUnits.forEach { unit ->
                                                val cleanTeacher = unit.teacher.trim()
                                                if (cleanTeacher.isNotBlank() && cleanTeacher != "—" && cleanTeacher != "-" && cleanTeacher != "_") {
                                                    val safeGroup = if (group.name.isBlank() || group.name == "_") "-" else group.name
                                                    val safeRoom = if (unit.room.isBlank() || unit.room == "_") "-" else unit.room
                                                    val teacherDays = teacherSchedules.getOrPut(cleanTeacher) { mutableMapOf() }
                                                    val dayLessons = teacherDays.getOrPut(daySchedule.date) { mutableListOf() }
                                                    dayLessons.add(
                                                        lesson.copy(
                                                            otUnits = listOf(unit.copy(teacher = cleanTeacher, group = safeGroup, room = safeRoom))
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            breaker.recordSuccess()
                        }.onFailure {
                            breaker.recordFailure(it, "group ${group.name}")
                        }
                    }
                }
            }.awaitAll()
        }
        val groupCount = writeEnrichedGroupSchedules(groupsDir, fetchedGroups, "TvGU")

        println("  [TvGU] Aggregated ${teacherSchedules.size} teachers from group schedules")
        val teachersList = teacherSchedules.keys.sorted().map { TeacherDto(id = sanitizeFileName(it), name = it) }
        File(dir, "teachers.json").writeText(json.encodeToString(teachersList))

        var teacherCount = 0
        teacherSchedules.forEach { (teacherName, daysMap) ->
            val teacherDays = daysMap.map { (date, lessons) ->
                val merged = lessons
                    .groupBy { it.number to it.startTime }
                    .map { (_, groupLessons) ->
                        val first = groupLessons.first()
                        val state = when {
                            groupLessons.any { it.state == LessonStateDto.CHANGED } -> LessonStateDto.CHANGED
                            groupLessons.all { it.state == LessonStateDto.REMOVED } -> LessonStateDto.REMOVED
                            else -> first.state
                        }
                        val combinedUnits = groupLessons.flatMap { l ->
                            l.otUnits.map { u ->
                                if (u.subject.isNullOrBlank()) u.copy(subject = l.subject) else u
                            }
                        }.distinctBy { it.group to it.room to it.teacher to it.subject }

                        first.copy(
                            state = state,
                            otUnits = combinedUnits
                        )
                    }
                    .sortedWith(compareBy({ it.startTime }, { it.number }))
                DayScheduleDto(
                    date = date,
                    scheduleType = LessonsScheduleTypeDto.COMMON,
                    lessons = merged
                )
            }.sortedBy { it.date }

            val safeTeacherId = sanitizeFileName(teacherName)
            File(teachersDir, "$safeTeacherId.json").writeText(json.encodeToString(teacherDays))
            teacherCount++
        }

        val meta = InstitutionMeta(
            lastSync = nowStr,
            institution = "tvgu",
            status = "SUCCESS",
            groupCount = groups.size,
            teacherCount = teachersList.size
        )
        File(dir, "meta.json").writeText(json.encodeToString(meta))
        println("  [TvGU] Sync complete! Saved $groupCount group schedules and $teacherCount teacher schedules.")
    }
}


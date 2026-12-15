package app.what.data.remote

import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.schedule.core.clients.ScheduleClient
import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.GroupDto
import app.what.schedule.core.models.TeacherDto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class CloudInstitutionMeta(
    val lastSync: String? = null,
    val institution: String? = null,
    val status: String = "SUCCESS",
    val errorMessage: String? = null,
    val groupCount: Int = 0,
    val teacherCount: Int = 0
) {
    /**
     * Проверяет валидность и актуальность синхронизации.
     * Если статус FAILED или данных нет — синхронизация считается нездоровой.
     */
    fun isHealthy(maxAgeHours: Long = 24): Boolean {
        if (status.equals("FAILED", ignoreCase = true)) return false
        if (groupCount == 0) return false
        if (lastSync.isNullOrBlank()) return false

        return try {
            val now = kotlinx.datetime.Clock.System.now()
            val syncInstant = try {
                kotlinx.datetime.Instant.parse(lastSync)
            } catch (_: Exception) {
                val ldt = kotlinx.datetime.LocalDateTime.parse(lastSync)
                with(kotlinx.datetime.TimeZone) {
                    ldt.toInstant(kotlinx.datetime.TimeZone.UTC)
                }
            }
            val diff = now - syncInstant
            diff.inWholeHours < maxAgeHours
        } catch (_: Exception) {
            false
        }
    }
}

class CloudScheduleClient(
    val institutionId: String,
    private val httpClient: HttpClient,
    private val customBaseUrls: List<String> = emptyList(),
    private val includeDefaultMirrors: Boolean = true
) : ScheduleClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val tag = buildTag(LogScope.NETWORK, LogCat.NET)

    private var cachedGroups: List<GroupDto>? = null
    private var cachedTeachers: List<TeacherDto>? = null
    private var cachedMeta: CloudInstitutionMeta? = null
    private var groupsNotFound = false
    private var teachersNotFound = false

    private val metaMutex = Mutex()
    private val groupsMutex = Mutex()
    private val teachersMutex = Mutex()

    fun clearCache() {
        cachedMeta = null
        cachedGroups = null
        cachedTeachers = null
        groupsNotFound = false
        teachersNotFound = false
    }

    /**
     * Возвращает кэшированный статус синхронизации без сетевых запросов,
     * либо null, если meta.json ещё не загружался.
     */
    fun peekCachedHealth(): Boolean? {
        val meta = cachedMeta ?: return null
        val maxAge = if (institutionId.equals("rksi", ignoreCase = true)) 16L else 30L
        return meta.isHealthy(maxAge)
    }

    private fun getBaseUrls(): List<String> = buildList {
        addAll(customBaseUrls)
        if (includeDefaultMirrors) {
            // Первостепенный источник — актуальные файлы напрямую из GitHub
            add("https://raw.githubusercontent.com/whatrushki/schedule/gh-pages/schedule/$institutionId")
            // Резервный источник — CDN jsDelivr на случай проблем с доступом к raw.githubusercontent.com
            add("https://cdn.jsdelivr.net/gh/whatrushki/schedule@gh-pages/schedule/$institutionId")
        }
    }

    private sealed class FetchResult {
        data class Success(val text: String) : FetchResult()
        object NotFound : FetchResult()
        data class Error(val cause: Exception?) : FetchResult()
    }

    private suspend fun fetchWithStatus(relativePath: String): FetchResult {
        val urls = getBaseUrls().map { "$it/$relativePath" }
        var is404 = false
        var lastException: Exception? = null

        for (url in urls) {
            try {
                Auditor.debug(tag, "[CloudScheduleClient] Fetching: $url")
                val response = httpClient.get(url) {
                    if (httpClient.pluginOrNull(HttpTimeout) != null) {
                        timeout {
                            connectTimeoutMillis = 3_500L
                            socketTimeoutMillis = 5_500L
                            requestTimeoutMillis = 7_000L
                        }
                    }
                }
                if (response.status.isSuccess()) {
                    val text = response.bodyAsText()
                    if (text.isNotBlank()) {
                        return FetchResult.Success(text)
                    }
                } else {
                    Auditor.warn(tag, "[CloudScheduleClient] HTTP ${response.status.value} for: $url")
                    if (response.status.value == 404) {
                        is404 = true
                        if (url.contains("raw.githubusercontent.com")) {
                            // Файла нет в ветке gh-pages. Зеркало jsDelivr опрашивать бессмысленно —
                            // оно вернет тот же 404, но может зависать на 10-12 секунд.
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Auditor.warn(tag, "[CloudScheduleClient] Failed to fetch $url: ${e.message}")
                lastException = e
            }
        }
        return if (is404) FetchResult.NotFound else FetchResult.Error(lastException)
    }

    private suspend fun fetchJson(relativePath: String): String? {
        return when (val res = fetchWithStatus(relativePath)) {
            is FetchResult.Success -> res.text
            else -> null
        }
    }

    suspend fun isSyncHealthy(): Boolean {
        val meta = getMeta() ?: return false
        // Для РКСИ замен больше, проверяем за последние 16 часов (учитывая ночной перерыв с 19 до 07 МСК)
        // Для остальных вузов синхронизация идет 1-2 раза в сутки, даем окно в 30 часов
        val maxAge = if (institutionId.equals("rksi", ignoreCase = true)) 16L else 30L
        return meta.isHealthy(maxAge)
    }

    /**
     * Проверяет здоровье облачной синхронизации, различая:
     * - true: meta.json загружен и актуален
     * - false: meta.json загружен и устарел / FAILED
     * - null: meta.json недоступен (ошибка сети/404)
     */
    suspend fun checkSyncHealth(): Boolean? {
        val meta = getMeta() ?: return null
        val maxAge = if (institutionId.equals("rksi", ignoreCase = true)) 16L else 30L
        return meta.isHealthy(maxAge)
    }

    suspend fun getMeta(): CloudInstitutionMeta? {
        cachedMeta?.let { return it }
        return metaMutex.withLock {
            cachedMeta?.let { return@withLock it }
            val text = fetchJson("meta.json") ?: return@withLock null
            try {
                val meta = json.decodeFromString<CloudInstitutionMeta>(text)
                cachedMeta = meta
                meta
            } catch (e: Exception) {
                Auditor.err(tag, "[CloudScheduleClient] Error parsing meta.json", e)
                null
            }
        }
    }

    override suspend fun getGroups(): List<GroupDto> {
        cachedGroups?.let { return it }
        if (groupsNotFound) return emptyList()

        return groupsMutex.withLock {
            cachedGroups?.let { return@withLock it }
            if (groupsNotFound) return@withLock emptyList()

            when (val result = fetchWithStatus("groups.json")) {
                is FetchResult.Success -> {
                    try {
                        val groups = json.decodeFromString<List<GroupDto>>(result.text)
                        cachedGroups = groups
                        groups
                    } catch (e: Exception) {
                        Auditor.err(tag, "[CloudScheduleClient] Error parsing groups.json", e)
                        emptyList()
                    }
                }
                is FetchResult.NotFound -> {
                    // Сервер явно ответил 404: файла каталога групп в облаке нет
                    groupsNotFound = true
                    cachedGroups = emptyList()
                    emptyList()
                }
                is FetchResult.Error -> {
                    // Сетевая ошибка или таймаут — НЕ помечаем как NotFound, чтобы запрос можно было повторить
                    emptyList()
                }
            }
        }
    }

    override suspend fun getTeachers(): List<TeacherDto> {
        cachedTeachers?.let { return it }
        if (teachersNotFound) return emptyList()

        return teachersMutex.withLock {
            cachedTeachers?.let { return@withLock it }
            if (teachersNotFound) return@withLock emptyList()

            when (val result = fetchWithStatus("teachers.json")) {
                is FetchResult.Success -> {
                    try {
                        val teachers = json.decodeFromString<List<TeacherDto>>(result.text)
                        cachedTeachers = teachers
                        teachers
                    } catch (e: Exception) {
                        Auditor.err(tag, "[CloudScheduleClient] Error parsing teachers.json", e)
                        emptyList()
                    }
                }
                is FetchResult.NotFound -> {
                    // Сервер явно ответил 404: файла каталога преподавателей в облаке нет
                    teachersNotFound = true
                    cachedTeachers = emptyList()
                    emptyList()
                }
                is FetchResult.Error -> {
                    // Сетевая ошибка или таймаут — НЕ помечаем как NotFound
                    emptyList()
                }
            }
        }
    }

    override suspend fun getGroupSchedule(group: String, showReplacements: Boolean): List<DayScheduleDto> {
        val directKey = sanitizeKey(group)
        return fetchScheduleWithCatalogFallback(
            directPath = "groups/${directKey.encodeURLPathPart()}.json",
            lookupCatalog = {
                val groups = cachedGroups ?: if (!groupsNotFound) getGroups() else emptyList()
                val matched = groups.firstOrNull { it.id == group || it.name.equals(group, ignoreCase = true) }
                    ?: return@fetchScheduleWithCatalogFallback emptyList()
                buildList {
                    if (!matched.name.equals(group, ignoreCase = true)) add(matched.name)
                    if (matched.id != matched.name && !matched.id.equals(group, ignoreCase = true)) add(matched.id)
                }.map { "groups/${sanitizeKey(it).encodeURLPathPart()}.json" }
            }
        )
    }

    override suspend fun getTeacherSchedule(teacher: String, showReplacements: Boolean): List<DayScheduleDto> {
        val directKey = sanitizeKey(teacher)
        return fetchScheduleWithCatalogFallback(
            directPath = "teachers/${directKey.encodeURLPathPart()}.json",
            lookupCatalog = {
                val teachers = cachedTeachers ?: if (!teachersNotFound) getTeachers() else emptyList()
                val matched = teachers.firstOrNull { it.id == teacher || it.name.equals(teacher, ignoreCase = true) }
                    ?: return@fetchScheduleWithCatalogFallback emptyList()
                buildList {
                    if (matched.id.isNotEmpty() && !matched.id.equals(teacher, ignoreCase = true)) add(matched.id)
                    if (!matched.name.equals(teacher, ignoreCase = true)) add(matched.name)
                }.map { "teachers/${sanitizeKey(it).encodeURLPathPart()}.json" }
            }
        )
    }

    private suspend fun fetchScheduleWithCatalogFallback(
        directPath: String,
        lookupCatalog: suspend () -> List<String>
    ): List<DayScheduleDto> {
        when (val direct = fetchWithStatus(directPath)) {
            is FetchResult.Success -> {
                return try {
                    json.decodeFromString<List<DayScheduleDto>>(direct.text)
                } catch (e: Exception) {
                    Auditor.err(tag, "[CloudScheduleClient] Error parsing schedule for $directPath", e)
                    emptyList()
                }
            }
            is FetchResult.Error -> return emptyList()
            is FetchResult.NotFound -> Unit
        }

        for (candidatePath in lookupCatalog()) {
            when (val res = fetchWithStatus(candidatePath)) {
                is FetchResult.Success -> {
                    return try {
                        json.decodeFromString<List<DayScheduleDto>>(res.text)
                    } catch (e: Exception) {
                        Auditor.err(tag, "[CloudScheduleClient] Error parsing schedule for $candidatePath", e)
                        emptyList()
                    }
                }
                is FetchResult.Error -> return emptyList()
                is FetchResult.NotFound -> continue
            }
        }

        return emptyList()
    }

    private fun sanitizeKey(key: String): String = key
        .replace(Regex("""[\\/:*?"<>|\r\n\t]"""), "_")
        .trim()
        .trimEnd('.')
        .ifEmpty { "unknown" }
}

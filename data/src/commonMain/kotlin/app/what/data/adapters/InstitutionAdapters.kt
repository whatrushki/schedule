package app.what.data.adapters

import app.what.data.mappers.toDomain
import app.what.data.mappers.toDomainResponse
import app.what.domain.models.Group
import app.what.domain.models.NewItem
import app.what.domain.models.NewListItem
import app.what.domain.models.ScheduleResponse
import app.what.domain.models.Teacher
import app.what.data.remote.CloudScheduleClient
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.schedule.core.clients.NewsClient
import app.what.schedule.core.clients.ScheduleClient
import app.what.schedule.core.models.DayScheduleDto
import app.what.schedule.core.models.LessonStateDto

import app.what.schedule.data.remote.api.AdditionalData
import app.what.schedule.data.remote.api.NewsService
import app.what.schedule.data.remote.api.ScheduleService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class AdaptedScheduleService(
    val client: ScheduleClient,
    val cloudClient: ScheduleClient? = null
) : ScheduleService {

    private val tag = buildTag(LogScope.NETWORK, LogCat.NET)

    override val hasMultipleBellSchedules: Boolean
        get() = client.hasMultipleBellSchedules

    override suspend fun getGroupSchedule(
        group: String,
        showReplacements: Boolean,
        additional: AdditionalData
    ): ScheduleResponse = fetchScheduleWithFallback(
        label = "group $group",
        forceLive = additional["forceLive"] == true,
        fetchCloud = { it.getGroupSchedule(group, showReplacements) },
        fetchLive = { client.getGroupSchedule(group, showReplacements) }
    )

    override suspend fun getTeacherSchedule(
        teacher: String,
        showReplacements: Boolean,
        additional: AdditionalData
    ): ScheduleResponse = fetchScheduleWithFallback(
        label = "teacher $teacher",
        forceLive = additional["forceLive"] == true,
        fetchCloud = { it.getTeacherSchedule(teacher, showReplacements) },
        fetchLive = { client.getTeacherSchedule(teacher, showReplacements) },
        transform = { it.mergeTeacherLessons() }
    )

    private suspend fun fetchScheduleWithFallback(
        label: String,
        forceLive: Boolean,
        fetchCloud: suspend (ScheduleClient) -> List<DayScheduleDto>,
        fetchLive: suspend () -> List<DayScheduleDto>,
        transform: (List<DayScheduleDto>) -> List<DayScheduleDto> = { it }
    ): ScheduleResponse {
        val cloud = cloudClient as? CloudScheduleClient
        var cloudAttempted = false
        var preloadedCloudFallback: List<DayScheduleDto>? = null

        if (!forceLive && cloudClient != null) {
            val cachedHealth = cloud?.peekCachedHealth()
            if (cachedHealth == false) {
                Auditor.warn(tag, "[AdaptedScheduleService] Cloud sync is UNHEALTHY or outdated for $label, skipping cloud and using live parser")
            } else {
                cloudAttempted = true
                val (syncHealth, cloudSchedules) = coroutineScope {
                    val healthDeferred = if (cloud == null || cachedHealth == true) null else async {
                        cloud.checkSyncHealth()
                    }
                    val scheduleDeferred = async {
                        try {
                            fetchCloud(cloudClient)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Auditor.warn(tag, "[AdaptedScheduleService] Cloud schedule fetch failed for $label, falling back to live parser: ${e.message}")
                            null
                        }
                    }
                    val resolvedHealth = healthDeferred?.await()
                    resolvedHealth to scheduleDeferred.await()
                }

                // Не выбрасываем уже загруженный JSON, если meta.json временно не ответил (syncHealth == null),
                // но уходим в live, если meta.json явно подтвердил устаревший/упавший статус (syncHealth == false).
                if (syncHealth != false && !cloudSchedules.isNullOrEmpty()) {
                    Auditor.debug(tag, "[AdaptedScheduleService] Loaded schedule for $label from cloud source")
                    return transform(cloudSchedules).toDomainResponse()
                }

                if (syncHealth == false) {
                    Auditor.warn(tag, "[AdaptedScheduleService] Cloud sync is UNHEALTHY or outdated for $label, falling back to live parser")
                    preloadedCloudFallback = cloudSchedules
                }
            }
        }

        var liveException: Exception? = null
        val liveSchedules = try {
            fetchLive()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            liveException = e
            Auditor.warn(tag, "[AdaptedScheduleService] Live schedule fetch failed for $label: ${e.message}")
            emptyList()
        }

        if (liveSchedules.isNotEmpty()) {
            return transform(liveSchedules).toDomainResponse()
        }

        if (!preloadedCloudFallback.isNullOrEmpty()) {
            Auditor.debug(tag, "[AdaptedScheduleService] Live failed/empty, using preloaded cloud schedule for $label")
            return transform(preloadedCloudFallback).toDomainResponse()
        }

        if (cloudClient != null && !cloudAttempted) {
            try {
                val cloudSchedules = fetchCloud(cloudClient)
                if (cloudSchedules.isNotEmpty()) {
                    Auditor.debug(tag, "[AdaptedScheduleService] Live failed/empty, loaded schedule for $label from cloud fallback")
                    return transform(cloudSchedules).toDomainResponse()
                }
            } catch (ce: Exception) {
                if (ce is CancellationException) throw ce
                Auditor.warn(tag, "[AdaptedScheduleService] Cloud fallback also failed for $label: ${ce.message}")
            }
        }

        return if (liveException != null) {
            ScheduleResponse.Error(null, null, liveException)
        } else {
            ScheduleResponse.Empty
        }
    }

    private fun List<DayScheduleDto>.mergeTeacherLessons(): List<DayScheduleDto> = map { day ->
        val merged = day.lessons
            .groupBy { it.number to it.startTime }
            .map { (_, groupLessons) ->
                if (groupLessons.size == 1) {
                    groupLessons.first()
                } else {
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
            }
            .sortedWith(compareBy({ it.startTime }, { it.number }))
        day.copy(lessons = merged)
    }

    override suspend fun getGroups(): List<Group> {
        if (cloudClient != null) {
            try {
                val cloudGroups = cloudClient.getGroups()
                if (cloudGroups.isNotEmpty()) {
                    Auditor.debug(tag, "[AdaptedScheduleService] Loaded ${cloudGroups.size} groups from cloud source")
                    return cloudGroups.map { it.toDomain() }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Auditor.warn(tag, "[AdaptedScheduleService] Cloud groups fetch failed, falling back to live parser: ${e.message}")
            }
        }
        return try {
            client.getGroups().map { it.toDomain() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    override suspend fun getTeachers(): List<Teacher> {
        if (cloudClient != null) {
            try {
                val cloudTeachers = cloudClient.getTeachers()
                if (cloudTeachers.isNotEmpty()) {
                    Auditor.debug(tag, "[AdaptedScheduleService] Loaded ${cloudTeachers.size} teachers from cloud source")
                    return cloudTeachers.map { it.toDomain() }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Auditor.warn(tag, "[AdaptedScheduleService] Cloud teachers fetch failed, falling back to live parser: ${e.message}")
            }
        }
        return try {
            client.getTeachers().map { it.toDomain() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    override fun clearCache() {
        (cloudClient as? CloudScheduleClient)?.clearCache()
    }
}

class AdaptedNewsService(
    private val client: NewsClient?
) : NewsService {

    override suspend fun getNews(page: Int): List<NewListItem> = try {
        client?.getNews(page)?.map { it.toDomain() } ?: emptyList()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        emptyList()
    }

    override suspend fun getNewDetail(id: String): NewItem =
        client?.getNewDetail(id)?.toDomain() ?: error("News not found: $id")
}

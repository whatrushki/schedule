package app.what.domain.repositories

import app.what.domain.models.Group
import app.what.domain.models.ScheduleResponse
import app.what.domain.models.ScheduleSearch
import app.what.domain.models.Teacher

import kotlinx.coroutines.flow.Flow

interface ScheduleRepository {
    val scheduleUpdates: Flow<ScheduleSearch>
    fun hasMultipleBellSchedules(institutionId: String? = null): Boolean = false
    suspend fun getGroups(institutionId: String? = null, forceReload: Boolean = false): List<Group>
    suspend fun getTeachers(institutionId: String? = null, forceReload: Boolean = false): List<Teacher>
    suspend fun getAllFavoriteGroups(): List<Group> = emptyList()
    suspend fun getAllFavoriteTeachers(): List<Teacher> = emptyList()
    suspend fun toggleFavorites(value: ScheduleSearch.Group)
    suspend fun toggleFavorites(value: ScheduleSearch.Teacher)
    suspend fun findSearchId(search: ScheduleSearch?): String?
    suspend fun getSchedule(
        search: ScheduleSearch,
        useCache: Boolean,
        requiresData: Boolean = true,
        cloudSync: Boolean = false,
        forceLive: Boolean = false
    ): ScheduleResponse
    suspend fun clearScheduleCache()
}

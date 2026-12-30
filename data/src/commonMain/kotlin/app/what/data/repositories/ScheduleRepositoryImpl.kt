package app.what.data.repositories
import app.what.domain.repositories.ScheduleRepository
import app.what.domain.services.NetworkConnectivity

import app.what.domain.models.*
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.Analytics
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.orThrow
import app.what.schedule.data.local.database.*
import app.what.schedule.data.remote.api.AdditionalData
import app.what.schedule.data.remote.api.InstitutionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ScheduleRepositoryImpl(
    private val db: AppDatabaseSource,
    private val institutionManager: InstitutionManager,
    private val scope: CoroutineScope,
    private val connectivity: NetworkConnectivity? = null
) : ScheduleRepository {
    private val _scheduleUpdates = MutableSharedFlow<ScheduleSearch>(extraBufferCapacity = 1)
    override val scheduleUpdates: Flow<ScheduleSearch> = _scheduleUpdates.asSharedFlow()
    private val saveMutex = Mutex()
    private val catalogSyncMutex = Mutex()
    private val syncedCatalogs = mutableMapOf<String, Long>()

    private val api
        get() = institutionManager.getSavedInstitution().orThrow { "No provider selected" }
    
    private fun getFilialId() = api.metadata.id

    override fun hasMultipleBellSchedules(institutionId: String?): Boolean {
        val targetApi = if (institutionId != null) {
            institutionManager.getInstitution(institutionId)
        } else {
            institutionManager.getSavedInstitution()
        }
        return targetApi?.scheduleService?.hasMultipleBellSchedules == true
    }
    
    companion object {
        private const val CATALOG_TTL_MS = 12L * 60L * 60L * 1000L
    }
    
    override suspend fun toggleFavorites(value: ScheduleSearch.Group) {
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        Auditor.debug(dbTag, "Переключение избранного для группы: ${value.id}")
        val filialId = value.institutionId ?: getFilialId()
        val group = db.groupsDao.selectByGroupId(filialId, value.id) ?: run {
            Auditor.warn(dbTag, "Группа ${value.id} не найдена в БД для переключения избранного")
            return
        }
        val newFavoriteState = !group.favorite
        db.groupsDao.update(group.copy(favorite = newFavoriteState))
        Auditor.debug(
            dbTag,
            "Группа ${value.id} теперь ${if (newFavoriteState) "в избранном" else "не в избранном"}"
        )
    }
    
    override suspend fun toggleFavorites(value: ScheduleSearch.Teacher) {
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        Auditor.debug(dbTag, "Переключение избранного для преподавателя: ${value.id}")
        val filialId = value.institutionId ?: getFilialId()
        val teacher = db.teachersDao.selectByTeacherId(filialId, value.id) ?: run {
            Auditor.warn(dbTag, "Преподаватель ${value.id} не найден в БД для переключения избранного")
            return
        }
        val newFavoriteState = !teacher.favorite
        db.teachersDao.update(teacher.copy(favorite = newFavoriteState))
        Auditor.debug(
            dbTag,
            "Преподаватель ${value.id} теперь ${if (newFavoriteState) "в избранном" else "не в избранном"}"
        )
    }
    
    override suspend fun getGroups(institutionId: String?, forceReload: Boolean): List<Group> {
        val targetApi = (institutionId?.let { institutionManager.getInstitution(it) }) ?: api
        val targetFilialId = targetApi.metadata.id
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        val syncKey = "$targetFilialId:groups"
        if (forceReload) {
            syncedCatalogs.remove(syncKey)
            targetApi.scheduleService.clearCache()
        }
        val now = Clock.System.now().toEpochMilliseconds()
        val cachedCatalog = db.groupsDao.selectCatalogByInstitution(targetFilialId)
        val lastSyncedAt = syncedCatalogs[syncKey] ?: 0L
        val needsSync = forceReload || cachedCatalog.isEmpty() || (now - lastSyncedAt) > CATALOG_TTL_MS

        if (needsSync) {
            catalogSyncMutex.withLock {
                val currentNow = Clock.System.now().toEpochMilliseconds()
                val currentCatalog = db.groupsDao.selectCatalogByInstitution(targetFilialId)
                val freshLastSync = syncedCatalogs[syncKey] ?: 0L
                if (forceReload || currentCatalog.isEmpty() || (currentNow - freshLastSync) > CATALOG_TTL_MS) {
                    if (forceReload) {
                        targetApi.scheduleService.clearCache()
                    }
                    Auditor.debug(dbTag, "Синхронизация каталога групп из API/Cloud для $targetFilialId (force=$forceReload)")
                    var errorOccurred = false
                    val fetched = try {
                        targetApi.scheduleService.getGroups()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Auditor.err(dbTag, "Ошибка при загрузке групп из API для $targetFilialId", e)
                        errorOccurred = true
                        emptyList()
                    }
                    if (!errorOccurred) {
                        syncedCatalogs[syncKey] = currentNow
                    }
                    if (fetched.isNotEmpty()) {
                        syncGroupsCatalog(targetFilialId, fetched)
                    }
                }
            }
        }

        val groups = db.groupsDao
            .selectCatalogByInstitution(targetFilialId)
            .map { it.toModel() }
        Auditor.debug(dbTag, "Группы отданы из БД: ${groups.size}")
        return groups
    }

    private suspend fun syncGroupsCatalog(targetFilialId: String, fetched: List<Group>) {
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        val seenIds = mutableSetOf<String>()
        val canonicalList = mutableListOf<Group>()
        for (g in fetched) {
            val trimmedName = g.name.trim()
            val id = g.id.trim().ifEmpty { trimmedName }
            if (trimmedName.isNotEmpty() && trimmedName != "-" && seenIds.add(id)) {
                canonicalList.add(g.copy(name = trimmedName, id = id, institutionId = targetFilialId))
            }
        }
        if (canonicalList.isEmpty()) return

        val existingAll = db.groupsDao.selectByInstitution(targetFilialId)
        val existingByGroupId = existingAll.associateBy { it.groupId }
        val incomingIds = canonicalList.mapTo(mutableSetOf()) { it.id }

        val toInsert = mutableListOf<GroupDBO>()
        val toUpdate = mutableListOf<GroupDBO>()

        for (g in canonicalList) {
            val existing = existingByGroupId[g.id]
            if (existing != null) {
                if (existing.name != g.name || existing.year != g.year || !existing.inCatalog) {
                    toUpdate.add(existing.copy(name = g.name, year = g.year, inCatalog = true))
                }
            } else {
                toInsert.add(
                    GroupDBO(
                        institutionId = targetFilialId,
                        name = g.name,
                        groupId = g.id,
                        year = g.year,
                        inCatalog = true
                    )
                )
            }
        }

        // Убираем из поискового каталога устаревшие или ошибочные записи, которых больше нет у провайдера
        for (old in existingAll) {
            if (old.inCatalog && old.groupId !in incomingIds) {
                toUpdate.add(old.copy(inCatalog = false))
            }
        }

        db.withTransaction {
            if (toUpdate.isNotEmpty()) db.groupsDao.update(toUpdate)
            if (toInsert.isNotEmpty()) db.groupsDao.insert(toInsert)
        }
        Auditor.debug(dbTag, "Каталог групп $targetFilialId синхронизирован: добавлено=${toInsert.size}, обновлено=${toUpdate.size}")
    }

    override suspend fun getTeachers(institutionId: String?, forceReload: Boolean): List<Teacher> {
        val targetApi = (institutionId?.let { institutionManager.getInstitution(it) }) ?: api
        val targetFilialId = targetApi.metadata.id
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        val syncKey = "$targetFilialId:teachers"
        if (forceReload) {
            syncedCatalogs.remove(syncKey)
            targetApi.scheduleService.clearCache()
        }
        val now = Clock.System.now().toEpochMilliseconds()
        val cachedCatalog = db.teachersDao.selectCatalogByInstitution(targetFilialId)
        val lastSyncedAt = syncedCatalogs[syncKey] ?: 0L
        val needsSync = forceReload || cachedCatalog.isEmpty() || (now - lastSyncedAt) > CATALOG_TTL_MS

        if (needsSync) {
            catalogSyncMutex.withLock {
                val currentNow = Clock.System.now().toEpochMilliseconds()
                val currentCatalog = db.teachersDao.selectCatalogByInstitution(targetFilialId)
                val freshLastSync = syncedCatalogs[syncKey] ?: 0L
                if (forceReload || currentCatalog.isEmpty() || (currentNow - freshLastSync) > CATALOG_TTL_MS) {
                    if (forceReload) {
                        targetApi.scheduleService.clearCache()
                    }
                    Auditor.debug(dbTag, "Синхронизация каталога преподавателей из API/Cloud для $targetFilialId (force=$forceReload)")
                    var errorOccurred = false
                    val fetched = try {
                        targetApi.scheduleService.getTeachers()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Auditor.err(dbTag, "Ошибка при загрузке преподавателей из API для $targetFilialId", e)
                        errorOccurred = true
                        emptyList()
                    }
                    if (!errorOccurred) {
                        syncedCatalogs[syncKey] = currentNow
                    }
                    if (fetched.isNotEmpty()) {
                        syncTeachersCatalog(targetFilialId, fetched)
                    }
                }
            }
        }

        val teachers = db.teachersDao
            .selectCatalogByInstitution(targetFilialId)
            .map { it.toModel() }
        Auditor.debug(dbTag, "Преподаватели отданы из БД: ${teachers.size}")
        return teachers
    }

    private suspend fun syncTeachersCatalog(targetFilialId: String, fetched: List<Teacher>) {
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        val seenIds = mutableSetOf<String>()
        val canonicalList = mutableListOf<Teacher>()
        for (t in fetched) {
            val trimmedName = t.name.trim()
            val id = t.id.trim().ifEmpty { trimmedName }
            if (trimmedName.isNotEmpty() && seenIds.add(id)) {
                canonicalList.add(t.copy(name = trimmedName, id = id, institutionId = targetFilialId))
            }
        }
        if (canonicalList.isEmpty()) return

        val existingAll = db.teachersDao.selectByInstitution(targetFilialId)
        val existingByTeacherId = existingAll.associateBy { it.teacherId }
        val incomingIds = canonicalList.mapTo(mutableSetOf()) { it.id }

        val toInsert = mutableListOf<TeacherDBO>()
        val toUpdate = mutableListOf<TeacherDBO>()

        for (t in canonicalList) {
            val existing = existingByTeacherId[t.id]
            if (existing != null) {
                if (existing.name != t.name || !existing.inCatalog) {
                    toUpdate.add(existing.copy(name = t.name, inCatalog = true))
                }
            } else {
                toInsert.add(
                    TeacherDBO(
                        institutionId = targetFilialId,
                        name = t.name,
                        teacherId = t.id,
                        inCatalog = true
                    )
                )
            }
        }

        // Убираем из поискового каталога старые/посторонние записи (в т.ч. полные ФИО, попавшие из пар)
        for (old in existingAll) {
            if (old.inCatalog && old.teacherId !in incomingIds) {
                toUpdate.add(old.copy(inCatalog = false))
            }
        }

        db.withTransaction {
            if (toUpdate.isNotEmpty()) db.teachersDao.update(toUpdate)
            if (toInsert.isNotEmpty()) db.teachersDao.insert(toInsert)
        }
        Auditor.debug(dbTag, "Каталог преподавателей $targetFilialId синхронизирован: добавлено=${toInsert.size}, обновлено=${toUpdate.size}")
    }

    override suspend fun getAllFavoriteGroups(): List<Group> {
        return db.groupsDao.selectAllFavorites().map { it.toModel() }
    }

    override suspend fun getAllFavoriteTeachers(): List<Teacher> {
        return db.teachersDao.selectAllFavorites().map { it.toModel() }
    }
    
    override suspend fun findSearchId(search: ScheduleSearch?): String? = when (search) {
        is ScheduleSearch.Group -> {
            val filialId = search.institutionId ?: getFilialId()
            db.groupsDao.selectByGroupId(filialId, search.id)?.groupId
                ?: db.groupsDao.selectByName(filialId, search.name)?.groupId
        }
        
        is ScheduleSearch.Teacher -> {
            val filialId = search.institutionId ?: getFilialId()
            db.teachersDao.selectByTeacherId(
                filialId,
                search.id
            )?.teacherId
                ?: db.teachersDao.selectByName(filialId, search.name)?.teacherId
        }
        
        null -> null
    }
    
    override suspend fun getSchedule(
        search: ScheduleSearch,
        useCache: Boolean,
        requiresData: Boolean,
        cloudSync: Boolean,
        forceLive: Boolean
    ): ScheduleResponse {
        val targetApi = (search.institutionId?.let { institutionManager.getInstitution(it) }) ?: api
        val targetFilialId = targetApi.metadata.id

        Analytics.logScheduleRequest(search.name, search::class.simpleName.toString())
        val scheduleTag = buildTag(LogScope.SCHEDULE, LogCat.DB)
        val searchType = if (search is ScheduleSearch.Group) "группа" else "преподаватель"
        Auditor.debug(
            scheduleTag,
            "Запрос расписания для $searchType: ${search.id} ($targetFilialId), кеш: $useCache, требуются данные: $requiresData, forceLive: $forceLive"
        )
        
        Auditor.debug(scheduleTag, "search_type=$searchType, search_id=${search.id}, institution=$targetFilialId")
        
        val cache: RequestSDBO? = db.requestsDao.selectLastWithData(targetFilialId, search.id)
            ?: if (search.name != search.id) db.requestsDao.selectLastWithData(targetFilialId, search.name) else null

        val additional = mutableMapOf<String, Any?>()
        if (cloudSync && cache != null) {
            additional["lastModified"] = cache.request.lastModified
        }
        if (forceLive) {
            additional["forceLive"] = true
        }

        if (useCache && cache != null) {
            Auditor.debug(
                scheduleTag,
                "Возврат данных из кеша: дней=${cache.daySchedules.size}, последнее изменение=${cache.request.lastModified}"
            )
            return ScheduleResponse.Available.FromCache(
                cache.daySchedules.map { it.toModel() },
                cache.request.lastModified
            )
        }

        if (useCache && !requiresData) {
            Auditor.debug(
                scheduleTag,
                "Кэш отсутствует и сетевые данные не запрашиваются (useCache=true, requiresData=false)"
            )
            return ScheduleResponse.Empty
        }

        if (!useCache) {
            targetApi.scheduleService.clearCache()
        }

        val netTag = buildTag(LogScope.NETWORK, LogCat.NET)
        Auditor.debug(netTag, "Запрос данных из сети для $searchType: ${search.id} ($targetFilialId)")

        if (connectivity?.isConnected() == false) {
            Auditor.debug(netTag, "Нет подключения к сети, отдаём кэш без сетевого запроса")
            val cachedSchedules = cache?.daySchedules?.map { it.toModel() }
            return ScheduleResponse.Error(
                cachedSchedules = cachedSchedules,
                lastModified = cache?.request?.lastModified,
                exception = Exception("Нет подключения к сети")
            )
        }

        val response = try {
            when (search) {
                is ScheduleSearch.Group -> targetApi.scheduleService.getGroupSchedule(
                    group = search.id,
                    showReplacements = true,
                    additional = additional
                )

                is ScheduleSearch.Teacher -> targetApi.scheduleService.getTeacherSchedule(
                    teacher = search.id,
                    showReplacements = true,
                    additional = additional
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Auditor.err(netTag, "Ошибка сети при запросе расписания ($targetFilialId)", e)
            val cachedSchedules = cache?.daySchedules?.map { it.toModel() }
            return ScheduleResponse.Error(
                cachedSchedules = cachedSchedules,
                lastModified = cache?.request?.lastModified,
                exception = e
            )
        }

        return when (response) {
            is ScheduleResponse.Available.FromSource -> {
                Auditor.debug(
                    netTag,
                    "Получены новые данные из источника: дней=${response.schedules.size}"
                )
                saveRequest(
                    targetFilialId,
                    search.id,
                    response.lastModified,
                    response.schedules
                )
                _scheduleUpdates.tryEmit(search)
                response
            }

            is ScheduleResponse.UpToDate -> {
                Auditor.debug(netTag, "Данные актуальны (UpToDate)")
                if (cache != null) {
                    ScheduleResponse.Available.FromCache(
                        cache.daySchedules.map { it.toModel() },
                        cache.request.lastModified
                    )
                } else {
                    ScheduleResponse.Empty
                }
            }

            is ScheduleResponse.Empty -> {
                Auditor.debug(netTag, "Расписание пустое")
                ScheduleResponse.Empty
            }

            is ScheduleResponse.Error -> {
                Auditor.err(netTag, "Ошибка при получении расписания", response.exception)
                val cachedSchedules = response.cachedSchedules ?: cache?.daySchedules?.map { it.toModel() }
                ScheduleResponse.Error(
                    cachedSchedules = cachedSchedules,
                    lastModified = response.lastModified ?: cache?.request?.lastModified,
                    exception = response.exception
                )
            }

            is ScheduleResponse.Available.FromCache -> {
                Auditor.debug(netTag, "Получены данные из кеша через API")
                response
            }
        }
    }
    

    private suspend fun saveRequest(
        institutionId: String,
        query: String,
        lastModified: LocalDateTime,
        daySchedules: List<DaySchedule>
    ) = saveMutex.withLock {
        val dbTag = buildTag(LogScope.DATABASE, LogCat.DB)
        Auditor.debug(
            dbTag,
            "Сохранение расписания в БД: запрос=$query, дней=${daySchedules.size}, последнее изменение=$lastModified"
        )
        
        db.withTransaction {
            val requestId = db.requestsDao.insert(
                RequestDBO(
                    institutionId = institutionId,
                    query = query,
                    lastModified = lastModified
                )
            )
            Auditor.debug(dbTag, "Создан запрос с ID: $requestId")

            val groupIdCache = HashMap<String, Long>()
            val teacherIdCache = HashMap<String, Long>()

            for (daySchedule in daySchedules) {
                val dayScheduleId = db.daySchedulesDao.insert(
                    DayScheduleDBO(
                        fromRequest = requestId,
                        date = daySchedule.date,
                        scheduleType = daySchedule.scheduleType
                    )
                )

                if (dayScheduleId <= 0) {
                    Auditor.err(dbTag, "Не удалось вставить DayScheduleDBO для запроса $requestId")
                    continue
                }

                for (lesson in daySchedule.lessons) {
                    val lessonId = db.lessonsDao.insert(
                        LessonDBO(
                            fromDay = dayScheduleId,
                            number = lesson.number,
                            startTime = lesson.startTime,
                            endTime = lesson.endTime,
                            subject = lesson.subject,
                            type = lesson.type,
                            state = lesson.state,
                            combinedGroups = lesson.combinedGroups
                        )
                    )

                    if (lessonId <= 0) {
                        Auditor.err(dbTag, "Не удалось вставить LessonDBO для daySchedule $dayScheduleId")
                        continue
                    }

                    val otUnitsToInsert = mutableListOf<OneTimeUnitDBO>()
                    for (otUnit in lesson.otUnits) {
                        val groupId = getOrCreateGroupId(institutionId, otUnit.group, groupIdCache)
                        val teacherId = getOrCreateTeacherId(institutionId, otUnit.teacher, teacherIdCache)
                        otUnitsToInsert.add(
                            OneTimeUnitDBO(
                                lessonId = lessonId,
                                groupId = groupId,
                                teacherId = teacherId,
                                auditory = otUnit.auditory,
                                building = otUnit.building,
                                onlineUrl = otUnit.onlineUrl,
                                subject = otUnit.subject
                            )
                        )
                    }
                    if (otUnitsToInsert.isNotEmpty()) {
                        db.otUnitsDao.insert(otUnitsToInsert)
                    }
                }
            }

            // Удаляем старые запросы только после успешного сохранения нового (строго старше текущего)
            db.requestsDao.deleteOldRequests(institutionId, query, requestId)

            val totalLessons = daySchedules.sumOf { it.lessons.size }
            Auditor.debug(
                dbTag,
                "Расписание сохранено: дней=${daySchedules.size}, уроков=$totalLessons"
            )
        }
    }

    private suspend fun getOrCreateGroupId(
        institutionId: String,
        group: Group,
        cache: MutableMap<String, Long>
    ): Long {
        val trimmedGroupName = group.name.trim().ifEmpty { "—" }
        val groupIdKey = group.id.trim().ifEmpty { trimmedGroupName }
        val cacheKey = "$groupIdKey|$trimmedGroupName"
        cache[cacheKey]?.let { return it }

        val existing = db.groupsDao.selectIdByGroupId(institutionId, groupIdKey)
            ?: db.groupsDao.selectByName(institutionId, trimmedGroupName)?.id
        if (existing != null) {
            cache[cacheKey] = existing
            return existing
        }

        val newId = db.groupsDao.insert(
            GroupDBO(
                institutionId = institutionId,
                name = trimmedGroupName,
                groupId = groupIdKey,
                year = group.year,
                inCatalog = false
            )
        )
        val resolved = if (newId != -1L) newId else {
            db.groupsDao.selectIdByGroupId(institutionId, groupIdKey)
                ?: db.groupsDao.selectByName(institutionId, trimmedGroupName)?.id
                ?: 0L
        }
        cache[cacheKey] = resolved
        return resolved
    }

    private suspend fun getOrCreateTeacherId(
        institutionId: String,
        teacher: Teacher,
        cache: MutableMap<String, Long>
    ): Long {
        val trimmedTeacherName = teacher.name.trim().ifEmpty { "—" }
        val teacherIdKey = teacher.id.trim().ifEmpty { trimmedTeacherName }
        val cacheKey = "$teacherIdKey|$trimmedTeacherName"
        cache[cacheKey]?.let { return it }

        val existing = db.teachersDao.selectIdByTeacherId(institutionId, teacherIdKey)
            ?: db.teachersDao.selectByName(institutionId, trimmedTeacherName)?.id
        if (existing != null) {
            cache[cacheKey] = existing
            return existing
        }

        val newId = db.teachersDao.insert(
            TeacherDBO(
                institutionId = institutionId,
                name = trimmedTeacherName,
                teacherId = teacherIdKey,
                inCatalog = false
            )
        )
        val resolved = if (newId != -1L) newId else {
            db.teachersDao.selectIdByTeacherId(institutionId, teacherIdKey)
                ?: db.teachersDao.selectByName(institutionId, trimmedTeacherName)?.id
                ?: 0L
        }
        cache[cacheKey] = resolved
        return resolved
    }

    override suspend fun clearScheduleCache() {
        val tag = buildTag(LogScope.DATABASE, LogCat.DB)
        Auditor.info(tag, "Очистка кэша расписаний в БД")
        db.requestsDao.clearAll()
        db.daySchedulesDao.clearAll()
        db.lessonsDao.clearAll()
        db.otUnitsDao.clearAll()
    }
}


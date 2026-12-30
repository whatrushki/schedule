package app.what.schedule.features.schedule.domain

import androidx.lifecycle.viewModelScope
import app.what.foundation.core.UIController
import app.what.foundation.data.RemoteState
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.launchIO
import app.what.foundation.utils.launchSafe
import app.what.schedule.data.local.settings.AppValues
import app.what.domain.models.ScheduleResponse
import app.what.domain.models.ScheduleSearch
import app.what.domain.models.toScheduleSearch
import app.what.domain.repositories.ScheduleRepository
import app.what.schedule.features.schedule.domain.models.ScheduleAction
import app.what.schedule.features.schedule.domain.models.ScheduleEvent
import app.what.schedule.features.schedule.domain.models.ScheduleLaunchTarget
import app.what.schedule.features.schedule.domain.models.ScheduleState
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.currentTimeMillis
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class ScheduleController(
    private val apiRepository: ScheduleRepository,
    private val settings: AppValues
) : UIController<ScheduleState, ScheduleAction, ScheduleEvent>(
    ScheduleState()
) {
    private val scheduleTag = buildTag(LogScope.SCHEDULE, LogCat.STATE)
    private var lastStaleCheckTime: Long = currentTimeMillis()
    private var currentLoadedInstitution: String? = settings.institution.get()
    private var syncScheduleJob: Job? = null
    private var activeSyncTargetKey: String? = null
    private var searchesJob: Job? = null
    private var staleCheckJob: Job? = null

    override fun obtainEvent(viewEvent: ScheduleEvent) {
        Auditor.debug(scheduleTag, "obtainEvent: $viewEvent")
        when (viewEvent) {
            ScheduleEvent.Init -> onScreenResumeOrInit()
            ScheduleEvent.UpdateSchedule -> syncSchedule(viewState.selectedSearch)
            ScheduleEvent.OnCloudSync -> syncSchedule(
                viewState.selectedSearch,
                useCache = false,
                cloudSync = true
            )
            
            ScheduleEvent.OnRefresh -> syncSchedule(viewState.selectedSearch, useCache = false, forceLive = false, isUserRefresh = true)
            ScheduleEvent.OnRefreshSearches -> updateSearches(showLoading = true, forceReload = true)
            is ScheduleEvent.OnSearchClicked -> {
                val isSameGroup = viewEvent.value == viewState.selectedSearch
                if (viewEvent.targetDate != null) {
                    updateState { copy(targetDayDate = viewEvent.targetDate) }
                }
                syncSchedule(viewEvent.value, useCache = !isSameGroup || viewEvent.targetDate != null, forceLive = false)
            }
            is ScheduleEvent.OnSearchLongPressed -> toggleFavorites(viewEvent.value)
            is ScheduleEvent.SelectDayDate -> updateState { copy(targetDayDate = viewEvent.date) }
        }
    }
    
    init {
        init()
        viewModelScope.launch {
            settings.institution.observe().drop(1).collect { newInstitution ->
                handleInstitutionChange(newInstitution)
            }
        }
        viewModelScope.launch {
            apiRepository.scheduleUpdates.collect { updatedSearch ->
                val current = viewState.selectedSearch
                val currentInstitution = settings.institution.get()
                val isSameTarget = current != null &&
                    (current.id == updatedSearch.id || current.name == updatedSearch.name) &&
                    (updatedSearch.institutionId == null || updatedSearch.institutionId == currentInstitution)
                if (isSameTarget) {
                    Auditor.info(scheduleTag, "ScheduleController: получено событие scheduleUpdates для ${updatedSearch.name}")
                    val cached = apiRepository.getSchedule(
                        search = updatedSearch,
                        useCache = true,
                        requiresData = false
                    )
                    if (cached is ScheduleResponse.Available && cached.schedules.isNotEmpty()) {
                        updateState {
                            val active = selectedSearch
                            if (active == null || (active.id != updatedSearch.id && active.name != updatedSearch.name)) {
                                return@updateState this
                            }
                            copy(
                                schedules = cached.schedules,
                                lastModified = cached.lastModified,
                                scheduleState = RemoteState.Success,
                                isOffline = false
                            )
                        }
                    }
                }
            }
        }
    }
    
    val debugMode: Boolean
        get() = settings.debugMode.get() == true
    
    private fun searchTargetKey(search: ScheduleSearch?): String? {
        search ?: return null
        val inst = search.institutionId ?: settings.institution.get().orEmpty()
        val key = search.id.trim().ifEmpty { search.name.trim() }
        return "${inst}:${search::class.simpleName}:$key"
    }

    private fun handleInstitutionChange(newInstitution: String?) {
        if (currentLoadedInstitution == newInstitution) return
        currentLoadedInstitution = newInstitution
        Auditor.info(scheduleTag, "ScheduleController: смена института на $newInstitution, отмена активных задач")
        syncScheduleJob?.cancel()
        activeSyncTargetKey = null
        staleCheckJob?.cancel()
        searchesJob?.cancel()
        lastStaleCheckTime = currentTimeMillis()
        settings.lastSearch.set(null)
        updateState {
            copy(
                selectedSearch = null,
                scheduleState = RemoteState.Idle,
                schedules = emptyList(),
                scheduleSearches = emptyList(),
                scheduleSearchesState = RemoteState.Loading,
                isRefreshing = false,
                hasMultipleBellSchedules = apiRepository.hasMultipleBellSchedules(newInstitution)
            )
        }
        updateSearches(showLoading = true, forceReload = true)
    }

    private fun init() {
        val currentInst = settings.institution.get()
        currentLoadedInstitution = currentInst
        val rawLastSearch = settings.lastSearch.get()
        val lastSearch = rawLastSearch?.takeIf {
            it.institutionId == null || it.institutionId == currentInst
        }
        if (rawLastSearch != null && lastSearch == null) {
            settings.lastSearch.set(null)
        }
        Auditor.debug(scheduleTag, "ScheduleController.init() called! lastSearch=$lastSearch, institution=$currentInst")

        val pendingDate = ScheduleLaunchTarget.pendingDayDate?.also { ScheduleLaunchTarget.pendingDayDate = null }

        val hasMultipleBells = apiRepository.hasMultipleBellSchedules(currentInst)
        updateState {
            if (lastSearch == null) copy(
                scheduleState = RemoteState.Idle,
                targetDayDate = pendingDate,
                hasMultipleBellSchedules = hasMultipleBells
            )
            else copy(
                selectedSearch = lastSearch,
                targetDayDate = pendingDate,
                hasMultipleBellSchedules = hasMultipleBells
            )
        }

        updateSearches()
        syncSchedule(viewState.selectedSearch, true)
    }

    private fun onScreenResumeOrInit() {
        val currentInst = settings.institution.get()
        if (currentLoadedInstitution != currentInst) {
            handleInstitutionChange(currentInst)
        } else {
            val hasMultipleBells = apiRepository.hasMultipleBellSchedules(currentInst)
            if (viewState.hasMultipleBellSchedules != hasMultipleBells) {
                updateState { copy(hasMultipleBellSchedules = hasMultipleBells) }
            }
        }

        val pendingDate = ScheduleLaunchTarget.pendingDayDate?.also { ScheduleLaunchTarget.pendingDayDate = null }
        if (pendingDate != null) {
            updateState { copy(targetDayDate = pendingDate) }
        }

        val lastSearch = settings.lastSearch.get()?.takeIf {
            it.institutionId == null || it.institutionId == currentInst
        }
        if (viewState.selectedSearch != lastSearch && lastSearch != null) {
            val targetKey = searchTargetKey(lastSearch)
            if (syncScheduleJob?.isActive == true && activeSyncTargetKey == targetKey) {
                return
            }
            updateState { copy(selectedSearch = lastSearch) }
            syncSchedule(lastSearch, true)
            return
        }

        val activeSearch = viewState.selectedSearch?.takeIf {
            it.institutionId == null || it.institutionId == currentInst
        } ?: lastSearch ?: return

        if (viewState.selectedSearch != null && viewState.selectedSearch != activeSearch) {
            updateState { copy(selectedSearch = activeSearch, schedules = emptyList()) }
        }

        val search = activeSearch
        val activeKey = searchTargetKey(search)
        if (syncScheduleJob?.isActive == true && activeSyncTargetKey == activeKey) {
            return
        }

        if (viewState.schedules.isEmpty()) {
            syncSchedule(search, true)
            return
        }

        // Stale-While-Revalidate: тихая проверка свежести в фоне (если прошло более 15 минут)
        val now = currentTimeMillis()
        if (now - lastStaleCheckTime > 15 * 60 * 1000L) {
            lastStaleCheckTime = now
            Auditor.debug(scheduleTag, "onScreenResumeOrInit: фоновая проверка свежести расписания для ${search.name}")
            staleCheckJob?.cancel()
            staleCheckJob = viewModelScope.launchIO {
                val searchId = apiRepository.findSearchId(search) ?: search.id.takeIf { it.isNotEmpty() }
                if (searchId != null) {
                    val currentInstitutionId = settings.institution.get()
                    val effectiveSearch = if (search.institutionId == null && currentInstitutionId != null) {
                        search.copy(id = searchId, institutionId = currentInstitutionId)
                    } else {
                        search.copy(id = searchId)
                    }
                    val freshData = apiRepository.getSchedule(
                        effectiveSearch,
                        useCache = false,
                        requiresData = true,
                        forceLive = false
                    )
                    if (freshData is ScheduleResponse.Available && freshData.schedules.isNotEmpty()) {
                        val activeSearch = viewState.selectedSearch
                        val activeInst = settings.institution.get()
                        if (activeInst == currentInstitutionId && activeSearch != null &&
                            (activeSearch.id == effectiveSearch.id || activeSearch.name == effectiveSearch.name)
                        ) {
                            updateState {
                                val cur = selectedSearch
                                if (cur == null || (cur.id != effectiveSearch.id && cur.name != effectiveSearch.name)) {
                                    return@updateState this
                                }
                                copy(
                                    schedules = freshData.schedules,
                                    lastModified = freshData.lastModified,
                                    scheduleState = RemoteState.Success,
                                    isOffline = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    
    private fun toggleFavorites(value: ScheduleSearch) {
        val toggledValue = when (value) {
            is ScheduleSearch.Group -> value.copy(favorite = !value.favorite)
            is ScheduleSearch.Teacher -> value.copy(favorite = !value.favorite)
        }
        updateState {
            copy(
                scheduleSearches = scheduleSearches.map { item ->
                    if (item.id == value.id && item::class == value::class) {
                        toggledValue
                    } else {
                        item
                    }
                }
            )
        }
        viewModelScope.launchIO {
            when (value) {
                is ScheduleSearch.Group -> apiRepository.toggleFavorites(value)
                is ScheduleSearch.Teacher -> apiRepository.toggleFavorites(value)
            }
        }.invokeOnCompletion {
            updateSearches(showLoading = false)
            val scheduleTag = buildTag(LogScope.SCHEDULE, LogCat.STATE)
            Auditor.debug(scheduleTag, "Избранное обновлено")
        }
    }
    
    private fun syncSchedule(
        search: ScheduleSearch?,
        useCache: Boolean = true,
        cloudSync: Boolean = false,
        forceLive: Boolean = false,
        isUserRefresh: Boolean = false
    ) {
        val scheduleTag = buildTag(LogScope.SCHEDULE, LogCat.STATE)
        val targetKey = searchTargetKey(search)
        if (!isUserRefresh && !forceLive && !cloudSync && targetKey != null &&
            syncScheduleJob?.isActive == true && activeSyncTargetKey == targetKey
        ) {
            Auditor.debug(scheduleTag, "Пропускаем дублирующий syncSchedule для ${search?.name}: запрос уже выполняется")
            return
        }

        Auditor.debug(scheduleTag, "Синхронизация расписания: $search, кеш: $useCache, forceLive: $forceLive, isUserRefresh: $isUserRefresh")
        lastStaleCheckTime = currentTimeMillis()
        activeSyncTargetKey = targetKey
        syncScheduleJob?.cancel()
        staleCheckJob?.cancel()

        val groupChanged = search != null && search != viewState.selectedSearch
        if (search != null && (groupChanged || viewState.schedules.isEmpty() || isUserRefresh)) {
            updateState {
                copy(
                    selectedSearch = search,
                    schedules = if (groupChanged) emptyList() else viewState.schedules,
                    scheduleState = RemoteState.Loading,
                    isRefreshing = isUserRefresh
                )
            }
        }
        
        syncScheduleJob = viewModelScope.launchSafe(
            debug = debugMode,
            onFailure = {
                Auditor.err(scheduleTag, "Ошибка синхронизации расписания", it)
                updateState { copy(scheduleState = RemoteState.Error(it), isRefreshing = false) }
            }
        ) {
            val searchId = apiRepository.findSearchId(search) ?: search?.id?.takeIf { it.isNotEmpty() }
            if (search != null && searchId != null) {
                updateSchedule(search.copy(id = searchId), useCache, cloudSync, forceLive)
            } else {
                updateState { copy(isRefreshing = false) }
            }
        }
    }
    
    private suspend fun updateSchedule(
        search: ScheduleSearch?,
        useCache: Boolean,
        cloudSync: Boolean = false,
        forceLive: Boolean = false
    ) {
        search ?: return
        val currentInstitutionId = settings.institution.get()
        val effectiveSearch = if (search.institutionId == null && currentInstitutionId != null) {
            search.copy(institutionId = currentInstitutionId)
        } else {
            search
        }
        val scheduleTag = buildTag(LogScope.SCHEDULE, LogCat.STATE)
        val groupChanged = settings.lastSearch.get() != effectiveSearch
        
        settings.lastSearch.set(effectiveSearch)
        
        fun isStillActive(): Boolean {
            val curInst = settings.institution.get()
            if (effectiveSearch.institutionId != null && curInst != effectiveSearch.institutionId) {
                return false
            }
            val curSearch = viewState.selectedSearch
            return curSearch != null && (curSearch.id == effectiveSearch.id || curSearch.name == effectiveSearch.name)
        }

        // 1. If cache is enabled, immediately display cached schedule with Loading state
        if (useCache) {
            val cached = apiRepository.getSchedule(
                effectiveSearch,
                useCache = true,
                requiresData = false,
                cloudSync = false
            )
            if (!isStillActive()) return

            if (cached is ScheduleResponse.Available && cached.schedules.isNotEmpty()) {
                updateState {
                    if (selectedSearch?.id != effectiveSearch.id && selectedSearch?.name != effectiveSearch.name) return@updateState this
                    copy(
                        selectedSearch = effectiveSearch,
                        schedules = cached.schedules,
                        scheduleState = RemoteState.Loading,
                        lastModified = cached.lastModified
                    )
                }
            } else {
                updateState {
                    if (selectedSearch?.id != effectiveSearch.id && selectedSearch?.name != effectiveSearch.name) return@updateState this
                    copy(
                        selectedSearch = effectiveSearch,
                        schedules = if (groupChanged) emptyList() else viewState.schedules,
                        scheduleState = RemoteState.Loading
                    )
                }
            }
        } else {
            if (!isStillActive()) return
            updateState {
                if (selectedSearch?.id != effectiveSearch.id && selectedSearch?.name != effectiveSearch.name) return@updateState this
                copy(
                    selectedSearch = effectiveSearch,
                    schedules = if (groupChanged) emptyList() else viewState.schedules,
                    scheduleState = RemoteState.Loading
                )
            }
        }

        val data = apiRepository.getSchedule(
            effectiveSearch,
            useCache = false,
            requiresData = viewState.schedules.isEmpty() || groupChanged,
            cloudSync = cloudSync,
            forceLive = forceLive
        )
        
        if (!isStillActive()) {
            Auditor.debug(scheduleTag, "Игнорируем сетевой ответ для ${effectiveSearch.name}: целевой поиск уже не активен")
            updateState { copy(isRefreshing = false) }
            return
        }

        when (data) {
            is ScheduleResponse.Available -> {
                Auditor.debug(
                    scheduleTag,
                    "Расписание успешно получено, дней: ${data.schedules.size}"
                )
            }
            ScheduleResponse.Empty -> {
                Auditor.debug(scheduleTag, "Расписание пустое")
            }
            ScheduleResponse.UpToDate -> {
                Auditor.debug(scheduleTag, "Расписание актуально")
            }
            is ScheduleResponse.Error -> {
                Auditor.debug(scheduleTag, "Не удалось получить расписание: ${data.exception.message}")
            }
        }
        
        updateState {
            if (selectedSearch?.id != effectiveSearch.id && selectedSearch?.name != effectiveSearch.name) {
                return@updateState copy(isRefreshing = false)
            }
            when (data) {
                ScheduleResponse.UpToDate -> copy(
                    scheduleState = RemoteState.Success,
                    isOffline = false,
                    isRefreshing = false
                )
                is ScheduleResponse.Available -> copy(
                    scheduleState = RemoteState.Success,
                    schedules = data.schedules,
                    lastModified = data.lastModified,
                    isOffline = false,
                    isRefreshing = false
                )
                is ScheduleResponse.Error -> {
                    val availableSchedules = data.cachedSchedules?.takeIf { it.isNotEmpty() }
                        ?: viewState.schedules.takeIf { it.isNotEmpty() }
                    copy(
                        scheduleState = if (availableSchedules != null) RemoteState.Success else RemoteState.Error(data.exception),
                        schedules = availableSchedules ?: emptyList(),
                        lastModified = data.lastModified ?: viewState.lastModified,
                        isOffline = availableSchedules != null,
                        isRefreshing = false
                    )
                }
                ScheduleResponse.Empty -> copy(
                    scheduleState = RemoteState.Empty,
                    schedules = emptyList(),
                    isOffline = false,
                    isRefreshing = false
                )
            }
        }
    }
    
    private fun updateSearches(showLoading: Boolean = true, forceReload: Boolean = false) {
        searchesJob?.cancel()
        searchesJob = viewModelScope.launchSafe(
            retryCount = 0,
            onFailure = {
                val scheduleTag = buildTag(LogScope.SCHEDULE, LogCat.STATE)
                Auditor.err(scheduleTag, "Ошибка загрузки групп/преподавателей", it)
                updateState {
                    copy(scheduleSearchesState = RemoteState.Error(it))
                }
            }
        ) {
            val currentInstitutionId = settings.institution.get()
            if (showLoading) {
                updateState { copy(scheduleSearchesState = RemoteState.Loading) }
            }
            
            val (teachers, groups) = coroutineScope {
                val ut = async { apiRepository.getTeachers(institutionId = currentInstitutionId, forceReload = forceReload).map { it.toScheduleSearch() } }
                val ug = async { apiRepository.getGroups(institutionId = currentInstitutionId, forceReload = forceReload).map { it.toScheduleSearch() } }
                ut.await() to ug.await()
            }
            if (settings.institution.get() != currentInstitutionId) {
                Auditor.debug(scheduleTag, "updateSearches: учебное заведение сменилось, результат сброшен")
                return@launchSafe
            }
            val data = (teachers + groups).distinctBy {
                "${it::class.simpleName}_${it.id.trim().ifEmpty { it.name.trim() }}"
            }
            if (data.isEmpty()) {
                throw Exception("Не удалось загрузить список групп")
            }
            
            updateState {
                if (settings.institution.get() != currentInstitutionId) {
                    return@updateState this
                }
                copy(
                    scheduleSearches = data,
                    scheduleSearchesState = RemoteState.Success
                )
            }
        }
    }
}

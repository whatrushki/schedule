package app.what.schedule.features.insts.sfedu.domain

import androidx.lifecycle.viewModelScope
import app.what.domain.models.AccountWidgetItem
import app.what.domain.models.AccountWidgetSnapshot
import app.what.domain.models.ScheduleSearch
import app.what.features.account.AccountLaunchTarget
import app.what.foundation.core.UIController
import app.what.foundation.data.RemoteState
import app.what.foundation.utils.launchSafe
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.remote.api.InstitutionManager
import app.what.schedule.features.insts.sfedu.domain.models.SfeduAction
import app.what.schedule.features.insts.sfedu.domain.models.SfeduEvent
import app.what.schedule.features.insts.sfedu.domain.models.SfeduState
import app.what.schedule.sfedu.grade.SfeduGradeClient
import app.what.schedule.sfedu.grade.SfeduGradeTokenInvalidException
import app.what.schedule.sfedu.grade.SfeduParsedProfile
import app.what.schedule.sfedu.grade.SfeduProfileParser
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class SfeduController(
    private val institutionManager: InstitutionManager,
    private val gradeClient: SfeduGradeClient,
    private val appValues: AppValues,
    private val institutionId: String = "sfedu",
    private val institutionShortName: String = "ЮФУ"
) : UIController<SfeduState, SfeduAction, SfeduEvent>(SfeduState()) {

    private val accountPrefs = appValues.sfeduAccountPrefs(institutionId)
    private val debug get() = appValues.debugMode.get() == true

    private val newsService
        get() = institutionManager.getSavedInstitution()?.newsService

    init {
        val savedToken = accountPrefs.gradeToken.get()
        val savedName = accountPrefs.studentName.get()
        val savedGroup = accountPrefs.studentGroup.get()
        val savedDirection = accountPrefs.studentDirection.get()
        val savedEmail = accountPrefs.studentEmail.get()

        updateState {
            copy(
                token = savedToken,
                studentName = savedName,
                studentGroup = savedGroup,
                studentDirection = savedDirection,
                email = savedEmail
            )
        }
        if (!savedToken.isNullOrBlank()) {
            loadData()
        }
    }

    override fun obtainEvent(viewEvent: SfeduEvent) {
        when (viewEvent) {
            is SfeduEvent.TokenSubmitted -> submitToken(
                rawInput = viewEvent.token.trim(),
                name = viewEvent.name?.trim(),
                group = viewEvent.group?.trim()
            )
            SfeduEvent.LogoutClicked -> logout()
            SfeduEvent.MainOpened -> {
                if (viewState.isAuthorized) {
                    if (viewState.disciplines.isEmpty()) loadData()
                    if (viewState.news.isEmpty()) loadNews()
                }
            }
            is SfeduEvent.SemesterSelected -> selectSemester(viewEvent.semesterId)
            is SfeduEvent.DisciplineClicked -> loadDisciplineDetail(viewEvent.disciplineId)
            SfeduEvent.DisciplineDetailClosed -> {
                updateState { copy(disciplineDetail = null, disciplineDetailFetchState = RemoteState.Idle) }
            }
            SfeduEvent.RetryClicked -> loadData()
            SfeduEvent.OnShowAllNewsClicked -> setAction(SfeduAction.OpenNews)
            is SfeduEvent.OnNewClicked -> {
                val new = viewState.news.firstOrNull { it.id == viewEvent.id } ?: return
                setAction(
                    SfeduAction.OpenNewDetail(
                        id = new.id,
                        url = new.url,
                        bannerUrl = new.bannerUrl,
                        title = new.title,
                        description = new.description
                    )
                )
            }
            SfeduEvent.RefreshNews -> loadNews()
            SfeduEvent.OnGroupClicked -> {
                val groupName = viewState.studentGroup?.takeIf { it.isNotBlank() } ?: return
                setAction(SfeduAction.OpenSchedule(ScheduleSearch.Group(name = groupName, id = groupName)))
            }
            is SfeduEvent.SaveProfile -> saveProfile(viewEvent.name.trim(), viewEvent.group.trim(), viewEvent.direction?.trim())
        }
    }

    private fun persistParsedProfile(parsed: SfeduParsedProfile) {
        parsed.fullName.takeIf { it.isNotBlank() }?.let { accountPrefs.studentName.set(it) }
        parsed.group?.takeIf { it.isNotBlank() }?.let { accountPrefs.studentGroup.set(it) }
        parsed.direction?.takeIf { it.isNotBlank() }?.let { accountPrefs.studentDirection.set(it) }
        parsed.email?.takeIf { it.isNotBlank() }?.let { accountPrefs.studentEmail.set(it) }
    }

    private suspend fun authorizeWithToken(
        token: String,
        resolvedName: String?,
        resolvedGroup: String?,
        resolvedDirection: String?,
        resolvedEmail: String?,
        resolvedFaculty: String?,
        resolvedCourse: Int?,
        resolvedDegree: String?
    ) {
        try {
            val data = gradeClient.getStudentData(token)
            val fetchedProfile = if (resolvedName.isNullOrBlank()) {
                gradeClient.fetchProfileByToken(token)?.also { persistParsedProfile(it) }
            } else null

            val finalName = resolvedName?.ifBlank { null } ?: fetchedProfile?.fullName?.ifBlank { null }
            val finalGroup = resolvedGroup?.ifBlank { null } ?: fetchedProfile?.group?.ifBlank { null }
            val finalDirection = resolvedDirection?.ifBlank { null } ?: fetchedProfile?.direction?.ifBlank { null }
            val finalEmail = resolvedEmail?.ifBlank { null } ?: fetchedProfile?.email?.ifBlank { null }
            val finalFaculty = resolvedFaculty ?: fetchedProfile?.faculty
            val finalCourse = resolvedCourse ?: fetchedProfile?.course
            val finalDegree = resolvedDegree ?: fetchedProfile?.degree

            accountPrefs.gradeToken.set(token)
            finalName?.let { accountPrefs.studentName.set(it) }
            finalGroup?.let { accountPrefs.studentGroup.set(it) }
            finalDirection?.let { accountPrefs.studentDirection.set(it) }
            finalEmail?.let { accountPrefs.studentEmail.set(it) }

            val visibleDisciplines = data.Disciplines.filter { !it.Hidden && !it.WasRemoved }
            val defaultSemId = visibleDisciplines.firstOrNull()?.SemesterID
            val firstDiscipline = visibleDisciplines.firstOrNull() ?: data.Disciplines.firstOrNull()
            updateState {
                copy(
                    isValidating = false,
                    token = token,
                    tokenError = null,
                    studentName = finalName ?: studentName,
                    studentGroup = finalGroup ?: studentGroup,
                    studentDirection = finalDirection ?: studentDirection,
                    email = finalEmail ?: email,
                    facultyName = finalFaculty ?: facultyName ?: firstDiscipline?.FacultyName,
                    courseNum = finalCourse ?: courseNum ?: firstDiscipline?.GradeNum,
                    degree = finalDegree ?: degree ?: firstDiscipline?.Degree,
                    disciplinesFetchState = RemoteState.Success,
                    disciplines = visibleDisciplines,
                    marks = data.Marks,
                    selectedSemesterId = selectedSemesterId ?: defaultSemId,
                    semesterDisciplines = if (defaultSemId != null) {
                        semesterDisciplines + (defaultSemId to visibleDisciplines)
                    } else semesterDisciplines,
                    semesterMarks = if (defaultSemId != null) {
                        semesterMarks + (defaultSemId to data.Marks)
                    } else semesterMarks
                )
            }
            setAction(SfeduAction.OpenMain)
            syncAccountWidgetSnapshot()
            loadData()
        } catch (_: SfeduGradeTokenInvalidException) {
            updateState {
                copy(
                    isValidating = false,
                    tokenError = "Неверный токен. Проверьте правильность ввода."
                )
            }
        }
    }

    private fun submitToken(rawInput: String, name: String?, group: String?) {
        var token = rawInput.trim()
        var resolvedName = name?.ifBlank { null }
        var resolvedGroup = group?.ifBlank { null }
        var resolvedDirection: String? = null
        var resolvedEmail: String? = null
        var resolvedFaculty: String? = null
        var resolvedCourse: Int? = null
        var resolvedDegree: String? = null

        // Check if user pasted HTML profile snippet
        if (rawInput.contains("<") && rawInput.contains(">")) {
            val parsed = SfeduProfileParser.parse(rawInput)
            if (parsed != null) {
                if (resolvedName.isNullOrBlank()) resolvedName = parsed.fullName
                if (resolvedGroup.isNullOrBlank()) resolvedGroup = parsed.group
                resolvedDirection = parsed.direction
                resolvedEmail = parsed.email
                resolvedFaculty = parsed.faculty
                resolvedCourse = parsed.course
                resolvedDegree = parsed.degree
            }
            val hexMatch = Regex("[a-fA-F0-9]{32,64}").find(rawInput)
            if (hexMatch != null) {
                token = hexMatch.value
            }
        }

        if (token.isBlank()) {
            updateState { copy(tokenError = "Введите токен БРС или вставьте HTML профиля") }
            return
        }
        updateState { copy(isValidating = true, tokenError = null) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState {
                    copy(
                        isValidating = false,
                        tokenError = "Ошибка подключения. Проверьте интернет."
                    )
                }
            }
        ) {
            authorizeWithToken(
                token = token,
                resolvedName = resolvedName,
                resolvedGroup = resolvedGroup,
                resolvedDirection = resolvedDirection,
                resolvedEmail = resolvedEmail,
                resolvedFaculty = resolvedFaculty,
                resolvedCourse = resolvedCourse,
                resolvedDegree = resolvedDegree
            )
        }
    }

    private fun saveProfile(name: String, group: String, direction: String?) {
        accountPrefs.studentName.set(name.ifBlank { null })
        accountPrefs.studentGroup.set(group.ifBlank { null })
        direction?.let { accountPrefs.studentDirection.set(it.ifBlank { null }) }
        updateState {
            copy(
                studentName = name.ifBlank { null },
                studentGroup = group.ifBlank { null },
                studentDirection = direction?.ifBlank { null } ?: studentDirection
            )
        }
    }

    private fun loadData() {
        val token = viewState.token ?: return
        loadProfileIfMissing(token)
        loadDisciplinesAndSemesters(token)
        loadNews()
    }

    private fun loadProfileIfMissing(token: String) {
        if (!viewState.studentName.isNullOrBlank()) return
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = { /* ignore profile fetch failure */ }
        ) {
            val parsed = gradeClient.fetchProfileByToken(token) ?: return@launchSafe
            persistParsedProfile(parsed)
            updateState {
                copy(
                    studentName = parsed.fullName.ifBlank { null } ?: studentName,
                    studentGroup = parsed.group?.ifBlank { null } ?: studentGroup,
                    studentDirection = parsed.direction?.ifBlank { null } ?: studentDirection,
                    email = parsed.email?.ifBlank { null } ?: email,
                    facultyName = parsed.faculty ?: facultyName,
                    courseNum = parsed.course ?: courseNum,
                    degree = parsed.degree ?: degree
                )
            }
        }
    }

    private fun loadDisciplinesAndSemesters(token: String) {
        if (viewState.disciplinesFetchState is RemoteState.Loading) return
        updateState { copy(disciplinesFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = { error ->
                if (error is SfeduGradeTokenInvalidException) {
                    handleInvalidToken()
                } else {
                    updateState { copy(disciplinesFetchState = RemoteState.Error(error)) }
                }
            }
        ) {
            val (defaultData, semestersMap) = coroutineScope {
                val defaultDeferred = async { gradeClient.getStudentData(token) }
                val semestersDeferred = async {
                    try {
                        gradeClient.getSemesters(token)
                    } catch (_: Exception) {
                        emptyMap()
                    }
                }
                defaultDeferred.await() to semestersDeferred.await()
            }

            val defaultVisible = defaultData.Disciplines.filter { !it.Hidden && !it.WasRemoved }
            val defaultBySem = defaultVisible.groupBy { it.SemesterID }
            val defaultSemId = defaultVisible.firstOrNull()?.SemesterID
            val firstDiscipline = defaultVisible.firstOrNull() ?: defaultData.Disciplines.firstOrNull()
            val sortedSemesters = semestersMap.values.sortedByDescending { it.ID }

            val cacheDisciplines = linkedMapOf<Int, List<app.what.schedule.sfedu.grade.SfeduGradeDiscipline>>()
            val cacheMarks = linkedMapOf<Int, Map<String, String>>()
            for ((semId, list) in defaultBySem) {
                if (list.isNotEmpty()) {
                    cacheDisciplines[semId] = list
                    cacheMarks[semId] = defaultData.Marks
                }
            }

            if (defaultVisible.isNotEmpty()) {
                val initialSelectedId = viewState.selectedSemesterId
                    ?.takeIf { cacheDisciplines.containsKey(it) }
                    ?: defaultSemId
                val initialDisciplines = initialSelectedId?.let { cacheDisciplines[it] } ?: defaultVisible
                val initialMarks = initialSelectedId?.let { cacheMarks[it] } ?: defaultData.Marks
                val initialSemesters = sortedSemesters.filter { cacheDisciplines.containsKey(it.ID) }
                updateState {
                    copy(
                        disciplinesFetchState = RemoteState.Success,
                        disciplines = initialDisciplines,
                        marks = initialMarks,
                        semesters = initialSemesters,
                        selectedSemesterId = initialSelectedId,
                        semesterDisciplines = cacheDisciplines.toMap(),
                        semesterMarks = cacheMarks.toMap(),
                        facultyName = facultyName ?: firstDiscipline?.FacultyName,
                        courseNum = courseNum ?: firstDiscipline?.GradeNum,
                        degree = degree ?: firstDiscipline?.Degree
                    )
                }
                syncAccountWidgetSnapshot()
            }

            // Проверяем 1 другой семестр, чтобы понять, фильтрует ли сервер ?sem_id= реально
            val probeSemester = sortedSemesters.firstOrNull { !cacheDisciplines.containsKey(it.ID) }
            val serverSupportsSemId = if (probeSemester != null) {
                try {
                    val probeData = gradeClient.getStudentData(token, probeSemester.ID)
                    val probeMatching = probeData.Disciplines.filter {
                        !it.Hidden && !it.WasRemoved && it.SemesterID == probeSemester.ID
                    }
                    if (probeMatching.isNotEmpty()) {
                        cacheDisciplines[probeSemester.ID] = probeMatching
                        cacheMarks[probeSemester.ID] = probeData.Marks
                    }
                    probeData.Disciplines.any { it.SemesterID == probeSemester.ID }
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }

            if (serverSupportsSemId) {
                val remaining = sortedSemesters.filter { !cacheDisciplines.containsKey(it.ID) }
                if (remaining.isNotEmpty()) {
                    coroutineScope {
                        remaining.map { sem ->
                            async {
                                try {
                                    val semData = gradeClient.getStudentData(token, sem.ID)
                                    val visible = semData.Disciplines.filter {
                                        !it.Hidden && !it.WasRemoved && it.SemesterID == sem.ID
                                    }
                                    sem to (visible to semData.Marks)
                                } catch (_: Exception) {
                                    sem to (emptyList<app.what.schedule.sfedu.grade.SfeduGradeDiscipline>() to emptyMap())
                                }
                            }
                        }.awaitAll()
                    }.forEach { (sem, pair) ->
                        val (visible, marks) = pair
                        if (visible.isNotEmpty()) {
                            cacheDisciplines[sem.ID] = visible
                            cacheMarks[sem.ID] = marks
                        }
                    }
                }
            }

            val nonEmptySemesters = sortedSemesters.filter { cacheDisciplines.containsKey(it.ID) }

            val resolvedSelectedId = viewState.selectedSemesterId
                ?.takeIf { cacheDisciplines.containsKey(it) }
                ?: defaultSemId?.takeIf { cacheDisciplines.containsKey(it) }
                ?: nonEmptySemesters.firstOrNull()?.ID

            val activeDisciplines = resolvedSelectedId?.let { cacheDisciplines[it] } ?: defaultVisible
            val activeMarks = resolvedSelectedId?.let { cacheMarks[it] } ?: defaultData.Marks

            updateState {
                copy(
                    disciplinesFetchState = RemoteState.Success,
                    disciplines = activeDisciplines,
                    marks = activeMarks,
                    semesters = nonEmptySemesters,
                    selectedSemesterId = resolvedSelectedId,
                    semesterDisciplines = cacheDisciplines,
                    semesterMarks = cacheMarks,
                    facultyName = facultyName ?: firstDiscipline?.FacultyName,
                    courseNum = courseNum ?: firstDiscipline?.GradeNum,
                    degree = degree ?: firstDiscipline?.Degree
                )
            }
            syncAccountWidgetSnapshot()
        }
    }

    private fun selectSemester(semesterId: Int) {
        val cachedDisciplines = viewState.semesterDisciplines[semesterId]
        val cachedMarks = viewState.semesterMarks[semesterId]
        if (cachedDisciplines != null) {
            updateState {
                copy(
                    selectedSemesterId = semesterId,
                    disciplinesFetchState = RemoteState.Success,
                    disciplines = cachedDisciplines,
                    marks = cachedMarks ?: marks
                )
            }
            syncAccountWidgetSnapshot()
            return
        }

        val token = viewState.token ?: return
        updateState { copy(selectedSemesterId = semesterId, disciplinesFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = { error ->
                updateState { copy(disciplinesFetchState = RemoteState.Error(error)) }
            }
        ) {
            val data = gradeClient.getStudentData(token, semesterId)
            val visible = data.Disciplines.filter { !it.Hidden && !it.WasRemoved }
            updateState {
                copy(
                    disciplinesFetchState = RemoteState.Success,
                    disciplines = visible,
                    marks = data.Marks,
                    semesterDisciplines = semesterDisciplines + (semesterId to visible),
                    semesterMarks = semesterMarks + (semesterId to data.Marks),
                    semesters = if (visible.isEmpty()) semesters.filter { it.ID != semesterId } else semesters
                )
            }
            syncAccountWidgetSnapshot()
        }
    }

    private fun loadDisciplineDetail(disciplineId: Int) {
        val token = viewState.token ?: return
        updateState { copy(disciplineDetailFetchState = RemoteState.Loading, disciplineDetail = null) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = { error ->
                updateState { copy(disciplineDetailFetchState = RemoteState.Error(error)) }
            }
        ) {
            val detail = gradeClient.getDisciplineDetail(token, disciplineId)
            val cachedDiscipline = (viewState.disciplines + viewState.semesterDisciplines.values.flatten())
                .firstOrNull { it.ID == disciplineId }
            val mergedDetail = if (
                cachedDiscipline != null &&
                (detail.Discipline.Rate == 0 || detail.Discipline.MaxCurrentRate == 0)
            ) {
                detail.copy(
                    Discipline = detail.Discipline.copy(
                        Rate = detail.Discipline.Rate.takeIf { it > 0 } ?: cachedDiscipline.Rate,
                        MaxCurrentRate = detail.Discipline.MaxCurrentRate.takeIf { it > 0 }
                            ?: cachedDiscipline.MaxCurrentRate
                    )
                )
            } else detail
            updateState {
                copy(disciplineDetailFetchState = RemoteState.Success, disciplineDetail = mergedDetail)
            }
        }
    }

    private fun loadNews() {
        val service = newsService ?: return
        updateState { copy(newsFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(newsFetchState = RemoteState.Error(it)) }
            }
        ) {
            val response = service.getNews(1).take(6)
            updateState { copy(newsFetchState = RemoteState.Success, news = response) }
        }
    }

    private fun logout() {
        accountPrefs.gradeToken.set(null)
        accountPrefs.studentName.set(null)
        accountPrefs.studentGroup.set(null)
        accountPrefs.studentDirection.set(null)
        accountPrefs.studentEmail.set(null)
        accountPrefs.lastKnownGrades.set("")
        appValues.clearAccountWidgetSnapshot(institutionId)
        updateState { SfeduState() }
        setAction(SfeduAction.OpenAuth)
    }

    private fun handleInvalidToken() {
        accountPrefs.gradeToken.set(null)
        accountPrefs.lastKnownGrades.set("")
        appValues.clearAccountWidgetSnapshot(institutionId)
        updateState { SfeduState(tokenError = "Токен больше не действителен. Войдите заново.") }
        setAction(SfeduAction.OpenAuth)
    }

    private fun syncAccountWidgetSnapshot() {
        val disciplines = viewState.disciplines
        if (disciplines.isEmpty() && viewState.studentName.isNullOrBlank()) return

        val rated = disciplines.filter { it.Rate > 0 }
        val avgRate = if (rated.isNotEmpty()) {
            val avg = rated.sumOf { it.Rate }.toDouble() / rated.size
            (kotlin.math.round(avg * 10.0) / 10.0).toString()
        } else null
        val semName = viewState.semesters.firstOrNull { it.ID == viewState.selectedSemesterId }?.let { sem ->
            val seasonRu = when (sem.Season.lowercase()) {
                "autumn" -> "Осень"
                "spring" -> "Весна"
                else -> sem.Season
            }
            val yr = sem.CalendarYear.takeIf { it > 0 } ?: sem.Year.takeIf { it > 0 }
            listOfNotNull(seasonRu.takeIf { it.isNotBlank() }, yr?.toString()).joinToString(" ").ifBlank { null }
        }

        val items = disciplines
            .sortedByDescending { it.Rate }
            .take(5)
            .map { d ->
                val teacher = listOf(d.LastName, d.FirstName.firstOrNull()?.let { "$it." }, d.SecondName.firstOrNull()?.let { "$it." })
                    .filterNotNull()
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .takeIf { it.isNotBlank() }
                AccountWidgetItem(
                    title = d.SubjectName,
                    subtitle = teacher ?: d.Type.takeIf { it.isNotBlank() },
                    value = "${d.Rate}",
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "discipline", d.ID.toString())
                )
            }

        appValues.saveAccountWidgetSnapshot(
            AccountWidgetSnapshot(
                institutionId = institutionId,
                institutionName = institutionShortName,
                studentName = viewState.studentName?.takeIf { it.isNotBlank() },
                groupName = viewState.studentGroup?.takeIf { it.isNotBlank() },
                primaryLabel = if (avgRate != null) "Средний балл БРС" else null,
                primaryValue = avgRate,
                secondaryBadge = semName,
                primaryDeepLink = AccountLaunchTarget.buildUri(institutionId, "grades"),
                items = items
            )
        )
    }
}

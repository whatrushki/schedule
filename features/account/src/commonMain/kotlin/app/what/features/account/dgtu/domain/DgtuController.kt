package app.what.schedule.features.insts.dgtu.domain

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.lifecycle.viewModelScope
import app.what.data.remote.utils.fromHtml
import app.what.domain.models.AccountWidgetItem
import app.what.domain.models.AccountWidgetSnapshot
import app.what.domain.models.ScheduleSearch
import app.what.features.account.AccountLaunchTarget
import app.what.foundation.core.UIController
import app.what.foundation.data.RemoteState
import app.what.foundation.utils.currentLocalDate
import app.what.foundation.utils.launchSafe
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.remote.api.InstitutionManager
import app.what.schedule.dgtu.DGTUAccountClient
import app.what.schedule.dgtu.models.DGTUApi
import app.what.schedule.features.insts.dgtu.domain.models.DgtuAction
import app.what.schedule.features.insts.dgtu.domain.models.DgtuAction.OpenNewDetail
import app.what.schedule.features.insts.dgtu.domain.models.DgtuEvent
import app.what.schedule.features.insts.dgtu.domain.models.DgtuState
import app.what.schedule.features.insts.dgtu.domain.models.DgtuStudentInfo
import app.what.schedule.features.insts.dgtu.domain.models.DgtuStudentStatInfo
import app.what.schedule.features.insts.dgtu.domain.models.EventDetailItem
import app.what.schedule.features.insts.dgtu.domain.models.EventListItem
import app.what.schedule.features.insts.dgtu.domain.models.Mail
import app.what.schedule.features.insts.dgtu.domain.models.Notification
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

class DgtuController(
    private val institutionManager: InstitutionManager,
    private val accountService: DGTUAccountClient,
    private val appValues: AppValues
) : UIController<DgtuState, DgtuAction, DgtuEvent>(DgtuState()) {
    
    private val debug
        get() = appValues.debugMode.get() == true
    
    private val newsService
        get() = institutionManager.getSavedInstitution()?.newsService
    
    init {
        val token = appValues.dgtuToken.get()
        
        updateState { copy(token = token, studentId = appValues.dgtuStudentId.get()) }
        
        if (token != null) viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                loadAllData()
            }
        ) {
            val testData = accountService.getUnreadMessagesId(token)
            if (testData.state == -1 && testData.msg?.contains("unauth", true) == true) {
                appValues.dgtuToken.set(null)
                appValues.dgtuStudentId.set(null)
                
                updateState { copy(token = null, studentId = null) }
            } else {
                loadAllData()
            }
        }
    }
    
    fun loadAllData() {
        getProfileInfo()
        getStudentStatInfo()
        loadNews()
        getNotifications()
        loadEvents()
    }
    
    override fun obtainEvent(viewEvent: DgtuEvent) {
        when (viewEvent) {
            is DgtuEvent.AuthClicked -> auth(viewEvent)
            DgtuEvent.MainOpened -> {
                if (viewState.studentInfo == null && viewState.token != null) {
                    loadAllData()
                }
            }
            
            DgtuEvent.OnGroupClicked -> setAction(DgtuAction.OpenSchedule(viewState.studentInfo!!.group))
            DgtuEvent.OnShowAllNewsClicked -> setAction(DgtuAction.OpenNews)
            DgtuEvent.MailsOpened -> {
                loadMails(true)
            }
            
            DgtuEvent.ZachBookOpened -> {
                loadZachBook()
            }
            
            is DgtuEvent.MailOpened -> {
                loadDetailMail(viewEvent.threadId, viewEvent.messageId)
            }
            
            DgtuEvent.CloseMailDetail -> {
                updateState { copy(mailDetail = null, mailDetailFetchState = RemoteState.Idle) }
            }
            
            DgtuEvent.OnMailsListEndingScrolled -> loadMails()
            DgtuEvent.GenerateAccessQrCodeClicked -> generateQr()
            is DgtuEvent.OnEventClicked -> loadEventDetail(viewEvent.id)
            is DgtuEvent.OnNewClicked -> {
                val new = viewState.news.firstOrNull { it.id == viewEvent.id } ?: return
                setAction(OpenNewDetail(new.id, new.url, new.bannerUrl, new.title, new.description))
            }
            
            DgtuEvent.LogoutClicked -> logout()
        }
    }
    
    private fun auth(viewEvent: DgtuEvent.AuthClicked) {
        viewModelScope.launchSafe {
            val response = accountService.auth(
                viewEvent.login,
                viewEvent.password,
                appValues.userId.get() ?: ""
            )
            
            appValues.dgtuToken.set(response.data.data.accessToken)
            appValues.dgtuStudentId.set(response.data.data.id)
            updateState {
                copy(
                    token = response.data.data.accessToken,
                    studentId = response.data.data.id
                )
            }
            loadAllData()
            setAction(DgtuAction.OpenMain)
        }
    }
    
    private fun loadEventDetail(id: String) {
        val token = appValues.dgtuToken.get() ?: return
        updateState { copy(eventDetail = null, eventDetailFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(eventDetailFetchState = RemoteState.Error(it)) }
            }
        ) {
            val response = accountService.getDetailEvent(
                token,
                id
            )
            
            val dto = response.data
            val evetDetail = EventDetailItem(
                entryEnd = dto.entryEnd || dto.noCancelRecord,
                eventId = dto.eventId,
                name = dto.name,
                description = dto.description,
                target = dto.target,
                dateStart = dto.dateStart,
                dateEnd = dto.dateEnd,
                place = dto.place.orEmpty(),
                registration = dto.registration,
                isDelete = dto.isDelete,
                contactDetailsFio = dto.contactDetailsFio,
                contactDetailsPhone = dto.contactDetailsPhone,
                isArchive = dto.isArchive,
                initiator = dto.initiators.firstOrNull() ?: dto.initiator,
                levelName = dto.level?.name ?: dto.levelName,
                typeEventName = (dto.typeEvent?.name ?: dto.typeEventName).replace("\r\n", " ").trim(),
                typeName = dto.format?.name ?: dto.typeName,
                categoryName = dto.categoryName.ifBlank { dto.status?.name.orEmpty() },
                isRegistered = dto.isRegistered,
                allowRegistration = dto.allowRegister,
                linkOrganizer = dto.linkOrganizer
            )
            
            updateState {
                copy(eventDetailFetchState = RemoteState.Success, eventDetail = evetDetail)
            }
        }
    }
    
    private fun logout() {
        appValues.dgtuToken.set(null)
        appValues.dgtuStudentId.set(null)
        appValues.clearAccountWidgetSnapshot("dgtu")
        updateState { DgtuState() }
        setAction(DgtuAction.OpenAuth)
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
    
    private fun generateQr() {
        if (viewState.accessQr != null) return
        val token = appValues.dgtuToken.get() ?: return
        
        updateState { copy(accessQrFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(accessQrFetchState = RemoteState.Error(it)) }
            }
        ) {
            val response = accountService.generatePassNumber(token)
            
            updateState { copy(accessQrFetchState = RemoteState.Success, accessQr = response.data) }
        }
    }
    
    private fun loadEvents() {
        val token = appValues.dgtuToken.get() ?: return
        
        updateState { copy(eventsFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(eventsFetchState = RemoteState.Error(it)) }
            }
        ) {
            val response = accountService.getEvents(token)
            
            val today = currentLocalDate()
            val data = response.data.mapNotNull {
                if (it.isDelete || it.isArchive || it.dateStart.date < today) null
                else EventListItem(
                    id = it.eventId,
                    date = it.dateStart,
                    title = it.name,
                    place = it.place?.takeIf { p -> p.isNotBlank() } ?: it.aud?.takeIf { a -> a.isNotBlank() }
                )
            }.sortedBy { it.date }
            
            updateState { copy(eventsFetchState = RemoteState.Success, events = data) }
            syncAccountWidgetSnapshot()
        }
    }
    
    private fun loadMails(rollback: Boolean = false) {
        val token = appValues.dgtuToken.get() ?: return
        if (!rollback && (!viewState.mailsHasNextPage || viewState.mailsFetchState == RemoteState.Loading)) return
        val page = if (rollback) 1 else viewState.mailsPage
        updateState {
            copy(
                mailsFetchState = RemoteState.Loading,
                isMailsRefreshing = rollback && mails.isNotEmpty()
            )
        }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState {
                    copy(
                        mailsFetchState = RemoteState.Error(it),
                        isMailsRefreshing = false
                    )
                }
            }
        ) {
            val response = accountService.getMails(
                token,
                DGTUApi.Mails.GetAllRequest(page = page, pageEl = 50)
            )
            val payload = response._data
                ?: throw IllegalStateException(response.msg ?: "Не удалось получить список писем")

            val fallbackDate = LocalDateTime(currentLocalDate(), LocalTime(0, 0))
            val data = payload.messageThreads.map {
                val rawBody = it.message.message.takeIf { m -> m.isNotBlank() }
                    ?: it.message.markdownMessage?.takeIf { m -> m.isNotBlank() }
                    ?: it.message.htmlMessage
                    ?: ""
                val rawPhoto = it.photoLinkUserID.takeIf { p ->
                    p.isNotBlank() && p != "/photo/" && p != "/photoP/"
                } ?: when {
                    it.message.userID > 0 -> "/api/UserInfo/Photo?userID=${it.message.userID}&miniature=true"
                    it.userID > 0 -> "/api/UserInfo/Photo?userID=${it.userID}&miniature=true"
                    else -> ""
                }

                Mail(
                    id = it.id,
                    messageId = it.messageID,
                    title = it.theme.ifBlank { it.message.theme.ifBlank { "Без темы" } },
                    description = AnnotatedString(AnnotatedString.fromHtml(rawBody).text),
                    sender = it.userIdFromMessage.ifBlank { "Отправитель" },
                    photoLink = accountService.generateImageLink(rawPhoto),
                    sendDateTime = it.message.dispatchDate ?: it.dispatchDate ?: fallbackDate
                )
            }

            val hasNextPage = !payload.hiddenNextPage &&
                page < payload.totalPages &&
                payload.messageThreads.isNotEmpty()

            updateState {
                copy(
                    mailsFetchState = RemoteState.Success,
                    isMailsRefreshing = false,
                    mailsHasNextPage = hasNextPage,
                    mails = if (rollback) data else (mails + data).distinctBy { m -> m.id },
                    mailsPage = page + 1
                )
            }
        }
    }
    
    fun loadZachBook() {
        val token = appValues.dgtuToken.get() ?: return
        updateState { copy(zachBookFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(zachBookFetchState = RemoteState.Error(it)) }
            }
        ) {
            val response = accountService.getZachBook(token)
            val payload = response._data
                ?: throw IllegalStateException(response.msg ?: "Не удалось загрузить зачетную книжку")
            updateState {
                copy(
                    zachBookFetchState = RemoteState.Success,
                    zachBook = payload
                )
            }
        }
    }
    
    fun loadDetailMail(threadId: Int, messageId: Int) {
        val token = appValues.dgtuToken.get() ?: return
        updateState { copy(mailDetailFetchState = RemoteState.Loading) }
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(mailDetailFetchState = RemoteState.Error(it)) }
            }
        ) {
            val response = accountService.getDetailMail(token, threadId, messageId)
            val thread = response._data?.messageThreads?.firstOrNull()
                ?: throw IllegalStateException(response.msg ?: "Сообщение не найдено")
            updateState {
                copy(
                    mailDetailFetchState = RemoteState.Success,
                    mailDetail = thread
                )
            }
        }
    }
    
    private fun getStudentStatInfo() {
        val token = appValues.dgtuToken.get() ?: return
        val studentId = appValues.dgtuStudentId.get() ?: return
        
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(studentStatInfoFetchState = RemoteState.Error(it)) }
            }
        ) {
            updateState { copy(studentStatInfoFetchState = RemoteState.Loading) }
            
            val response = accountService.getMarksCount(
                token,
                studentId
            )
            
            val stats = with(response.data) {
                val rawAvg =
                    if (count > 0) markCountStatistic.sumOf { it.mark * it.count } / count.toFloat() else 0f
                DgtuStudentStatInfo(
                    avgCourse = kotlin.math.round(rawAvg * 100f) / 100f,
                    avg3 = markCountStatistic.firstOrNull { it.mark == 3 }?.avg ?: 0f,
                    avg4 = markCountStatistic.firstOrNull { it.mark == 4 }?.avg ?: 0f,
                    avg5 = markCountStatistic.firstOrNull { it.mark == 5 }?.avg ?: 0f
                )
            }
            
            updateState {
                copy(studentStatInfoFetchState = RemoteState.Success, studentStatInfo = stats)
            }
            syncAccountWidgetSnapshot()
        }
    }
    
    private fun getNotifications() {
        val token = appValues.dgtuToken.get() ?: return
        
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(notificationsFetchState = RemoteState.Error(it)) }
            }
        ) {
            updateState { copy(notificationsFetchState = RemoteState.Loading) }
            
            val response = accountService.getFeed(token)
            
            val notifications = response.data.feed.mapIndexed { i, it ->
                Notification(
                    id = i,
                    category = it.category,
                    date = it.fullDate,
                    link = run {
                        val linkText = it.linkText?.takeIf { it.isNotBlank() }
                        val link = it.link?.takeIf { it.isNotBlank() }
                        if (linkText != null && link != null) linkText to link else null
                    },
                    it.html?.let { AnnotatedString.fromHtml(it) }
                        ?: it.text?.let { AnnotatedString.fromHtml(it) }
                        ?: buildAnnotatedString({}),
                )
            }
            
            updateState {
                copy(notificationsFetchState = RemoteState.Success, notifications = notifications)
            }
        }
    }
    
    private fun getProfileInfo() {
        if (viewState.studentInfo != null) return
        val token = appValues.dgtuToken.get() ?: return
        val studentId = appValues.dgtuStudentId.get() ?: return
        
        viewModelScope.launchSafe(
            debug = debug,
            onFailure = {
                updateState { copy(studentInfoFetchState = RemoteState.Error(it)) }
            }
        ) {
            updateState { copy(studentInfoFetchState = RemoteState.Loading) }
            
            val response = accountService.getStudentInfo(
                token,
                studentId
            )
            
            val profileInfo = with(response.data) {
                DgtuStudentInfo(
                    name = name,
                    surname = surname,
                    group = ScheduleSearch.Group(
                        group?.item1 ?: "",
                        (group?.item2 ?: 0).toString()
                    ),
                    kafName = kaf?.kafName ?: "",
                    fullName = fullName,
                    middleName = middleName,
                    numRecordBook = numRecordBook,
                    numberMobile = numberMobile,
                    birthday = birthday,
                    nationality = nationality,
                    email = email,
                    login = login,
                    admissionYear = admissionYear,
                    lastEnterDateLocalDate = lastEnterDate,
                    course = course,
                    faculty = facul?.faculName ?: faculty,
                    conditionsEducation = conditionsEducation,
                    trainingDirection = trainingDirection,
                    photoLink = photoLink?.let { accountService.generateImageLink(it) } ?: "",
                    online = online,
                    message = message,
                    htmlBlock = htmlBlock,
                    vkID = vkID,
                    googleID = googleID,
                    yandexID = yandexID,
                    telegramID = telegramID,
                    maxID = maxID,
                    chatLink = chatLink ?: ""
                )
            }
            
            updateState {
                copy(
                    studentInfoFetchState = RemoteState.Success,
                    studentInfo = profileInfo
                )
            }
            syncAccountWidgetSnapshot()
        }
    }

    private fun syncAccountWidgetSnapshot() {
        val info = viewState.studentInfo
        val stat = viewState.studentStatInfo
        val events = viewState.events
        if (info == null && stat == null && events.isEmpty()) return

        val studentName = info?.let {
            listOf(it.surname, it.name).filter { p -> p.isNotBlank() }.joinToString(" ").ifBlank { it.fullName }
        }
        val groupName = info?.group?.name?.takeIf { it.isNotBlank() }
        val avgText = stat?.avgCourse?.takeIf { it > 0f }?.let { avg ->
            val rounded = kotlin.math.round(avg * 100f) / 100f
            rounded.toString()
        }
        val badge = when {
            events.isNotEmpty() -> "Событий: ${events.size}"
            viewState.mails.isNotEmpty() -> "Писем: ${viewState.mails.size}"
            else -> null
        }
        val items = if (events.isNotEmpty()) {
            events.take(4).map { ev ->
                val day = ev.date.dayOfMonth.toString().padStart(2, '0')
                val month = ev.date.monthNumber.toString().padStart(2, '0')
                AccountWidgetItem(
                    title = ev.title,
                    subtitle = ev.place?.takeIf { it.isNotBlank() },
                    value = "$day.$month",
                    deepLink = AccountLaunchTarget.buildUri("dgtu", "event", ev.id.toString())
                )
            }
        } else {
            viewState.notifications.take(3).map { notif ->
                AccountWidgetItem(
                    title = notif.content.text.lineSequence().firstOrNull()?.take(80) ?: notif.category,
                    subtitle = notif.category.takeIf { it.isNotBlank() },
                    deepLink = AccountLaunchTarget.buildUri("dgtu", "mail")
                )
            }
        }

        val primaryDeepLink = when {
            avgText != null -> AccountLaunchTarget.buildUri("dgtu", "zachbook")
            viewState.mails.isNotEmpty() -> AccountLaunchTarget.buildUri("dgtu", "mail")
            else -> AccountLaunchTarget.buildUri("dgtu", "events")
        }

        appValues.saveAccountWidgetSnapshot(
            AccountWidgetSnapshot(
                institutionId = "dgtu",
                institutionName = "ДГТУ",
                studentName = studentName,
                groupName = groupName,
                primaryLabel = if (avgText != null) "Средний балл" else null,
                primaryValue = avgText,
                secondaryBadge = badge,
                primaryDeepLink = primaryDeepLink,
                items = items
            )
        )
    }
}
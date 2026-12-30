package app.what.schedule.features.widget

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.AppWidgetId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.what.domain.models.AccountWidgetItem
import app.what.domain.models.AccountWidgetSnapshot
import app.what.features.account.AccountLaunchTarget
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.currentLocalDate
import app.what.schedule.R
import app.what.schedule.ScheduleActivity
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.dgtu.DGTUAccountClient
import app.what.schedule.notifications.NotificationHelper
import app.what.schedule.rksi.RKSIAccountClient
import app.what.schedule.rksi.RksiSessionExpiredException
import app.what.schedule.sfedu.grade.SfeduGradeClient
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.math.round

class AccountWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget
        get() = AccountWidget.instance
}

internal const val ACCOUNT_INSTITUTION_KEY = "account_institution_id"
internal const val FORCE_ACCOUNT_REFRESH_KEY = "force_account_refresh"
internal const val SKIP_ACCOUNT_NETWORK_KEY = "skip_account_network"
internal const val EXTRA_ACCOUNT_WIDGET_RECONFIGURE = "extra_account_widget_reconfigure"

internal data class AccountWidgetInstitutionMeta(
    val id: String,
    val shortName: String,
    val fullName: String,
    val subtitle: String
)

internal val ACCOUNT_SUPPORTED_INSTITUTIONS = listOf(
    AccountWidgetInstitutionMeta("dgtu", "ДГТУ", "Донской государственный технический университет", "Профиль, средний балл, события"),
    AccountWidgetInstitutionMeta("sfedu", "ЮФУ (Мехмат)", "Южный федеральный университет (Мехмат)", "БРС, дисциплины, рейтинг"),
    AccountWidgetInstitutionMeta("sfedu_ifispn", "ЮФУ (ИФиСПН)", "Южный федеральный университет (ИФиСПН)", "БРС, дисциплины, рейтинг"),
    AccountWidgetInstitutionMeta("rksi", "РКСИ", "Ростовский колледж связи и информатики", "Профиль, пересдачи, справки")
)

private val ACC_MINI_STRIP = DpSize(110.dp, 48.dp)
private val ACC_WIDE_STRIP = DpSize(230.dp, 48.dp)
private val ACC_COMPACT_BOX = DpSize(150.dp, 120.dp)
private val ACC_MEDIUM_BOX = DpSize(240.dp, 120.dp)
private val ACC_STANDARD_BOX = DpSize(240.dp, 200.dp)
private val ACC_EXPANDED_BOX = DpSize(320.dp, 260.dp)

internal object AccountWidgetSnapshotFetcher : KoinComponent {
    private val appValues: AppValues by inject()
    private val dgtuClient: DGTUAccountClient by inject()
    private val sfeduClient: SfeduGradeClient by inject()
    private val rksiClient: RKSIAccountClient by inject()

    fun isSupported(institutionId: String?): Boolean =
        institutionId != null && ACCOUNT_SUPPORTED_INSTITUTIONS.any { it.id == institutionId.lowercase() }

    fun isAuthorized(institutionId: String): Boolean = when (institutionId.lowercase()) {
        "dgtu" -> !appValues.dgtuToken.get().isNullOrBlank()
        "sfedu", "sfedu_ifispn" -> !appValues.sfeduAccountPrefs(institutionId).gradeToken.get().isNullOrBlank()
        "rksi" -> !appValues.rksiCookies.get().isNullOrBlank() ||
            (!appValues.rksiLogin.get().isNullOrBlank() && !appValues.rksiPassword.get().isNullOrBlank())
        else -> false
    }

    fun getAccountPreviewLabel(institutionId: String): String? {
        val snap = appValues.getAccountWidgetSnapshot(institutionId)
        if (snap != null) {
            val parts = listOfNotNull(
                snap.studentName?.takeIf { it.isNotBlank() },
                snap.groupName?.takeIf { it.isNotBlank() }
            )
            if (parts.isNotEmpty()) return parts.joinToString(" · ")
        }
        return when (institutionId.lowercase()) {
            "sfedu", "sfedu_ifispn" -> {
                val prefs = appValues.sfeduAccountPrefs(institutionId)
                listOfNotNull(
                    prefs.studentName.get()?.takeIf { it.isNotBlank() },
                    prefs.studentGroup.get()?.takeIf { it.isNotBlank() }
                ).joinToString(" · ").takeIf { it.isNotBlank() }
            }
            else -> null
        }
    }

    suspend fun refresh(institutionId: String): AccountWidgetSnapshot? = withContext(IO) {
        when (institutionId.lowercase()) {
            "dgtu" -> refreshDgtu()
            "sfedu" -> refreshSfedu("sfedu", "ЮФУ (Мехмат)")
            "sfedu_ifispn" -> refreshSfedu("sfedu_ifispn", "ЮФУ (ИФиСПН)")
            "rksi" -> refreshRksi()
            else -> null
        }
    }

    private suspend fun refreshDgtu(): AccountWidgetSnapshot? {
        val token = appValues.dgtuToken.get()?.takeIf { it.isNotBlank() } ?: return null
        val studentId = appValues.dgtuStudentId.get()
        return try {
            coroutineScope {
                val infoDeferred = async {
                    if (studentId != null) runCatching { dgtuClient.getStudentInfo(token, studentId).data }.getOrNull()
                    else null
                }
                val statDeferred = async {
                    if (studentId != null) runCatching { dgtuClient.getMarksCount(token, studentId).data }.getOrNull()
                    else null
                }
                val eventsDeferred = async {
                    runCatching { dgtuClient.getEvents(token).data }.getOrNull().orEmpty()
                }
                val unreadDeferred = async {
                    runCatching { dgtuClient.getUnreadMessagesId(token)._data?.messagesIDs }.getOrNull().orEmpty()
                }

                val info = infoDeferred.await()
                val stat = statDeferred.await()
                val rawEvents = eventsDeferred.await()
                val unread = unreadDeferred.await()

                val today = currentLocalDate()
                val upcomingEvents = rawEvents
                    .filter { !it.isDelete && !it.isArchive && it.dateStart.date >= today }
                    .sortedBy { it.dateStart }

                val studentName = info?.let {
                    listOf(it.surname, it.name).filter { p -> p.isNotBlank() }.joinToString(" ").ifBlank { it.fullName }
                }
                val groupName = info?.group?.item1?.takeIf { it.isNotBlank() }
                val avgText = stat?.takeIf { it.count > 0 }?.let { st ->
                    val rawAvg = st.markCountStatistic.sumOf { it.mark * it.count } / st.count.toFloat()
                    (round(rawAvg * 100f) / 100f).toString()
                }
                val badge = when {
                    unread.isNotEmpty() -> "Писем: ${unread.size}"
                    upcomingEvents.isNotEmpty() -> "Событий: ${upcomingEvents.size}"
                    else -> null
                }
                val items = upcomingEvents.take(4).map { ev ->
                    val day = ev.dateStart.date.dayOfMonth.toString().padStart(2, '0')
                    val month = ev.dateStart.date.monthNumber.toString().padStart(2, '0')
                    AccountWidgetItem(
                        title = ev.name,
                        subtitle = ev.place?.takeIf { it.isNotBlank() } ?: ev.aud?.takeIf { it.isNotBlank() },
                        value = "$day.$month",
                        deepLink = AccountLaunchTarget.buildUri("dgtu", "event", ev.eventId.toString())
                    )
                }

                val primaryDeepLink = when {
                    avgText != null -> AccountLaunchTarget.buildUri("dgtu", "zachbook")
                    unread.isNotEmpty() -> AccountLaunchTarget.buildUri("dgtu", "mail")
                    else -> AccountLaunchTarget.buildUri("dgtu", "events")
                }

                AccountWidgetSnapshot(
                    institutionId = "dgtu",
                    institutionName = "ДГТУ",
                    studentName = studentName,
                    groupName = groupName,
                    primaryLabel = if (avgText != null) "Средний балл" else "События",
                    primaryValue = avgText ?: upcomingEvents.size.toString(),
                    secondaryBadge = badge,
                    primaryDeepLink = primaryDeepLink,
                    items = items
                ).also { appValues.saveAccountWidgetSnapshot(it) }
            }
        } catch (e: Exception) {
            Auditor.debug(buildTag(LogScope.WIDGET, LogCat.NET), "Ошибка обновления виджета ЛК ДГТУ: ${e.message}")
            null
        }
    }

    private suspend fun refreshSfedu(institutionId: String, institutionName: String): AccountWidgetSnapshot? {
        val prefs = appValues.sfeduAccountPrefs(institutionId)
        val token = prefs.gradeToken.get()?.takeIf { it.isNotBlank() } ?: return null
        return try {
            coroutineScope {
                val dataDeferred = async { sfeduClient.getStudentData(token) }
                val semestersDeferred = async { runCatching { sfeduClient.getSemesters(token) }.getOrNull().orEmpty() }
                val profileDeferred = async {
                    if (prefs.studentName.get().isNullOrBlank()) {
                        runCatching { sfeduClient.fetchProfileByToken(token) }.getOrNull()
                    } else null
                }

                val data = dataDeferred.await()
                val semesters = semestersDeferred.await()
                val fetchedProfile = profileDeferred.await()
                if (fetchedProfile != null) {
                    fetchedProfile.fullName.takeIf { it.isNotBlank() }?.let { prefs.studentName.set(it) }
                    fetchedProfile.group?.takeIf { it.isNotBlank() }?.let { prefs.studentGroup.set(it) }
                }

                val visible = data.Disciplines.filter { !it.Hidden && !it.WasRemoved }
                val rated = visible.filter { it.Rate > 0 }
                val avgRate = if (rated.isNotEmpty()) {
                    val avg = rated.sumOf { it.Rate }.toDouble() / rated.size
                    (round(avg * 10.0) / 10.0).toString()
                } else null
                val semName = visible.firstOrNull()?.SemesterID?.let { semId ->
                    semesters.values.firstOrNull { it.ID == semId }?.let { sem ->
                        val seasonRu = when (sem.Season.lowercase()) {
                            "autumn" -> "Осень"
                            "spring" -> "Весна"
                            else -> sem.Season
                        }
                        val yr = sem.CalendarYear.takeIf { it > 0 } ?: sem.Year.takeIf { it > 0 }
                        listOfNotNull(seasonRu.takeIf { it.isNotBlank() }, yr?.toString()).joinToString(" ").ifBlank { null }
                    }
                }

                val items = visible
                    .sortedByDescending { it.Rate }
                    .take(5)
                    .map { d ->
                        val teacher = listOf(
                            d.LastName,
                            d.FirstName.firstOrNull()?.let { "$it." },
                            d.SecondName.firstOrNull()?.let { "$it." }
                        ).filterNotNull().filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() }
                        AccountWidgetItem(
                            title = d.SubjectName,
                            subtitle = teacher ?: d.Type.takeIf { it.isNotBlank() },
                            value = "${d.Rate}",
                            deepLink = AccountLaunchTarget.buildUri(institutionId, "discipline", d.ID.toString())
                        )
                    }

                AccountWidgetSnapshot(
                    institutionId = institutionId,
                    institutionName = institutionName,
                    studentName = prefs.studentName.get()?.takeIf { it.isNotBlank() },
                    groupName = prefs.studentGroup.get()?.takeIf { it.isNotBlank() },
                    primaryLabel = "Средний балл БРС",
                    primaryValue = avgRate ?: "—",
                    secondaryBadge = semName,
                    primaryDeepLink = AccountLaunchTarget.buildUri(institutionId, "grades"),
                    items = items
                ).also { appValues.saveAccountWidgetSnapshot(it) }
            }
        } catch (e: Exception) {
            Auditor.debug(buildTag(LogScope.WIDGET, LogCat.NET), "Ошибка обновления виджета ЛК $institutionName: ${e.message}")
            null
        }
    }

    private suspend fun refreshRksi(): AccountWidgetSnapshot? {
        val savedCookies = appValues.rksiCookies.get()
        if (!savedCookies.isNullOrBlank()) {
            rksiClient.sessionCookies = savedCookies.split(";;").filter { it.isNotBlank() }
        } else {
            val login = appValues.rksiLogin.get()
            val pass = appValues.rksiPassword.get()
            if (login.isNullOrBlank() || pass.isNullOrBlank()) return null
            if (!runCatching { rksiClient.login(login, pass) }.getOrDefault(false)) return null
            appValues.rksiCookies.set(rksiClient.sessionCookies.joinToString(";;"))
        }

        suspend fun <T> withRetry(block: suspend () -> T): T = try {
            block()
        } catch (_: RksiSessionExpiredException) {
            val login = appValues.rksiLogin.get()
            val pass = appValues.rksiPassword.get()
            if (!login.isNullOrBlank() && !pass.isNullOrBlank() && rksiClient.login(login, pass)) {
                appValues.rksiCookies.set(rksiClient.sessionCookies.joinToString(";;"))
                block()
            } else {
                throw RksiSessionExpiredException()
            }
        }

        return try {
            coroutineScope {
                val profDeferred = async { runCatching { withRetry { rksiClient.getProfile() } }.getOrNull() }
                val enqDeferred = async { runCatching { withRetry { rksiClient.getEnquiries().first } }.getOrNull().orEmpty() }
                val reAttDeferred = async { runCatching { withRetry { rksiClient.getReAttestations() } }.getOrNull().orEmpty() }

                val prof = profDeferred.await()
                val enquiries = enqDeferred.await()
                val reAtts = reAttDeferred.await()

                val studentName = prof?.let {
                    listOf(it.surname, it.name).filter { p -> p.isNotBlank() }.joinToString(" ").ifBlank { it.fullName }
                }
                val groupName = prof?.group?.takeIf { it.isNotBlank() }

                val primaryLabel: String
                val primaryValue: String
                val badge: String?
                if (reAtts.isNotEmpty()) {
                    primaryLabel = "Пересдачи"
                    primaryValue = reAtts.size.toString()
                    badge = if (enquiries.isNotEmpty()) "Справок: ${enquiries.size}" else null
                } else {
                    primaryLabel = "Справки"
                    primaryValue = enquiries.size.toString()
                    badge = "Долгов: 0"
                }

                val items = buildList {
                    reAtts.take(3).forEach { r ->
                        add(
                            AccountWidgetItem(
                                title = r.discipline,
                                subtitle = r.teacher.takeIf { it.isNotBlank() },
                                value = r.deadlineDate.takeIf { it.isNotBlank() },
                                deepLink = AccountLaunchTarget.buildUri("rksi", "reattestations")
                            )
                        )
                    }
                    if (size < 4) {
                        enquiries.take(4 - size).forEach { e ->
                            add(
                                AccountWidgetItem(
                                    title = e.title,
                                    subtitle = e.pickupLocation.takeIf { it.isNotBlank() } ?: e.orderDate.takeIf { it.isNotBlank() },
                                    value = e.status.takeIf { it.isNotBlank() },
                                    deepLink = AccountLaunchTarget.buildUri("rksi", "enquiries")
                                )
                            )
                        }
                    }
                }

                val primaryDeepLink = if (reAtts.isNotEmpty()) {
                    AccountLaunchTarget.buildUri("rksi", "reattestations")
                } else {
                    AccountLaunchTarget.buildUri("rksi", "enquiries")
                }

                AccountWidgetSnapshot(
                    institutionId = "rksi",
                    institutionName = "РКСИ",
                    studentName = studentName,
                    groupName = groupName,
                    primaryLabel = primaryLabel,
                    primaryValue = primaryValue,
                    secondaryBadge = badge,
                    primaryDeepLink = primaryDeepLink,
                    items = items
                ).also { appValues.saveAccountWidgetSnapshot(it) }
            }
        } catch (e: Exception) {
            Auditor.debug(buildTag(LogScope.WIDGET, LogCat.NET), "Ошибка обновления виджета ЛК РКСИ: ${e.message}")
            null
        }
    }
}

class AccountWidget : GlanceAppWidget(), KoinComponent {
    private val settings: AppValues by inject()
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(ACC_MINI_STRIP, ACC_WIDE_STRIP, ACC_COMPACT_BOX, ACC_MEDIUM_BOX, ACC_STANDARD_BOX, ACC_EXPANDED_BOX)
    )

    companion object {
        val instance by lazy { AccountWidget() }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val themeType = settings.themeType.get()
        val themeStyle = settings.themeStyle.get()
        val themeColor = settings.themeColor.get()

        val prefs = getAppWidgetState(context, stateDefinition, id) as Preferences
        val configuredInst = prefs[stringPreferencesKey(ACCOUNT_INSTITUTION_KEY)]
            ?.lowercase()
            ?.takeIf { AccountWidgetSnapshotFetcher.isSupported(it) }
        val forceRefresh = prefs[booleanPreferencesKey(FORCE_ACCOUNT_REFRESH_KEY)] == true
        val skipNetwork = prefs[booleanPreferencesKey(SKIP_ACCOUNT_NETWORK_KEY)] == true

        if (forceRefresh || skipNetwork) {
            try {
                updateAppWidgetState(context, id) {
                    if (forceRefresh) it[booleanPreferencesKey(FORCE_ACCOUNT_REFRESH_KEY)] = false
                    if (skipNetwork) it[booleanPreferencesKey(SKIP_ACCOUNT_NETWORK_KEY)] = false
                }
            } catch (_: Exception) {}
        }

        // Виджет ЛК всегда привязан к вузу из настроек конкретного виджета, а не к активному вузу в приложении
        val activeInstId = configuredInst
        val isAuthorized = activeInstId != null && AccountWidgetSnapshotFetcher.isAuthorized(activeInstId)

        var snapshot = activeInstId?.let { settings.getAccountWidgetSnapshot(it) }
        if (!skipNetwork && activeInstId != null && isAuthorized && (forceRefresh || snapshot == null)) {
            snapshot = AccountWidgetSnapshotFetcher.refresh(activeInstId) ?: snapshot
        }

        provideContent {
            val localContext = LocalContext.current
            GlanceTheme(
                resolveGlanceTheme(localContext, themeType, themeStyle, themeColor)
            ) {
                AccountWidgetContent(
                    institutionId = activeInstId,
                    isAuthorized = isAuthorized,
                    snapshot = snapshot,
                    glanceId = id
                )
            }
        }
    }
}

private fun buildAccountConfigureAction(context: Context, glanceId: GlanceId?): Action {
    val rawId = glanceId?.let { (it as? AppWidgetId)?.appWidgetId }
    val intent = Intent(context, AccountWidgetConfigurationActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        data = Uri.parse("whatschedule://widget/account/configure/${rawId ?: 0}")
        putExtra(EXTRA_ACCOUNT_WIDGET_RECONFIGURE, true)
        if (rawId != null) {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, rawId)
        }
    }
    return actionStartActivity(intent)
}

private fun buildOpenAccountAction(
    context: Context,
    institutionId: String?,
    deepLink: String? = null
): Action {
    val resolvedUri = deepLink?.takeIf { it.isNotBlank() }
        ?: institutionId?.let { AccountLaunchTarget.buildUri(it) }
    val intent = Intent(context, ScheduleActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        putExtra(NotificationHelper.EXTRA_TARGET_SCREEN, NotificationHelper.SCREEN_NOTIFICATIONS)
        if (institutionId != null) {
            putExtra(NotificationHelper.EXTRA_INSTITUTION_ID, institutionId)
        }
        if (resolvedUri != null) {
            action = Intent.ACTION_VIEW
            data = Uri.parse(resolvedUri)
            putExtra(NotificationHelper.EXTRA_DEEP_LINK, resolvedUri)
        }
    }
    return actionStartActivity(intent)
}

@SuppressLint("RestrictedApi")
@Composable
private fun AccountWidgetContent(
    institutionId: String?,
    isAuthorized: Boolean,
    snapshot: AccountWidgetSnapshot?,
    glanceId: GlanceId
) {
    val context = LocalContext.current
    val size = LocalSize.current
    val isStrip = size.height < 115.dp
    val isNarrow = size.width < 235.dp
    val isCompactHeight = size.height < 195.dp
    val instMeta = ACCOUNT_SUPPORTED_INSTITUTIONS.firstOrNull { it.id == institutionId }

    if (institutionId == null || !isAuthorized || snapshot == null) {
        val action = if (institutionId == null) {
            buildAccountConfigureAction(context, glanceId)
        } else {
            buildOpenAccountAction(context, institutionId)
        }
        val title = when {
            institutionId == null -> "Виджет ЛК"
            !isAuthorized -> "ЛК ${instMeta?.shortName ?: ""}".trim()
            else -> instMeta?.shortName ?: "Личный кабинет"
        }
        val subtitle = when {
            institutionId == null -> "Нажмите для выбора вуза"
            !isAuthorized -> "Нажмите, чтобы войти в аккаунт"
            else -> "Нет данных — нажмите, чтобы обновить"
        }

        if (isStrip) {
            Row(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .appWidgetBackground()
                    .cornerRadius(22.dp)
                    .background(GlanceTheme.colors.widgetBackground)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .clickable(action)
                ) {
                    Text(
                        text = title,
                        style = TextStyle(
                            color = GlanceTheme.colors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                    Text(
                        text = subtitle,
                        style = TextStyle(
                            color = GlanceTheme.colors.onBackground,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }
                if (institutionId != null && isAuthorized) {
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    WidgetHeaderButton(
                        iconRes = R.drawable.ic_widget_refresh,
                        contentDescription = "Обновить",
                        action = actionRunCallback<RefreshAccountWidgetActionCallback>(),
                        compact = true
                    )
                }
            }
            return
        }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(24.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = TextStyle(
                        color = GlanceTheme.colors.primary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                WidgetHeaderButton(
                    iconRes = R.drawable.ic_widget_settings,
                    contentDescription = "Настроить виджет",
                    action = buildAccountConfigureAction(context, glanceId),
                    compact = true
                )
            }
            Spacer(modifier = GlanceModifier.defaultWeight())
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .cornerRadius(16.dp)
                    .clickable(action)
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (size.height >= 165.dp) {
                    Image(
                        provider = ImageProvider(R.drawable.il_totoro_friends),
                        contentDescription = null,
                        modifier = GlanceModifier.size(64.dp)
                    )
                    Spacer(modifier = GlanceModifier.height(6.dp))
                }
                Text(
                    text = subtitle,
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    ),
                    maxLines = 2
                )
            }
            Spacer(modifier = GlanceModifier.defaultWeight())
        }
        return
    }

    val openAccountAction = buildOpenAccountAction(context, snapshot.institutionId)
    val openPrimaryAction = buildOpenAccountAction(context, snapshot.institutionId, snapshot.primaryDeepLink)
    val openStripAction = buildOpenAccountAction(
        context,
        snapshot.institutionId,
        snapshot.items.firstOrNull()?.deepLink ?: snapshot.primaryDeepLink
    )
    val configureAction = buildAccountConfigureAction(context, glanceId)

    if (isStrip) {
        val metricText = listOfNotNull(snapshot.primaryLabel, snapshot.primaryValue).joinToString(": ")
            .ifBlank { snapshot.institutionName }
        val firstItem = snapshot.items.firstOrNull()
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(22.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(if (isNarrow) openPrimaryAction else openStripAction),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!isNarrow && !snapshot.primaryValue.isNullOrBlank()) {
                    Column(
                        modifier = GlanceModifier
                            .cornerRadius(12.dp)
                            .background(GlanceTheme.colors.primary)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = snapshot.institutionName,
                            style = TextStyle(
                                color = GlanceTheme.colors.onPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1
                        )
                        Text(
                            text = snapshot.primaryValue.orEmpty(),
                            style = TextStyle(
                                color = GlanceTheme.colors.onPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    }
                    Spacer(modifier = GlanceModifier.width(10.dp))
                } else {
                    Box(
                        modifier = GlanceModifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .cornerRadius(4.dp)
                            .background(GlanceTheme.colors.primary)
                    ) {}
                    Spacer(modifier = GlanceModifier.width(8.dp))
                }

                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = if (isNarrow) "${snapshot.institutionName} • $metricText" else (firstItem?.title ?: metricText),
                        style = TextStyle(
                            color = GlanceTheme.colors.onBackground,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                    val sub = if (isNarrow) {
                        firstItem?.title ?: snapshot.groupName ?: snapshot.studentName
                    } else {
                        firstItem?.let {
                            listOfNotNull(it.subtitle, it.value).joinToString(" • ").ifBlank { null }
                        } ?: snapshot.secondaryBadge ?: snapshot.studentName
                    }
                    if (!sub.isNullOrBlank()) {
                        Text(
                            text = sub,
                            style = TextStyle(
                                color = GlanceTheme.colors.secondary,
                                fontSize = 11.sp
                            ),
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = GlanceModifier.width(6.dp))
            WidgetHeaderButton(
                iconRes = R.drawable.ic_widget_refresh,
                contentDescription = "Обновить",
                action = actionRunCallback<RefreshAccountWidgetActionCallback>(),
                compact = true
            )
        }
        return
    }

    val outerPadding = if (isNarrow || isCompactHeight) 10.dp else 14.dp
    val showSettingsButton = size.width >= 250.dp

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(outerPadding)
    ) {
        // Шапка (не кликабельна как ссылка — активны кнопки и карточки)
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                val titleText = listOfNotNull(snapshot.institutionName, snapshot.groupName)
                    .joinToString(" · ")
                    .ifBlank { snapshot.institutionName }
                Text(
                    text = titleText,
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = if (isNarrow) 14.sp else 16.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
                if (!snapshot.studentName.isNullOrBlank() && (!isNarrow || !isCompactHeight)) {
                    Text(
                        text = snapshot.studentName.orEmpty(),
                        style = TextStyle(
                            color = GlanceTheme.colors.primary,
                            fontSize = if (isNarrow) 11.sp else 12.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showSettingsButton) {
                    WidgetHeaderButton(
                        iconRes = R.drawable.ic_widget_settings,
                        contentDescription = "Настроить виджет",
                        action = configureAction,
                        compact = isCompactHeight
                    )
                    Spacer(modifier = GlanceModifier.width(4.dp))
                }
                WidgetHeaderButton(
                    iconRes = R.drawable.ic_widget_refresh,
                    contentDescription = "Обновить данные ЛК",
                    action = actionRunCallback<RefreshAccountWidgetActionCallback>(),
                    compact = isNarrow || isCompactHeight
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(if (isCompactHeight) 8.dp else 10.dp))

        // Карточка главной метрики
        if (!snapshot.primaryValue.isNullOrBlank()) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .cornerRadius(16.dp)
                    .background(GlanceTheme.colors.primaryContainer)
                    .clickable(openPrimaryAction)
                    .padding(horizontal = 12.dp, vertical = if (isCompactHeight) 8.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = snapshot.primaryLabel ?: "Статус",
                        style = TextStyle(
                            color = GlanceTheme.colors.onPrimaryContainer,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                    if (!snapshot.secondaryBadge.isNullOrBlank() && !isNarrow) {
                        Text(
                            text = snapshot.secondaryBadge.orEmpty(),
                            style = TextStyle(
                                color = ColorProvider(GlanceTheme.colors.onPrimaryContainer.getColor(context).copy(alpha = 0.78f)),
                                fontSize = 11.sp
                            ),
                            maxLines = 1
                        )
                    }
                }
                Text(
                    text = snapshot.primaryValue.orEmpty(),
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimaryContainer,
                        fontSize = if (isNarrow) 18.sp else 22.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
            }
            Spacer(modifier = GlanceModifier.height(6.dp))
        }

        if (snapshot.items.isEmpty()) {
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(14.dp)
                    .background(ColorProvider(GlanceTheme.colors.secondaryContainer.getColor(context).copy(alpha = 0.65f)))
                    .clickable(openAccountAction)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Открыть личный кабинет",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSecondaryContainer,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1
                )
            }
        } else {
            LazyColumn(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(14.dp)
            ) {
                items(snapshot.items) { item ->
                    Column {
                        Row(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .cornerRadius(13.dp)
                                .background(ColorProvider(GlanceTheme.colors.secondaryContainer.getColor(context).copy(alpha = 0.72f)))
                                .clickable(
                                    buildOpenAccountAction(
                                        context,
                                        snapshot.institutionId,
                                        item.deepLink ?: snapshot.primaryDeepLink
                                    )
                                )
                                .padding(horizontal = 10.dp, vertical = if (isCompactHeight) 7.dp else 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = GlanceModifier.defaultWeight()) {
                                Text(
                                    text = item.title,
                                    style = TextStyle(
                                        color = GlanceTheme.colors.onSecondaryContainer,
                                        fontSize = if (isNarrow) 12.sp else 13.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    maxLines = 1
                                )
                                if (!item.subtitle.isNullOrBlank() && !isNarrow) {
                                    Text(
                                        text = item.subtitle.orEmpty(),
                                        style = TextStyle(
                                            color = GlanceTheme.colors.secondary,
                                            fontSize = 11.sp
                                        ),
                                        maxLines = 1
                                    )
                                }
                            }
                            if (!item.value.isNullOrBlank()) {
                                Spacer(modifier = GlanceModifier.width(8.dp))
                                Box(
                                    modifier = GlanceModifier
                                        .cornerRadius(8.dp)
                                        .background(GlanceTheme.colors.primary)
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = item.value.orEmpty(),
                                        style = TextStyle(
                                            color = GlanceTheme.colors.onPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Spacer(modifier = GlanceModifier.height(6.dp))
                    }
                }
            }
        }
    }
}

class RefreshAccountWidgetActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        Auditor.debug(buildTag(LogScope.WIDGET, LogCat.NET), "Обновление виджета ЛК")
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[booleanPreferencesKey(FORCE_ACCOUNT_REFRESH_KEY)] = true
        }
        val widgetId = (glanceId as? AppWidgetId)?.appWidgetId
        if (widgetId != null) {
            AccountWidget.instance.pushWidgetUpdate(context, widgetId)
        } else {
            AccountWidget.instance.update(context, glanceId)
        }
    }
}

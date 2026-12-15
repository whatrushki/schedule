package app.what.schedule.features.widget

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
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
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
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
import androidx.glance.material3.ColorProviders
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.what.domain.models.DaySchedule
import app.what.domain.models.Lesson
import app.what.domain.models.LessonState
import app.what.domain.models.LessonType
import app.what.domain.models.OneTimeUnit
import app.what.domain.models.ScheduleResponse
import app.what.domain.models.ScheduleSearch
import app.what.domain.repositories.ScheduleRepository
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.currentLocalDate
import app.what.schedule.R
import app.what.schedule.ScheduleActivity
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.local.settings.SubgroupPreference
import app.what.schedule.data.local.settings.ThemeType
import app.what.schedule.data.remote.utils.formatTime
import app.what.schedule.notifications.NotificationHelper
import app.what.schedule.ui.theme.getAppColorScheme
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.Json
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.time.LocalTime as JavaLocalTime
import java.util.Locale

class ScheduleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget
        get() = ScheduleWidget.instance
}

internal const val DAY_INDEX_KEY = "day_index"
internal const val SELECTED_DATE_KEY = "selected_date"
internal const val SEARCH_KEY = "search"
internal const val INSTITUTION_ID_KEY = "institution_id"
internal const val LAST_DATE_KEY = "last_date"
internal const val FORCE_REFRESH_KEY = "force_refresh"

private val TARGET_DATE_PARAM = ActionParameters.Key<String>("target_date")

private val MINI_STRIP = DpSize(110.dp, 48.dp)
private val WIDE_STRIP = DpSize(230.dp, 48.dp)
private val COMPACT_BOX = DpSize(150.dp, 120.dp)
private val MEDIUM_BOX = DpSize(240.dp, 120.dp)
private val STANDARD_BOX = DpSize(240.dp, 200.dp)
private val EXPANDED_BOX = DpSize(320.dp, 260.dp)

class ScheduleWidget : GlanceAppWidget(), KoinComponent {
    private val settings: AppValues by inject()
    private val scheduleRepository: ScheduleRepository by inject()
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(MINI_STRIP, WIDE_STRIP, COMPACT_BOX, MEDIUM_BOX, STANDARD_BOX, EXPANDED_BOX)
    )

    companion object {
        /** Shared instance to avoid re-creating KoinComponent on every callback. */
        val instance by lazy { ScheduleWidget() }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val themeType = settings.themeType.get()
        val themeStyle = settings.themeStyle.get()
        val themeColor = settings.themeColor.get()
        val defaultSubgroup = settings.defaultSubgroup.get() ?: SubgroupPreference.All
        val showCancelled = settings.showCancelledLessons.get() ?: true

        val prefs = getAppWidgetState(context, stateDefinition, id) as Preferences
        val search = prefs[stringPreferencesKey(SEARCH_KEY)]
        val savedInstitutionId = prefs[stringPreferencesKey(INSTITUTION_ID_KEY)]
        val lastDate = prefs[stringPreferencesKey(LAST_DATE_KEY)]
        val forceRefresh = prefs[booleanPreferencesKey(FORCE_REFRESH_KEY)] == true
        val todayStr = currentLocalDate().toString()

        if (lastDate != todayStr || forceRefresh) {
            try {
                updateAppWidgetState(context, id) { currentPrefs ->
                    if (lastDate != todayStr) {
                        currentPrefs[stringPreferencesKey(LAST_DATE_KEY)] = todayStr
                        currentPrefs.remove(stringPreferencesKey(SELECTED_DATE_KEY))
                        currentPrefs[intPreferencesKey(DAY_INDEX_KEY)] = 0
                    }
                    if (forceRefresh) {
                        currentPrefs[booleanPreferencesKey(FORCE_REFRESH_KEY)] = false
                    }
                }
            } catch (_: Exception) {
            }
        }

        val targetSearch: ScheduleSearch? = search?.let {
            try {
                val decoded = Json.decodeFromString<ScheduleSearch>(it)
                if (decoded.institutionId == null && savedInstitutionId != null) {
                    decoded.copy(institutionId = savedInstitutionId)
                } else {
                    decoded
                }
            } catch (_: Exception) {
                null
            }
        }

        val schedule: ScheduleResponse = if (targetSearch == null) {
            ScheduleResponse.Empty
        } else {
            try {
                val useCache = !forceRefresh
                val result = withContext(IO) {
                    scheduleRepository.getSchedule(
                        targetSearch,
                        useCache = useCache,
                        requiresData = true
                    )
                }
                if (result is ScheduleResponse.Empty && targetSearch.name.isNotBlank() && targetSearch.name != targetSearch.id) {
                    val nameSearch = when (targetSearch) {
                        is ScheduleSearch.Group -> targetSearch.copy(id = targetSearch.name)
                        is ScheduleSearch.Teacher -> targetSearch.copy(id = targetSearch.name)
                    }
                    withContext(IO) {
                        scheduleRepository.getSchedule(
                            nameSearch,
                            useCache = useCache,
                            requiresData = true
                        )
                    }
                } else {
                    result
                }
            } catch (e: Exception) {
                val widgetTag = buildTag(LogScope.WIDGET, LogCat.UI)
                Auditor.debug(widgetTag, "Ошибка загрузки расписания для виджета: ${e.message}")
                ScheduleResponse.Error(
                    cachedSchedules = null,
                    lastModified = null,
                    exception = e
                )
            }
        }

        fun filterSchedules(list: List<DaySchedule>): List<DaySchedule> {
            if (showCancelled) return list
            return list.map { day ->
                day.copy(lessons = day.lessons.filter { it.state != LessonState.REMOVED })
            }
        }

        val javaNow = JavaLocalTime.now()
        val currentTime = LocalTime(javaNow.hour, javaNow.minute)

        provideContent {
            val localContext = LocalContext.current
            GlanceTheme(
                resolveGlanceTheme(localContext, themeType, themeStyle, themeColor)
            ) {
                val selectedDateStr = currentState(stringPreferencesKey(SELECTED_DATE_KEY))
                when (schedule) {
                    is ScheduleResponse.Available -> WidgetContent(
                        schedule = filterSchedules(schedule.schedules),
                        selectedDateStr = selectedDateStr,
                        search = targetSearch,
                        subgroupPreference = defaultSubgroup,
                        currentTime = currentTime,
                        glanceId = id
                    )

                    is ScheduleResponse.Error -> {
                        val cached = schedule.cachedSchedules
                        if (!cached.isNullOrEmpty()) {
                            WidgetContent(
                                schedule = filterSchedules(cached),
                                selectedDateStr = selectedDateStr,
                                search = targetSearch,
                                subgroupPreference = defaultSubgroup,
                                currentTime = currentTime,
                                glanceId = id
                            )
                        } else {
                            WidgetErrorContent(
                                message = schedule.exception.message ?: "Неизвестная ошибка",
                                glanceId = id
                            )
                        }
                    }

                    else -> WidgetEmptyContent(
                        isConfigured = targetSearch != null,
                        search = targetSearch,
                        glanceId = id
                    )
                }
            }
        }
    }
}

private fun buildConfigureAction(context: Context, glanceId: GlanceId?): Action {
    val rawId = glanceId?.let { (it as? AppWidgetId)?.appWidgetId }
    val intent = Intent(context, ScheduleWidgetConfigurationActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        data = Uri.parse("whatschedule://widget/schedule/configure/${rawId ?: 0}")
        if (rawId != null) {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, rawId)
        }
    }
    return actionStartActivity(intent)
}

private fun buildOpenAppAction(
    context: Context,
    search: ScheduleSearch?,
    targetDate: String? = null
): Action {
    val intent = Intent(context, ScheduleActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        if (search != null) {
            putExtra(NotificationHelper.EXTRA_TARGET_SCREEN, NotificationHelper.SCREEN_SCHEDULE)
            putExtra(NotificationHelper.EXTRA_SEARCH_ID, search.id)
            putExtra(NotificationHelper.EXTRA_SEARCH_NAME, search.name)
            putExtra(
                NotificationHelper.EXTRA_SEARCH_TYPE,
                if (search is ScheduleSearch.Teacher) "teacher" else "group"
            )
            if (search.institutionId != null) {
                putExtra(NotificationHelper.EXTRA_INSTITUTION_ID, search.institutionId)
            }
            if (targetDate != null) {
                putExtra(NotificationHelper.EXTRA_TARGET_DATE, targetDate)
            }
        }
    }
    return actionStartActivity(intent)
}

@Composable
fun WidgetErrorContent(message: String, glanceId: GlanceId? = null) {
    val context = LocalContext.current
    val size = LocalSize.current
    val isStrip = size.height < 115.dp

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(if (isStrip) 12.dp else 16.dp)
            .clickable(buildConfigureAction(context, glanceId)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Не удалось загрузить расписание",
            style = TextStyle(
                color = GlanceTheme.colors.onBackground,
                fontSize = if (isStrip) 13.sp else 14.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            ),
            maxLines = 1
        )
        Spacer(modifier = GlanceModifier.height(4.dp))
        Text(
            text = if (isStrip) "Нажмите для настройки" else "$message\nНажмите для повторной настройки",
            style = TextStyle(
                color = GlanceTheme.colors.secondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            ),
            maxLines = if (isStrip) 1 else 3
        )
    }
}

@Composable
fun WidgetEmptyContent(
    isConfigured: Boolean,
    search: ScheduleSearch? = null,
    glanceId: GlanceId? = null
) {
    val context = LocalContext.current
    val size = LocalSize.current
    val isStrip = size.height < 115.dp
    val clickAction = if (isConfigured) buildOpenAppAction(context, search) else buildConfigureAction(context, glanceId)

    if (isStrip) {
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(24.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(clickAction)
            ) {
                Text(
                    text = search?.name ?: "WHAT Расписание",
                    style = TextStyle(
                        color = GlanceTheme.colors.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
                Text(
                    text = if (isConfigured) "Расписание пока пусто" else "Нажмите, чтобы выбрать группу",
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1
                )
            }
            if (isConfigured) {
                Spacer(modifier = GlanceModifier.width(8.dp))
                WidgetHeaderButton(
                    iconRes = R.drawable.ic_widget_refresh,
                    contentDescription = "Обновить",
                    action = actionRunCallback<RefreshWidgetActionCallback>(),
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
            .padding(16.dp)
            .clickable(clickAction),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (size.height >= 165.dp) {
            Image(
                provider = ImageProvider(R.drawable.il_totoro_friends),
                contentDescription = "Empty",
                modifier = GlanceModifier.size(72.dp)
            )
            Spacer(modifier = GlanceModifier.height(8.dp))
        }
        Text(
            text = if (isConfigured) "Расписание пусто" else "Выбери группу для виджета",
            style = TextStyle(
                color = GlanceTheme.colors.onBackground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            ),
            maxLines = 2
        )
        Spacer(modifier = GlanceModifier.height(4.dp))
        Text(
            text = if (isConfigured) {
                "${search?.name ?: ""} • Открыть приложение".trim(' ', '•')
            } else {
                "Нажми для настройки"
            },
            style = TextStyle(
                color = GlanceTheme.colors.secondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            ),
            maxLines = 2
        )
    }
}

@SuppressLint("RestrictedApi")
@Composable
fun WidgetContent(
    schedule: List<DaySchedule>,
    selectedDateStr: String?,
    search: ScheduleSearch?,
    subgroupPreference: SubgroupPreference,
    currentTime: LocalTime,
    glanceId: GlanceId? = null
) {
    if (schedule.isEmpty()) {
        WidgetEmptyContent(isConfigured = true, search = search, glanceId = glanceId)
        return
    }

    val context = LocalContext.current
    val size = LocalSize.current
    val today = currentLocalDate()
    val todayIndex = schedule.indexOfFirst { it.date == today }

    val selectedIndex = selectedDateStr?.let { raw ->
        runCatching { LocalDate.parse(raw) }.getOrNull()?.let { targetDate ->
            schedule.indexOfFirst { it.date == targetDate }
        }
    } ?: -1

    val effectiveIndex = if (selectedIndex >= 0) {
        selectedIndex
    } else {
        if (todayIndex >= 0 && schedule[todayIndex].lessons.isNotEmpty()) {
            todayIndex
        } else {
            val upcoming = schedule.indexOfFirst { it.date >= today && it.lessons.isNotEmpty() }
            when {
                upcoming >= 0 -> upcoming
                todayIndex >= 0 -> todayIndex
                else -> schedule.indexOfFirst { it.lessons.isNotEmpty() }.coerceAtLeast(0)
            }
        }
    }

    val safeIndex = effectiveIndex.coerceIn(0, schedule.size - 1)
    val currentDay = schedule[safeIndex]

    // Компактный горизонтальный режим (2x1, 3x1, 4x1, 5x1): показываем ближайшую/текущую пару
    if (size.height < 115.dp) {
        StripWidgetLayout(
            schedule = schedule,
            today = today,
            currentTime = currentTime,
            search = search,
            subgroupPreference = subgroupPreference,
            isNarrow = size.width < 225.dp,
            context = context
        )
        return
    }

    val isNarrow = size.width < 235.dp
    val isCompactHeight = size.height < 195.dp
    val isExpanded = size.width >= 310.dp && size.height >= 240.dp
    val showSettingsButton = size.width >= 265.dp
    val outerPadding = when {
        isNarrow || isCompactHeight -> 10.dp
        else -> 14.dp
    }

    val openCurrentDayAction = buildOpenAppAction(context, search, currentDay.date.toString())
    val configureAction = buildConfigureAction(context, glanceId)
    val prevDate = schedule.getOrNull(safeIndex - 1)?.date?.toString()
    val nextDate = schedule.getOrNull(safeIndex + 1)?.date?.toString()
    val isToday = currentDay.date == today

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(outerPadding)
    ) {
        // Шапка виджета (не кликабельна как ссылка; активны только кнопки управления)
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = GlanceModifier.defaultWeight()
            ) {
                Text(
                    text = formatDayTitle(currentDay.date, today, compact = isNarrow),
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = if (isNarrow) 14.sp else 16.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
                if (search != null && (!isNarrow || !isCompactHeight)) {
                    Text(
                        text = search.name,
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

                if (!isNarrow) {
                    WidgetHeaderButton(
                        iconRes = R.drawable.ic_widget_refresh,
                        contentDescription = "Обновить расписание",
                        action = actionRunCallback<RefreshWidgetActionCallback>(),
                        compact = isCompactHeight
                    )
                    Spacer(modifier = GlanceModifier.width(4.dp))
                }

                WidgetHeaderButton(
                    iconRes = R.drawable.ic_widget_prev,
                    contentDescription = "Предыдущий день",
                    action = prevDate?.let {
                        actionRunCallback<SelectDateActionCallback>(actionParametersOf(TARGET_DATE_PARAM to it))
                    },
                    enabled = prevDate != null,
                    compact = isNarrow || isCompactHeight
                )

                Spacer(modifier = GlanceModifier.width(4.dp))

                WidgetHeaderButton(
                    iconRes = R.drawable.ic_widget_next,
                    contentDescription = "Следующий день",
                    action = nextDate?.let {
                        actionRunCallback<SelectDateActionCallback>(actionParametersOf(TARGET_DATE_PARAM to it))
                    },
                    enabled = nextDate != null,
                    compact = isNarrow || isCompactHeight
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(if (isCompactHeight) 8.dp else 10.dp))

        val sortedLessons = currentDay.lessons.sortedBy { it.startTime }
        if (sortedLessons.isEmpty()) {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(16.dp)
                    .clickable(openCurrentDayAction),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (!isCompactHeight && !isNarrow) {
                    Image(
                        provider = ImageProvider(R.drawable.il_totoro_friends),
                        contentDescription = "No lessons",
                        modifier = GlanceModifier.size(72.dp)
                    )
                    Spacer(modifier = GlanceModifier.height(6.dp))
                }
                Text(
                    text = "Пар нет — можно отдыхать",
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = if (isNarrow) 13.sp else 14.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    ),
                    maxLines = 2
                )
                if (search != null && isNarrow && isCompactHeight) {
                    Spacer(modifier = GlanceModifier.height(2.dp))
                    Text(
                        text = search.name,
                        style = TextStyle(
                            color = GlanceTheme.colors.secondary,
                            fontSize = 11.sp
                        ),
                        maxLines = 1
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(16.dp)
            ) {
                items(sortedLessons) { lesson ->
                    Column {
                        LessonCard(
                            lesson = lesson,
                            isOngoing = isToday && currentTime in lesson.startTime..lesson.endTime,
                            subgroupPreference = subgroupPreference,
                            isTeacherView = search is ScheduleSearch.Teacher,
                            isNarrow = isNarrow,
                            isCompact = isCompactHeight,
                            isExpanded = isExpanded,
                            onClick = openCurrentDayAction
                        )
                        Spacer(modifier = GlanceModifier.height(if (isNarrow || isCompactHeight) 6.dp else 8.dp))
                    }
                }
            }
        }
    }
}

@SuppressLint("RestrictedApi")
@Composable
private fun StripWidgetLayout(
    schedule: List<DaySchedule>,
    today: LocalDate,
    currentTime: LocalTime,
    search: ScheduleSearch?,
    subgroupPreference: SubgroupPreference,
    isNarrow: Boolean,
    context: Context
) {
    val upcoming = findNextRelevantLesson(schedule, today, currentTime)

    if (upcoming == null) {
        val openTodayAction = buildOpenAppAction(context, search, today.toString())
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(22.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(openTodayAction)
            ) {
                Text(
                    text = search?.name ?: "Расписание",
                    style = TextStyle(
                        color = GlanceTheme.colors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
                Text(
                    text = "Ближайших пар нет",
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1
                )
            }
            Spacer(modifier = GlanceModifier.width(8.dp))
            WidgetHeaderButton(
                iconRes = R.drawable.ic_widget_refresh,
                contentDescription = "Обновить",
                action = actionRunCallback<RefreshWidgetActionCallback>(),
                compact = true
            )
        }
        return
    }

    val (day, lesson) = upcoming
    val openLessonDayAction = buildOpenAppAction(context, search, day.date.toString())
    val unit = pickPreferredUnit(lesson, subgroupPreference)
    val subject = unit?.subject?.takeIf { it.isNotBlank() } ?: lesson.subject.ifEmpty { "Замена" }
    val isToday = day.date == today
    val isOngoing = isToday && currentTime in lesson.startTime..lesson.endTime
    val statusBadge = when {
        isOngoing -> "Сейчас"
        day.date == today -> "Далее"
        else -> formatDayTitle(day.date, today, compact = true)
    }

    val accentColor = resolveLessonAccentColor(lesson, isOngoing)
    val onAccentColor = resolveOnLessonAccentColor(lesson, isOngoing)

    if (isNarrow) {
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(20.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .clickable(openLessonDayAction),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = GlanceModifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .cornerRadius(4.dp)
                    .background(accentColor)
            ) {}

            Spacer(modifier = GlanceModifier.width(8.dp))

            Column(modifier = GlanceModifier.defaultWeight()) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${formatTime(lesson.startTime)}–${formatTime(lesson.endTime)}",
                        style = TextStyle(
                            color = accentColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                    Spacer(modifier = GlanceModifier.defaultWeight())
                    Text(
                        text = statusBadge,
                        style = TextStyle(
                            color = GlanceTheme.colors.secondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }

                Text(
                    text = subject,
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textDecoration = if (lesson.state == LessonState.REMOVED) TextDecoration.LineThrough else TextDecoration.None
                    ),
                    maxLines = 1
                )

                val place = buildPlaceText(unit)
                if (place != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            provider = ImageProvider(R.drawable.ic_widget_room),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(GlanceTheme.colors.secondary),
                            modifier = GlanceModifier.size(11.dp)
                        )
                        Spacer(modifier = GlanceModifier.width(3.dp))
                        Text(
                            text = place,
                            style = TextStyle(
                                color = GlanceTheme.colors.secondary,
                                fontSize = 11.sp
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
        return
    }

    // Широкий 4x1 / 5x1 формат: плашка времени + предмет + метаданные + обновление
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
                .clickable(openLessonDayAction),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = GlanceModifier
                    .cornerRadius(12.dp)
                    .background(accentColor)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = statusBadge,
                    style = TextStyle(
                        color = onAccentColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1
                )
                Text(
                    text = formatTime(lesson.startTime),
                    style = TextStyle(
                        color = onAccentColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
            }

            Spacer(modifier = GlanceModifier.width(10.dp))

            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = subject,
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        textDecoration = if (lesson.state == LessonState.REMOVED) TextDecoration.LineThrough else TextDecoration.None
                    ),
                    maxLines = 1
                )

                val person = extractPersonText(unit, search is ScheduleSearch.Teacher, search?.name)
                val place = buildPlaceText(unit)
                if (person != null || place != null) {
                    Spacer(modifier = GlanceModifier.height(2.dp))
                    UnitMetaRow(
                        person = person,
                        place = place,
                        color = GlanceTheme.colors.secondary,
                        compact = true
                    )
                }
            }
        }

        Spacer(modifier = GlanceModifier.width(8.dp))

        WidgetHeaderButton(
            iconRes = R.drawable.ic_widget_refresh,
            contentDescription = "Обновить расписание",
            action = actionRunCallback<RefreshWidgetActionCallback>(),
            compact = true
        )
    }
}

@SuppressLint("RestrictedApi")
@Composable
fun LessonCard(
    lesson: Lesson,
    isOngoing: Boolean = false,
    subgroupPreference: SubgroupPreference = SubgroupPreference.All,
    isTeacherView: Boolean = false,
    isNarrow: Boolean = false,
    isCompact: Boolean = false,
    isExpanded: Boolean = false,
    onClick: Action
) {
    val accentColor = resolveLessonAccentColor(lesson, isOngoing)
    val onAccentColor = resolveOnLessonAccentColor(lesson, isOngoing)
    val context = LocalContext.current

    val cardBackground = GlanceTheme.colors.secondaryContainer.let {
        when {
            lesson.state == LessonState.REMOVED ->
                ColorProvider(it.getColor(context).copy(alpha = 0.48f))
            isOngoing -> GlanceTheme.colors.primaryContainer
            else -> ColorProvider(it.getColor(context).copy(alpha = 0.78f))
        }
    }

    val titleColor = if (isOngoing) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSecondaryContainer
    val timeColor = if (isOngoing || lesson.state == LessonState.ADDED) {
        accentColor
    } else {
        ColorProvider(titleColor.getColor(context).copy(alpha = 0.85f))
    }
    val subtitleColor = GlanceTheme.colors.secondary

    val preferredUnit = pickPreferredUnit(lesson, subgroupPreference)
    val visibleUnits = if (subgroupPreference != SubgroupPreference.All || lesson.otUnits.size <= 1) {
        listOfNotNull(preferredUnit)
    } else {
        lesson.otUnits
    }
    val subject = preferredUnit?.subject?.takeIf { it.isNotBlank() } ?: lesson.subject.ifEmpty { "Замена" }

    val cardPadding = when {
        isNarrow || isCompact -> 10.dp
        isExpanded -> 13.dp
        else -> 11.dp
    }

    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .cornerRadius(if (isNarrow || isCompact) 14.dp else 16.dp)
            .background(cardBackground)
            .clickable(onClick)
            .padding(cardPadding)
    ) {
        // Верхняя строка: номер пары + время + статус/тип
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = GlanceModifier.fillMaxWidth()
        ) {
            Box(
                modifier = GlanceModifier
                    .size(if (isNarrow || isCompact) 20.dp else 22.dp)
                    .cornerRadius(7.dp)
                    .background(accentColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (lesson.number != 0) lesson.number.toString() else "•",
                    style = TextStyle(
                        color = onAccentColor,
                        fontSize = if (isNarrow || isCompact) 11.sp else 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }

            Spacer(modifier = GlanceModifier.width(7.dp))

            Text(
                text = "${formatTime(lesson.startTime)}–${formatTime(lesson.endTime)}",
                style = TextStyle(
                    color = timeColor,
                    fontSize = if (isNarrow || isCompact) 11.sp else 12.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )

            Spacer(modifier = GlanceModifier.defaultWeight())

            val badgeText = resolveBadgeText(lesson, isOngoing, short = isNarrow || isCompact)
            if (badgeText != null) {
                val isHighlightBadge = isOngoing || lesson.state != LessonState.COMMON
                val badgeBg = if (isHighlightBadge) {
                    accentColor
                } else {
                    ColorProvider(GlanceTheme.colors.background.getColor(context).copy(alpha = 0.55f))
                }
                val badgeFg = if (isHighlightBadge) {
                    onAccentColor
                } else {
                    GlanceTheme.colors.onSurfaceVariant
                }
                Box(
                    modifier = GlanceModifier
                        .cornerRadius(8.dp)
                        .background(badgeBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeText,
                        style = TextStyle(
                            color = badgeFg,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = GlanceModifier.height(if (isNarrow || isCompact) 4.dp else 6.dp))

        Text(
            text = subject,
            style = TextStyle(
                color = titleColor,
                fontSize = when {
                    isNarrow -> 13.sp
                    isCompact -> 14.sp
                    else -> 15.sp
                },
                fontWeight = FontWeight.Bold,
                textDecoration = if (lesson.state == LessonState.REMOVED) TextDecoration.LineThrough else TextDecoration.None
            ),
            maxLines = if (isNarrow || isCompact) 1 else 2
        )

        val unitEntries = visibleUnits.mapIndexedNotNull { idx, unit ->
            val person = extractPersonText(unit, isTeacherView)
            val place = buildPlaceText(unit)
            if (person == null && place == null) {
                null
            } else {
                val prefix = if (visibleUnits.size > 1) "${idx + 1} пг:" else null
                Triple(prefix, person, place)
            }
        }

        if (unitEntries.isNotEmpty()) {
            Spacer(modifier = GlanceModifier.height(4.dp))
            val displayed = if (isNarrow || isCompact) unitEntries.take(1) else unitEntries.take(2)
            displayed.forEachIndexed { rowIndex, (prefix, person, place) ->
                if (rowIndex > 0) {
                    Spacer(modifier = GlanceModifier.height(2.dp))
                }
                UnitMetaRow(
                    prefix = prefix,
                    person = if (isNarrow) null else person,
                    place = place ?: if (isNarrow) person else null,
                    color = subtitleColor,
                    compact = isNarrow || isCompact
                )
            }
            if ((isNarrow || isCompact) && unitEntries.size > 1) {
                Spacer(modifier = GlanceModifier.height(1.dp))
                Text(
                    text = "+ ещё ${unitEntries.size - 1} подгр.",
                    style = TextStyle(
                        color = subtitleColor,
                        fontSize = 10.sp
                    ),
                    maxLines = 1
                )
            }
        }

        if (!isNarrow && !isCompact && lesson.combinedGroups.isNotEmpty() && !isTeacherView) {
            Spacer(modifier = GlanceModifier.height(2.dp))
            Text(
                text = "Совместно: ${lesson.combinedGroups.joinToString(", ")}",
                style = TextStyle(
                    color = subtitleColor,
                    fontSize = 11.sp
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun UnitMetaRow(
    prefix: String? = null,
    person: String?,
    place: String?,
    color: ColorProvider,
    compact: Boolean
) {
    val textSize = if (compact) 11.sp else 12.sp
    val iconSize = if (compact) 11.dp else 12.dp

    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (prefix != null) {
            Text(
                text = prefix,
                style = TextStyle(
                    color = color,
                    fontSize = textSize,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
        }

        if (person != null) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_teacher),
                contentDescription = null,
                colorFilter = ColorFilter.tint(color),
                modifier = GlanceModifier.size(iconSize)
            )
            Spacer(modifier = GlanceModifier.width(3.dp))
            Text(
                text = person,
                style = TextStyle(
                    color = color,
                    fontSize = textSize
                ),
                maxLines = 1,
                modifier = if (place == null) GlanceModifier.defaultWeight() else GlanceModifier
            )
            if (place != null) {
                Spacer(modifier = GlanceModifier.width(8.dp))
            }
        }

        if (place != null) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_room),
                contentDescription = null,
                colorFilter = ColorFilter.tint(color),
                modifier = GlanceModifier.size(iconSize)
            )
            Spacer(modifier = GlanceModifier.width(3.dp))
            Text(
                text = place,
                style = TextStyle(
                    color = color,
                    fontSize = textSize
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight()
            )
        }
    }
}

@Composable
internal fun resolveGlanceTheme(
    context: Context,
    themeType: ThemeType?,
    themeStyle: app.what.schedule.data.local.settings.ThemeStyle?,
    themeColor: ULong?
) = when (themeType) {
    ThemeType.System -> {
        val lightScheme = getAppColorScheme(context, themeStyle, themeColor, isDarkTheme = false)
        val darkScheme = getAppColorScheme(context, themeStyle, themeColor, isDarkTheme = true)
        ColorProviders(light = lightScheme, dark = darkScheme)
    }
    ThemeType.Dark -> {
        val darkScheme = getAppColorScheme(context, themeStyle, themeColor, isDarkTheme = true)
        ColorProviders(darkScheme)
    }
    else -> {
        val lightScheme = getAppColorScheme(context, themeStyle, themeColor, isDarkTheme = false)
        ColorProviders(lightScheme)
    }
}

@Composable
internal fun WidgetHeaderButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    action: Action?,
    enabled: Boolean = true,
    compact: Boolean = false
) {
    val context = LocalContext.current
    val btnSize = if (compact) 28.dp else 32.dp
    val iconSize = if (compact) 16.dp else 18.dp
    val bgColor = if (enabled) {
        GlanceTheme.colors.secondaryContainer
    } else {
        ColorProvider(GlanceTheme.colors.secondaryContainer.getColor(context).copy(alpha = 0.35f))
    }
    val iconColor = if (enabled) {
        GlanceTheme.colors.onSecondaryContainer
    } else {
        ColorProvider(GlanceTheme.colors.onSecondaryContainer.getColor(context).copy(alpha = 0.38f))
    }

    Box(
        modifier = GlanceModifier
            .size(btnSize)
            .cornerRadius(100.dp)
            .background(bgColor)
            .let {
                if (enabled && action != null) it.clickable(action) else it
            },
        contentAlignment = Alignment.Center
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = contentDescription,
            colorFilter = ColorFilter.tint(iconColor),
            modifier = GlanceModifier.size(iconSize)
        )
    }
}

@Composable
private fun resolveLessonAccentColor(lesson: Lesson, isOngoing: Boolean): ColorProvider = when {
    lesson.state == LessonState.REMOVED -> GlanceTheme.colors.secondary
    lesson.state == LessonState.ADDED -> GlanceTheme.colors.tertiary
    isOngoing -> GlanceTheme.colors.primary
    lesson.type.isNonStandard -> GlanceTheme.colors.tertiary
    else -> GlanceTheme.colors.primary
}

@Composable
private fun resolveOnLessonAccentColor(lesson: Lesson, isOngoing: Boolean): ColorProvider = when {
    lesson.state == LessonState.REMOVED -> GlanceTheme.colors.onSecondary
    lesson.state == LessonState.ADDED -> GlanceTheme.colors.onTertiary
    isOngoing -> GlanceTheme.colors.onPrimary
    lesson.type.isNonStandard -> GlanceTheme.colors.onTertiary
    else -> GlanceTheme.colors.onPrimary
}

private fun resolveBadgeText(lesson: Lesson, isOngoing: Boolean, short: Boolean): String? = when {
    lesson.state == LessonState.REMOVED -> if (short) "отм." else "Отменена"
    lesson.state == LessonState.ADDED -> if (short) "доб." else "Добавлена"
    lesson.state == LessonState.CHANGED -> if (short) "изм." else "Замена"
    isOngoing -> "Сейчас"
    short -> null
    lesson.type == LessonType.LECTURE -> "Лекция"
    lesson.type == LessonType.PRACTISE -> "Практика"
    lesson.type == LessonType.LABORATORY -> "Лаб."
    lesson.type == LessonType.CREDIT -> "Зачёт"
    lesson.type == LessonType.ADDITIONAL -> "Доп."
    lesson.type == LessonType.CLASS_HOUR -> "Кл. час"
    else -> null
}

private fun pickPreferredUnit(lesson: Lesson, preference: SubgroupPreference): OneTimeUnit? {
    val units = lesson.otUnits
    if (units.isEmpty()) return null
    val target = preference.value
    if (target != null && units.size > 1) {
        val byName = units.firstOrNull { it.group.name.contains(target.toString()) }
        if (byName != null) return byName
        if (target in 1..units.size) return units[target - 1]
    }
    return units.firstOrNull()
}

private fun extractPersonText(
    unit: OneTimeUnit?,
    isTeacherView: Boolean,
    fallbackGroup: String? = null
): String? {
    if (unit == null) return null
    return if (isTeacherView) {
        unit.group.name.trim().takeIf { it.isNotEmpty() && it != "-" } ?: fallbackGroup
    } else {
        unit.teacher.name.trim().takeIf { it.isNotEmpty() && it != "-" }
    }
}

private fun buildPlaceText(unit: OneTimeUnit?): String? {
    if (unit == null) return null
    val aud = unit.auditory.trim().takeIf { it.isNotEmpty() && it != "-" }
    val bld = unit.building.trim().takeIf { it.isNotEmpty() && it != "-" }
    val online = if (!unit.onlineUrl.isNullOrBlank()) "Онлайн" else null
    val place = listOfNotNull(aud?.let { "ауд. $it" }, bld).joinToString(", ").ifBlank { null }
    return place ?: online
}

private fun formatDayTitle(date: LocalDate, today: LocalDate, compact: Boolean): String {
    val diff = date.toEpochDays() - today.toEpochDays()
    return when (diff) {
        0 -> "Сегодня"
        1 -> "Завтра"
        2 -> if (compact) "Послез." else "Послезавтра"
        -1 -> "Вчера"
        else -> {
            val style = if (compact) {
                java.time.format.TextStyle.SHORT_STANDALONE
            } else {
                java.time.format.TextStyle.FULL_STANDALONE
            }
            val dow = date.dayOfWeek.getDisplayName(style, Locale("ru"))
                .replaceFirstChar { it.uppercase() }
            if (compact) "$dow, ${date.dayOfMonth}" else "${date.dayOfMonth} $dow"
        }
    }
}

private fun findNextRelevantLesson(
    schedule: List<DaySchedule>,
    today: LocalDate,
    currentTime: LocalTime
): Pair<DaySchedule, Lesson>? {
    val sortedDays = schedule.sortedBy { it.date }
    for (day in sortedDays) {
        if (day.date < today) continue
        val lessons = day.lessons
            .filter { it.state != LessonState.REMOVED }
            .sortedBy { it.startTime }
        val match = if (day.date == today) {
            lessons.firstOrNull { it.endTime >= currentTime }
        } else {
            lessons.firstOrNull()
        }
        if (match != null) return day to match
    }
    val fallbackDay = sortedDays.firstOrNull { it.lessons.isNotEmpty() } ?: return null
    val fallbackLesson = fallbackDay.lessons.minByOrNull { it.startTime } ?: return null
    return fallbackDay to fallbackLesson
}

class SelectDateActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val targetDate = parameters[TARGET_DATE_PARAM] ?: return
        val widgetTag = buildTag(LogScope.WIDGET, LogCat.UI)
        Auditor.debug(widgetTag, "Переключение даты виджета на $targetDate")

        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[stringPreferencesKey(SELECTED_DATE_KEY)] = targetDate
        }
        val widgetId = (glanceId as? AppWidgetId)?.appWidgetId
        if (widgetId != null) {
            ScheduleWidget.instance.pushWidgetUpdate(context, widgetId)
        } else {
            ScheduleWidget.instance.update(context, glanceId)
        }
    }
}

class RefreshWidgetActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val widgetTag = buildTag(LogScope.WIDGET, LogCat.NET)
        Auditor.debug(widgetTag, "Принудительное обновление виджета")

        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[booleanPreferencesKey(FORCE_REFRESH_KEY)] = true
        }
        val widgetId = (glanceId as? AppWidgetId)?.appWidgetId
        if (widgetId != null) {
            ScheduleWidget.instance.pushWidgetUpdate(context, widgetId)
        } else {
            ScheduleWidget.instance.update(context, glanceId)
        }
    }
}

internal suspend fun GlanceAppWidget.pushWidgetUpdate(
    context: Context,
    appWidgetId: Int
) {
    val manager = AppWidgetManager.getInstance(context)
    val glanceId = runCatching {
        GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)
    }.getOrElse { AppWidgetId(appWidgetId) }
    val options = runCatching { manager.getAppWidgetOptions(appWidgetId) }.getOrNull() ?: Bundle()
    val remoteViews = runCatching {
        compose(context = context, id = glanceId, options = options)
    }.onFailure { e ->
        Auditor.debug(buildTag(LogScope.WIDGET, LogCat.UI), "Fallback update для виджета #$appWidgetId: ${e.message}")
    }.getOrNull()
    if (remoteViews != null) {
        manager.updateAppWidget(appWidgetId, remoteViews)
    } else {
        runCatching { update(context, glanceId) }
    }
}

internal suspend inline fun <reified T : GlanceAppWidget> GlanceAppWidget.pushWidgetUpdateAll(
    context: Context
) {
    val glanceIds = runCatching {
        GlanceAppWidgetManager(context).getGlanceIds(T::class.java)
    }.getOrNull().orEmpty()
    for (gid in glanceIds) {
        val rawId = (gid as? AppWidgetId)?.appWidgetId
        if (rawId != null) {
            runCatching { pushWidgetUpdate(context, rawId) }
        } else {
            runCatching { update(context, gid) }
        }
    }
}

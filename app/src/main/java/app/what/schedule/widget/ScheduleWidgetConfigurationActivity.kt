package app.what.schedule.features.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.appwidget.AppWidgetId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import app.what.data.ui.InstitutionFavicon
import app.what.domain.models.ScheduleResponse
import app.what.domain.models.ScheduleSearch
import app.what.domain.models.toScheduleSearch
import app.what.domain.repositories.ScheduleRepository
import app.what.foundation.data.RemoteState
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.ui.Gap
import app.what.foundation.ui.animations.AnimatedEnter
import app.what.foundation.ui.bclick
import app.what.foundation.ui.useState
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.currentLocalDate
import app.what.foundation.theming.client.SeasonalThemeManager
import app.what.foundation.theming.ui.ProvideSeasonalTheme
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.local.settings.ProvideGLobalAppValues
import app.what.schedule.data.local.settings.ThemeType
import app.what.schedule.data.remote.api.InstitutionManager
import app.what.schedule.features.settings.navigation.buildSeasonalThemeAppContext
import app.what.schedule.ui.components.ScheduleSearchData
import app.what.schedule.ui.components.ScheduleSearchPane
import app.what.schedule.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.koin.compose.koinInject

class ScheduleWidgetConfigurationActivity : ComponentActivity() {
    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            val glanceId = kotlinx.coroutines.runBlocking {
                try {
                    GlanceAppWidgetManager(this@ScheduleWidgetConfigurationActivity)
                        .getGlanceIds(ScheduleWidget::class.java)
                        .firstOrNull()
                } catch (_: Exception) {
                    null
                }
            }
            appWidgetId = glanceId?.let { (it as? AppWidgetId)?.appWidgetId }
                ?: AppWidgetManager.INVALID_APPWIDGET_ID
        }

        val cancelIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_CANCELED, cancelIntent)

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finishCleanly()
            return
        }

        applyEdgeToEdge()
        setContent {
            val settings = koinInject<AppValues>()
            val seasonalThemeManager = koinInject<SeasonalThemeManager>()
            val institutionManager = koinInject<InstitutionManager>()
            val scheduleRepository = koinInject<ScheduleRepository>()

            val themeType by settings.themeType.collect()
            val holidayDecoration by settings.holidayDecoration.collect()
            val themeOverride by settings.devSeasonalThemeOverride.collect()
            val useAnimation by settings.useAnimation.collect()
            val isDarkTheme = when (themeType) {
                ThemeType.Dark -> true
                ThemeType.System -> isSystemInDarkTheme()
                else -> false
            }

            LaunchedEffect(isDarkTheme) {
                applyEdgeToEdge(isDarkTheme)
            }

            val institutions = remember { institutionManager.getInstitutions() }
            var selectedInstitutionId by useState<String>(
                settings.institution.get() ?: institutions.firstOrNull()?.metadata?.id ?: "rksi"
            )
            var showInstitutionDialog by useState(false)
            var initialSearchToSelect by useState<ScheduleSearch?>(settings.lastSearch.get())

            // Подтягиваем уже сохранённые настройки при повторной настройке виджета
            LaunchedEffect(appWidgetId) {
                try {
                    val glanceId = GlanceAppWidgetManager(applicationContext).getGlanceIdBy(appWidgetId)
                    val prefs = getAppWidgetState<Preferences>(
                        applicationContext,
                        PreferencesGlanceStateDefinition,
                        glanceId
                    )
                    val savedInst = prefs[stringPreferencesKey(INSTITUTION_ID_KEY)]
                    val savedSearchJson = prefs[stringPreferencesKey(SEARCH_KEY)]
                    val savedSearch = savedSearchJson?.let {
                        runCatching { Json.decodeFromString<ScheduleSearch>(it) }.getOrNull()
                    }
                    if (!savedInst.isNullOrBlank()) {
                        selectedInstitutionId = savedInst
                    }
                    if (savedSearch != null) {
                        initialSearchToSelect = savedSearch
                    }
                } catch (_: Exception) {
                }
            }

            var searchItems by useState<List<ScheduleSearch>>(emptyList())
            var isSearchesLoading by useState(false)
            var selectedSearch by useState<ScheduleSearch?>(null)
            val searchData = remember(searchItems, selectedSearch, isSearchesLoading) {
                mutableStateOf(
                    object : ScheduleSearchData {
                        override val scheduleSearches = searchItems
                        override val selectedSearch = selectedSearch
                        override val scheduleSearchesState =
                            if (isSearchesLoading) RemoteState.Loading else RemoteState.Success
                    }
                )
            }

            ProvideGLobalAppValues(settings) {
                AppTheme {
                    ProvideSeasonalTheme(
                        manager = seasonalThemeManager,
                        appContext = buildSeasonalThemeAppContext(),
                        enabled = holidayDecoration != false,
                        animated = useAnimation != false,
                        overrideThemeId = themeOverride
                    ) {
                        LaunchedEffect(selectedInstitutionId) {
                        searchItems = emptyList()
                        selectedSearch = null
                        isSearchesLoading = true
                        try {
                            val items = withContext(IO) {
                                val ut = async {
                                    scheduleRepository.getTeachers(selectedInstitutionId).map { it.toScheduleSearch() }
                                }
                                val ug = async {
                                    scheduleRepository.getGroups(selectedInstitutionId).map { it.toScheduleSearch() }
                                }
                                awaitAll(ut, ug).flatten()
                            }
                            searchItems = items
                            val candidate = initialSearchToSelect
                            if (candidate != null && (candidate.institutionId == null || candidate.institutionId == selectedInstitutionId)) {
                                selectedSearch = items.firstOrNull {
                                    it.id == candidate.id || it.name.equals(candidate.name, ignoreCase = true)
                                }
                            }
                        } catch (e: Exception) {
                            val tag = buildTag(LogScope.WIDGET, LogCat.UI)
                            Auditor.debug(tag, "Ошибка загрузки поиска для виджета: ${e.message}")
                        } finally {
                            isSearchesLoading = false
                        }
                    }

                    var isSaving by useState(false)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colorScheme.background)
                    ) {
                        WidgetConfigurationScreen(
                            institutions = institutions.map { it.metadata.id to it.metadata.name },
                            selectedInstitutionId = selectedInstitutionId,
                            showInstitutionDialog = showInstitutionDialog,
                            onShowInstitutionDialogChange = { showInstitutionDialog = it },
                            onSelectInstitution = { newId ->
                                if (selectedInstitutionId != newId) {
                                    selectedInstitutionId = newId
                                    initialSearchToSelect = null
                                    selectedSearch = null
                                    searchItems = emptyList()
                                }
                                showInstitutionDialog = false
                            },
                            searchData = searchData,
                            isSaving = isSaving,
                            onPickSearch = { search ->
                                if (isSaving) return@WidgetConfigurationScreen
                                selectedSearch = search
                                saveWidgetConfiguration(
                                    appWidgetId = appWidgetId,
                                    search = search,
                                    institutionId = selectedInstitutionId,
                                    scheduleRepository = scheduleRepository,
                                    onSavingChange = { isSaving = it }
                                )
                            }
                        )
                    }
                    }
                }
            }
        }
    }

    @Composable
    private fun WidgetConfigurationScreen(
        institutions: List<Pair<String, String>>,
        selectedInstitutionId: String,
        showInstitutionDialog: Boolean,
        onShowInstitutionDialogChange: (Boolean) -> Unit,
        onSelectInstitution: (String) -> Unit,
        searchData: State<ScheduleSearchData>,
        isSaving: Boolean,
        onPickSearch: (ScheduleSearch) -> Unit
    ) = Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background)
    ) {
        if (showInstitutionDialog) {
            AlertDialog(
                onDismissRequest = { onShowInstitutionDialogChange(false) },
                title = { Text("Учебное заведение") },
                text = {
                    LazyColumn {
                        items(institutions, key = { it.first }) { (id, name) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .bclick { onSelectInstitution(id) }
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                InstitutionFavicon(
                                    institutionId = id,
                                    fallbackName = name,
                                    modifier = Modifier.size(26.dp)
                                )
                                Gap(12)
                                Text(
                                    text = name,
                                    style = typography.bodyLarge,
                                    color = colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Gap(8)
                                RadioButton(
                                    selected = id == selectedInstitutionId,
                                    onClick = null
                                )
                            }
                        }
                    }
                },
                confirmButton = {}
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .displayCutoutPadding()
        ) {
            // Оригинальный крупный заголовок в стиле приложения
            Box(
                Modifier
                    .animateContentSize()
                    .heightIn(min = 112.dp)
                    .padding(top = 24.dp, bottom = 8.dp)
            ) {
                AnimatedEnter(
                    modifier = Modifier.align(Alignment.BottomStart)
                ) {
                    Text(
                        text = "Настройка виджета",
                        style = typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        fontSize = 38.sp,
                        lineHeight = 42.sp,
                        color = colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                    )
                }
            }

            Gap(8)

            // 1. Выбор учебного заведения (без подтверждения — нажал и сразу применилось)
            val currentInstName = institutions.firstOrNull { it.first == selectedInstitutionId }?.second ?: selectedInstitutionId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .clickable(enabled = !isSaving) { onShowInstitutionDialogChange(true) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                InstitutionFavicon(
                    institutionId = selectedInstitutionId,
                    fallbackName = currentInstName,
                    modifier = Modifier.size(28.dp)
                )
                Gap(12)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Учебное заведение",
                        style = typography.labelSmall,
                        color = colorScheme.secondary
                    )
                    Text(
                        text = currentInstName,
                        style = typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Сменить",
                    style = typography.labelMedium,
                    color = colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
            }

            Gap(12)

            // 2. Список групп / преподавателей — нажал и сразу применилось без кнопки подтверждения
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                ScheduleSearchPane(
                    searchData,
                    onClick = onPickSearch,
                    onLongClick = { /* В настройке виджета избранное не редактируется */ }
                )
            }
        }

        if (isSaving) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colorScheme.background.copy(alpha = 0.65f))
                    .zIndex(10f)
                    .clickable(enabled = false) {},
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = colorScheme.surfaceContainerHigh,
                    tonalElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                            color = colorScheme.primary
                        )
                        Text(
                            text = "Применение...",
                            style = typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }

    private fun saveWidgetConfiguration(
        appWidgetId: Int,
        search: ScheduleSearch,
        institutionId: String,
        scheduleRepository: ScheduleRepository,
        onSavingChange: (Boolean) -> Unit
    ) = lifecycleScope.launch {
        onSavingChange(true)
        val searchWithInstitution = if (search.institutionId == null) {
            search.copy(institutionId = institutionId)
        } else {
            search
        }

        val searchId = scheduleRepository.findSearchId(searchWithInstitution) ?: searchWithInstitution.id
        val effectiveSearch = when (searchWithInstitution) {
            is ScheduleSearch.Group -> searchWithInstitution.copy(id = searchId)
            is ScheduleSearch.Teacher -> searchWithInstitution.copy(id = searchId)
        }

        withContext(IO) {
            var loaded = false
            try {
                val result = scheduleRepository.getSchedule(
                    effectiveSearch,
                    useCache = true,
                    requiresData = true
                )
                loaded = result is ScheduleResponse.Available
            } catch (e: Exception) {
                val tag = buildTag(LogScope.WIDGET, LogCat.NET)
                Auditor.debug(tag, "Ошибка предзагрузки расписания для виджета по ID: ${e.message}")
            }

            if (!loaded && effectiveSearch.name.isNotBlank() && effectiveSearch.name != effectiveSearch.id) {
                try {
                    val nameSearch = when (effectiveSearch) {
                        is ScheduleSearch.Group -> effectiveSearch.copy(id = effectiveSearch.name)
                        is ScheduleSearch.Teacher -> effectiveSearch.copy(id = effectiveSearch.name)
                    }
                    scheduleRepository.getSchedule(
                        nameSearch,
                        useCache = true,
                        requiresData = true
                    )
                } catch (e: Exception) {
                    val tag = buildTag(LogScope.WIDGET, LogCat.NET)
                    Auditor.debug(tag, "Ошибка предзагрузки расписания для виджета по имени: ${e.message}")
                }
            }
        }

        try {
            val glanceId = try {
                GlanceAppWidgetManager(applicationContext).getGlanceIdBy(appWidgetId)
            } catch (_: Exception) {
                AppWidgetId(appWidgetId)
            }
            updateAppWidgetState(applicationContext, glanceId) { prefs ->
                prefs[stringPreferencesKey(INSTITUTION_ID_KEY)] = institutionId
                prefs[stringPreferencesKey(SEARCH_KEY)] = Json.encodeToString(effectiveSearch)
                prefs.remove(stringPreferencesKey(SELECTED_DATE_KEY))
                prefs[intPreferencesKey(DAY_INDEX_KEY)] = 0
                prefs[stringPreferencesKey(LAST_DATE_KEY)] = currentLocalDate().toString()
                prefs[longPreferencesKey("theme_timestamp")] = System.currentTimeMillis()
            }
            try {
                ScheduleWidget.instance.pushWidgetUpdate(applicationContext, appWidgetId)
            } catch (_: Exception) {}
        } catch (e: Exception) {
            val tag = buildTag(LogScope.WIDGET, LogCat.UI)
            Auditor.err(tag, "Ошибка обновления виджета", e)
        }

        val resultIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_OK, resultIntent)
        finishCleanly()
    }

    private fun finishCleanly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            finishAndRemoveTask()
        } else {
            finish()
        }
    }

    private fun applyEdgeToEdge(isDarkTheme: Boolean? = null) {
        val barStyle = when (isDarkTheme) {
            true -> SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            false -> SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            null -> SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = barStyle,
            navigationBarStyle = barStyle
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}

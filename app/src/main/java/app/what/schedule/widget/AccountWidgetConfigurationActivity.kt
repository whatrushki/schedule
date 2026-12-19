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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.appwidget.AppWidgetId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import app.what.data.ui.InstitutionFavicon
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.ui.Gap
import app.what.foundation.ui.animations.AnimatedEnter
import app.what.foundation.ui.bclick
import app.what.foundation.ui.useState
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.theming.client.SeasonalThemeManager
import app.what.foundation.theming.ui.ProvideSeasonalTheme
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.local.settings.ProvideGLobalAppValues
import app.what.schedule.data.local.settings.ThemeType
import app.what.schedule.features.settings.navigation.buildSeasonalThemeAppContext
import app.what.schedule.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

class AccountWidgetConfigurationActivity : ComponentActivity() {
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
                    GlanceAppWidgetManager(this@AccountWidgetConfigurationActivity)
                        .getGlanceIds(AccountWidget::class.java)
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

        val isExplicitReconfigure = intent?.getBooleanExtra(EXTRA_ACCOUNT_WIDGET_RECONFIGURE, false) == true

        applyEdgeToEdge()
        setContent {
            val settings = koinInject<AppValues>()
            val seasonalThemeManager = koinInject<SeasonalThemeManager>()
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

            var configuredInstId by useState<String?>(null)
            var isCheckingAutoCreate by useState(!isExplicitReconfigure)
            var isSaving by useState(false)

            LaunchedEffect(appWidgetId) {
                val existingInst = try {
                    val glanceId = GlanceAppWidgetManager(applicationContext).getGlanceIdBy(appWidgetId)
                    val prefs = getAppWidgetState<Preferences>(
                        applicationContext,
                        PreferencesGlanceStateDefinition,
                        glanceId
                    )
                    prefs[stringPreferencesKey(ACCOUNT_INSTITUTION_KEY)]
                        ?.lowercase()
                        ?.takeIf { AccountWidgetSnapshotFetcher.isSupported(it) }
                } catch (_: Exception) {
                    null
                }

                if (existingInst != null) {
                    configuredInstId = existingInst
                    isCheckingAutoCreate = false
                } else if (!isExplicitReconfigure) {
                    val currentAppInst = settings.institution.get()?.lowercase()
                    if (AccountWidgetSnapshotFetcher.isSupported(currentAppInst) &&
                        currentAppInst != null &&
                        AccountWidgetSnapshotFetcher.isAuthorized(currentAppInst)
                    ) {
                        saveConfiguration(
                            institutionId = currentAppInst,
                            settings = settings,
                            onSavingChange = { isSaving = it }
                        )
                        return@LaunchedEffect
                    }
                    isCheckingAutoCreate = false
                } else {
                    isCheckingAutoCreate = false
                }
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
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colorScheme.background)
                        ) {
                        if (!isCheckingAutoCreate) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .statusBarsPadding()
                                    .displayCutoutPadding()
                                    .navigationBarsPadding()
                            ) {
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

                                Text(
                                    text = "Личный кабинет",
                                    style = typography.labelLarge,
                                    color = colorScheme.secondary,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                                )

                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = colorScheme.surfaceContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp)
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        ACCOUNT_SUPPORTED_INSTITUTIONS.forEachIndexed { index, inst ->
                                            val isAuthorized = AccountWidgetSnapshotFetcher.isAuthorized(inst.id)
                                            val isSelected = configuredInstId == inst.id
                                            val previewLabel = if (isAuthorized) {
                                                AccountWidgetSnapshotFetcher.getAccountPreviewLabel(inst.id)
                                            } else null
                                            val secondaryText = when {
                                                previewLabel != null -> previewLabel
                                                isAuthorized -> inst.subtitle
                                                else -> "Не выполнен вход"
                                            }

                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .bclick(enabled = !isSaving) {
                                                        configuredInstId = inst.id
                                                        saveConfiguration(
                                                            institutionId = inst.id,
                                                            settings = settings,
                                                            onSavingChange = { isSaving = it }
                                                        )
                                                    }
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                InstitutionFavicon(
                                                    institutionId = inst.id,
                                                    fallbackName = inst.shortName,
                                                    tintColor = colorScheme.primary,
                                                    modifier = Modifier.size(30.dp)
                                                )

                                                Gap(14)

                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = inst.shortName,
                                                        style = typography.titleMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colorScheme.onSurface
                                                    )
                                                    Text(
                                                        text = secondaryText,
                                                        style = typography.bodySmall,
                                                        color = if (isAuthorized) {
                                                            colorScheme.onSurfaceVariant
                                                        } else {
                                                            colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                                        },
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }

                                                Gap(8)

                                                RadioButton(
                                                    selected = isSelected,
                                                    onClick = null
                                                )
                                            }

                                            if (index < ACCOUNT_SUPPORTED_INSTITUTIONS.lastIndex) {
                                                HorizontalDivider(
                                                    color = colorScheme.outlineVariant.copy(alpha = 0.25f),
                                                    modifier = Modifier.padding(horizontal = 16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (isSaving || isCheckingAutoCreate) {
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
                    }
                }
            }
        }
    }

    private fun saveConfiguration(
        institutionId: String,
        settings: AppValues,
        onSavingChange: (Boolean) -> Unit
    ) = lifecycleScope.launch {
        onSavingChange(true)
        val appContext = applicationContext
        val widgetId = appWidgetId

        withContext(NonCancellable) {
            try {
                val glanceId = try {
                    GlanceAppWidgetManager(appContext).getGlanceIdBy(widgetId)
                } catch (_: Exception) {
                    AppWidgetId(widgetId)
                }

                // Сначала сохраняем выбор и сразу отрисовываем RemoteViews в AppWidgetManager без ожидания WorkManager
                val hasCachedSnapshot = settings.getAccountWidgetSnapshot(institutionId) != null
                updateAppWidgetState(appContext, glanceId) { prefs ->
                    prefs[stringPreferencesKey(ACCOUNT_INSTITUTION_KEY)] = institutionId
                    prefs[booleanPreferencesKey(FORCE_ACCOUNT_REFRESH_KEY)] = false
                    prefs[booleanPreferencesKey(SKIP_ACCOUNT_NETWORK_KEY)] = !hasCachedSnapshot
                }
                AccountWidget.instance.pushWidgetUpdate(appContext, widgetId)

                // Свежие данные ЛК подтягиваем в фоне на application-уровне и пушим обновление напрямую
                if (AccountWidgetSnapshotFetcher.isAuthorized(institutionId)) {
                    backgroundRefreshScope.launch {
                        AccountWidgetSnapshotFetcher.refresh(institutionId)
                        try {
                            AccountWidget.instance.pushWidgetUpdate(appContext, widgetId)
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                Auditor.err(buildTag(LogScope.WIDGET, LogCat.UI), "Ошибка настройки виджета ЛК", e)
            }
        }

        val resultIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(RESULT_OK, resultIntent)
        finishCleanly()
    }

    private companion object {
        val backgroundRefreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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

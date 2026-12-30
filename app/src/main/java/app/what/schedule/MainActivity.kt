package app.what.schedule

import android.graphics.Color as AndroidColor
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import app.what.schedule.data.local.settings.ThemeType
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.navigation.core.NavigationHost
import app.what.compose.ProvideAppDialog
import app.what.navigation.core.ProvideGlobalSheet
import app.what.navigation.core.rememberHostNavigator
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.local.settings.ProvideGLobalAppValues
import app.what.schedule.features.main.navigation.MainProvider
import app.what.schedule.features.main.navigation.mainRegistry
import app.what.schedule.features.newsDetail.navigation.newsDetailRegistry
import app.what.schedule.features.onboarding.navigation.OnboardingProvider
import app.what.schedule.features.onboarding.navigation.onboardingRegistry
import app.what.schedule.ui.theme.AppTheme
import app.what.schedule.utils.Analytics
import app.what.schedule.utils.LogCat
import app.what.schedule.utils.LogScope
import android.content.res.Configuration
import app.what.schedule.launcher.AppIconManager
import app.what.schedule.utils.buildTag
import android.content.Intent
import app.what.domain.models.ScheduleSearch
import app.what.domain.services.BatteryOptimizationController
import app.what.features.account.AccountLaunchTarget
import app.what.schedule.notifications.NotificationHelper
import app.what.schedule.features.main.domain.MainController
import app.what.schedule.features.main.domain.models.MainEvent
import app.what.schedule.features.schedule.domain.ScheduleController
import app.what.schedule.features.schedule.domain.models.ScheduleEvent
import app.what.foundation.theming.client.SeasonalThemeManager
import app.what.foundation.theming.ui.ProvideSeasonalTheme
import app.what.schedule.features.schedule.domain.models.ScheduleLaunchTarget
import app.what.schedule.features.settings.navigation.DeliveryLaunchTarget
import app.what.schedule.features.settings.navigation.buildSeasonalThemeAppContext
import com.google.firebase.crashlytics.FirebaseCrashlytics
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.what.schedule.features.main.TestUpdateController
import app.what.foundation.auth.client.WhatAuthManager
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import org.koin.java.KoinJavaComponent.getKoin

open class MainActivity : ComponentActivity() {
    private val crashlytics = FirebaseCrashlytics.getInstance()
    private val appValues: AppValues by inject()
    private val whatAuthManager: WhatAuthManager by inject()
    private val batteryOptimizationController: BatteryOptimizationController by inject()
    
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            val tag = buildTag(LogScope.CORE, LogCat.STATE)
            Auditor.info(tag, "Пользователь отклонил разрешение на отправку уведомлений")
            appValues.enableReplacementNotifications.set(false)
            appValues.enableUniversityNotifications.set(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                Toast.makeText(
                    this,
                    "Уведомления отключены в настройках устройства",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            val tag = buildTag(LogScope.CORE, LogCat.STATE)
            Auditor.info(tag, "Разрешение на отправку уведомлений предоставлено")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val uiTag = buildTag(LogScope.UI, LogCat.INIT)
        Auditor.info(uiTag, "MainActivity создана")
        AppIconManager.updateIcon(this, appValues)
        if (intent.getBooleanExtra("test_update", false)) {
            TestUpdateController.showTestScreen = true
        }
        if (intent.getBooleanExtra("test_onboarding", false)) {
            TestUpdateController.showTestOnboarding = true
        }
        if (intent.getBooleanExtra("test_onboarding", false)) {
            TestUpdateController.showTestOnboarding = true
        }
        handleNotificationIntent(intent)
        handleAuthIntent(intent)
        lifecycleScope.launch {
            whatAuthManager.checkAndSyncSso(clientId = "what-schedule")
        }
        
        applyEdgeToEdge()
        setContent {
            val navigator = rememberHostNavigator()
            val settings = koinInject<AppValues>()
            val seasonalThemeManager = koinInject<SeasonalThemeManager>()
            val holidayDecoration by settings.holidayDecoration.collect()
            val themeOverride by settings.devSeasonalThemeOverride.collect()
            val useAnimation by settings.useAnimation.collect()
            val themeType by settings.themeType.collect()
            val isDarkTheme = when (themeType) {
                ThemeType.Dark -> true
                ThemeType.System -> isSystemInDarkTheme()
                else -> false
            }

            LaunchedEffect(isDarkTheme) {
                applyEdgeToEdge(isDarkTheme)
            }
            
            LaunchedEffect(Unit) {
                navigator.c.addOnDestinationChangedListener { _, destination, _ ->
                    val route = destination.route ?: "unknown"
                    val navTag = buildTag(LogScope.CORE, LogCat.NAV)
                    Auditor.debug(navTag, "Навигация: $route")
                    Analytics.logScreenView(route)
                    crashlytics.setCustomKey("current_screen", route)
                }
            }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    kotlinx.coroutines.flow.combine(
                        settings.enableReplacementNotifications.observe(),
                        settings.enableUniversityNotifications.observe(),
                        settings.enableFirstLessonNotification.observe()
                    ) { repl, univ, first -> repl == true || univ == true || first == true }
                        .collect { enabled ->
                            if (enabled && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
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
                        ProvideAppDialog {
                            ProvideGlobalSheet {
                                NavigationHost(
                                    navigator = navigator,
                                    start = if (settings.isFirstLaunch.get() == true) OnboardingProvider
                                    else MainProvider
                                ) {
                                    mainRegistry()
                                    newsDetailRegistry()
                                    onboardingRegistry()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppIconManager.updateIcon(this, appValues)
        batteryOptimizationController.refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("test_update", false)) {
            TestUpdateController.showTestScreen = true
        }
        if (intent.getBooleanExtra("test_onboarding", false)) {
            TestUpdateController.showTestOnboarding = true
        }
        handleNotificationIntent(intent)
        handleAuthIntent(intent)
    }

    private fun handleAuthIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "app.what.auth" && uri.host == "callback") {
            val code = uri.getQueryParameter("code")
            val error = uri.getQueryParameter("error")
            val errorDesc = uri.getQueryParameter("error_description")
            val linked = uri.getQueryParameter("linked")
            val merged = uri.getQueryParameter("merged")
            val tag = buildTag(LogScope.CORE, LogCat.STATE)

            if (code != null) {
                lifecycleScope.launch {
                    val result = whatAuthManager.handleAuthCallback(code)
                    if (result.isSuccess) {
                        val account = result.getOrNull()
                        Auditor.info(tag, "WHAT ID авторизация успешна: ${account?.displayName}")
                        Toast.makeText(
                            this@MainActivity,
                            "Вход выполнен: ${account?.displayName ?: "WHAT ID"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        val ex = result.exceptionOrNull()
                        Auditor.err(tag, "Ошибка входа WHAT ID: ${ex?.message}", ex)
                        Toast.makeText(
                            this@MainActivity,
                            "Ошибка входа: ${ex?.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } else if (linked != null) {
                Auditor.info(tag, "Сервис $linked успешно привязан")
                Toast.makeText(
                    this,
                    "Сервис $linked успешно привязан",
                    Toast.LENGTH_SHORT
                ).show()
                lifecycleScope.launch {
                    whatAuthManager.fetchIdentities()
                }
            } else if (merged != null) {
                Auditor.info(tag, "Аккаунты успешно объединены")
                Toast.makeText(
                    this,
                    "Аккаунты успешно объединены",
                    Toast.LENGTH_SHORT
                ).show()
                lifecycleScope.launch {
                    whatAuthManager.fetchIdentities()
                }
            } else if (error != null) {
                Auditor.warn(tag, "Вход WHAT ID отменен: $error ($errorDesc)")
                Toast.makeText(
                    this,
                    "Авторизация отменена",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun handleNotificationIntent(intent: Intent?) {
        intent ?: return
        val uiTag = buildTag(LogScope.UI, LogCat.NAV)

        val deepLinkStr = intent.data?.toString()
            ?.takeIf { it.startsWith("whatschedule://", ignoreCase = true) }
            ?: intent.getStringExtra(NotificationHelper.EXTRA_DEEP_LINK)
                ?.takeIf { it.startsWith("whatschedule://", ignoreCase = true) }

        if (deepLinkStr != null) {
            val uri = android.net.Uri.parse(deepLinkStr)
            val parsedAccount = AccountLaunchTarget.parseUri(deepLinkStr)
            if (parsedAccount != null) {
                val targetInst = parsedAccount.institutionId
                    ?: intent.getStringExtra(NotificationHelper.EXTRA_INSTITUTION_ID)?.lowercase()
                    ?: appValues.institution.get()
                Auditor.info(uiTag, "DeepLink LK: uri=$deepLinkStr inst=$targetInst section=${parsedAccount.section}")
                if (targetInst != null) {
                    appValues.institution.set(targetInst)
                }
                AccountLaunchTarget.request(
                    institutionId = targetInst,
                    section = parsedAccount.section,
                    itemId = parsedAccount.itemId,
                    secondaryId = parsedAccount.secondaryId
                )
                try {
                    val mainController: MainController? = getKoin().getOrNull()
                    mainController?.obtainEvent(MainEvent.RequestOpenAccount)
                } catch (e: Exception) {
                    Auditor.warn(uiTag, "Не удалось уведомить MainController: ${e.message}")
                }
                return
            } else if (uri.host.equals("schedule", ignoreCase = true)) {
                val pathInst = uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
                    ?: uri.getQueryParameter("institution")?.takeIf { it.isNotBlank() }
                val targetDate = uri.getQueryParameter("date")?.takeIf { it.isNotBlank() }
                Auditor.info(uiTag, "DeepLink Schedule: uri=$deepLinkStr inst=$pathInst date=$targetDate")
                if (pathInst != null) {
                    appValues.institution.set(pathInst)
                }
                ScheduleLaunchTarget.request(institutionId = pathInst, targetDate = targetDate)
                return
            } else if (DeliveryLaunchTarget.handleUri(deepLinkStr)) {
                Auditor.info(uiTag, "DeepLink Delivery: uri=$deepLinkStr")
                return
            }
        }

        val targetScreen = intent.getStringExtra(NotificationHelper.EXTRA_TARGET_SCREEN) ?: return
        Auditor.info(uiTag, "MainActivity handleNotificationIntent: targetScreen=$targetScreen")

        when (targetScreen) {
            NotificationHelper.SCREEN_SCHEDULE -> {
                val searchId = intent.getStringExtra(NotificationHelper.EXTRA_SEARCH_ID)
                val searchName = intent.getStringExtra(NotificationHelper.EXTRA_SEARCH_NAME)
                val searchType = intent.getStringExtra(NotificationHelper.EXTRA_SEARCH_TYPE)
                val institutionId = intent.getStringExtra(NotificationHelper.EXTRA_INSTITUTION_ID)
                val targetDate = intent.getStringExtra(NotificationHelper.EXTRA_TARGET_DATE)

                if (targetDate != null) {
                    ScheduleLaunchTarget.pendingDayDate = targetDate
                }
                if (institutionId != null) {
                    appValues.institution.set(institutionId)
                }
                if (searchId != null && searchName != null) {
                    val search = if (searchType == "teacher") {
                        ScheduleSearch.Teacher(name = searchName, id = searchId, institutionId = institutionId)
                    } else {
                        ScheduleSearch.Group(name = searchName, id = searchId, institutionId = institutionId)
                    }
                    appValues.lastSearch.set(search)
                    try {
                        val scheduleController: ScheduleController? = getKoin().getOrNull()
                        scheduleController?.obtainEvent(ScheduleEvent.OnSearchClicked(search, targetDate))
                    } catch (e: Exception) {
                        Auditor.warn(uiTag, "Не удалось уведомить ScheduleController: ${e.message}")
                    }
                }
            }
            NotificationHelper.SCREEN_NOTIFICATIONS -> {
                val institutionId = intent.getStringExtra(NotificationHelper.EXTRA_INSTITUTION_ID)
                    ?: appValues.institution.get()
                if (institutionId != null) {
                    appValues.institution.set(institutionId)
                }
                AccountLaunchTarget.request(institutionId = institutionId)
                try {
                    val mainController: MainController? = getKoin().getOrNull()
                    mainController?.obtainEvent(MainEvent.RequestOpenAccount)
                } catch (e: Exception) {
                    Auditor.warn(uiTag, "Не удалось уведомить MainController: ${e.message}")
                }
            }
            NotificationHelper.SCREEN_DELIVERY_NOTIFICATIONS -> {
                val deepLink = intent.getStringExtra(NotificationHelper.EXTRA_DEEP_LINK)
                if (!DeliveryLaunchTarget.handleUri(deepLink)) {
                    DeliveryLaunchTarget.requestNotifications()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val isDark = when (appValues.themeType.get()) {
                ThemeType.Dark -> true
                ThemeType.System -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                else -> false
            }
            applyEdgeToEdge(isDark)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppIconManager.updateIcon(this, appValues)
        val isDark = when (appValues.themeType.get()) {
            ThemeType.Dark -> true
            ThemeType.System -> (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            else -> false
        }
        applyEdgeToEdge(isDark)
    }

    @Suppress("DEPRECATION")
    private fun applyEdgeToEdge(isDarkTheme: Boolean? = null) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = AndroidColor.TRANSPARENT
        window.navigationBarColor = AndroidColor.TRANSPARENT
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
        val dark = isDarkTheme ?: (
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        )
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

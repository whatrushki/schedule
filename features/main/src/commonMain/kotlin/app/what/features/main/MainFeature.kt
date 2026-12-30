package app.what.schedule.features.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import app.what.foundation.utils.isDesktop
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.compose.composable
import app.what.foundation.core.Feature
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.services.LocalNotificationService
import app.what.foundation.services.rememberAppNotificationService
import app.what.foundation.ui.animations.AnimatedEnter
import app.what.foundation.ui.applyIf
import app.what.navigation.core.NavComponent
import app.what.navigation.core.NavProvider
import app.what.navigation.core.NavigationHost
import app.what.navigation.core.Registry
import androidx.compose.runtime.setValue
import app.what.foundation.ui.useState
import app.what.navigation.core.bottom_navigation.BottomNavBar
import app.what.navigation.core.bottom_navigation.SideNavBar
import app.what.navigation.core.bottom_navigation.NavAction
import app.what.navigation.core.bottom_navigation.NavItem
import app.what.navigation.core.bottom_navigation.navItem
import app.what.navigation.core.rememberHostNavigator
import androidx.compose.ui.platform.LocalUriHandler
import app.what.foundation.delivery.client.DeliveryClient
import app.what.foundation.delivery.model.DeliveryType
import app.what.foundation.delivery.ui.DeliveryNotificationsContent
import app.what.foundation.delivery.ui.DeliveryPromptSheet
import app.what.foundation.theming.ui.SeasonalThemeBackground
import kotlinx.coroutines.CancellationException
import app.what.schedule.features.settings.navigation.openDeliverySurvey
import app.what.foundation.ui.controllers.rememberSheetController
import app.what.schedule.features.schedule.domain.models.ScheduleLaunchTarget
import app.what.schedule.features.settings.navigation.DeliveryDeepLink
import app.what.schedule.features.settings.navigation.DeliveryLaunchTarget
import app.what.schedule.features.settings.navigation.buildDeliveryAppContext
import org.koin.compose.koinInject
import app.what.features.account.AccountLaunchTarget
import app.what.schedule.data.local.settings.rememberAppValues
import app.what.schedule.features.dev.navigation.DevProvider
import app.what.schedule.features.dev.navigation.devRegistry
import app.what.schedule.features.main.domain.MainController
import app.what.schedule.features.main.domain.models.MainEvent
import app.what.schedule.features.main.navigation.MainProvider
import app.what.schedule.features.news.navigation.NewsProvider
import app.what.schedule.features.news.navigation.newsRegistry
import app.what.schedule.features.schedule.navigation.ScheduleProvider
import app.what.schedule.features.schedule.navigation.scheduleRegistry
import app.what.schedule.features.settings.navigation.SettingsProvider
import app.what.schedule.features.settings.navigation.settingsRegistry
import app.what.foundation.ui.icons.WHATIcons
import app.what.foundation.ui.icons.filled.FrameBug
import app.what.foundation.ui.icons.filled.News
import app.what.domain.constants.AppConstants
import app.what.domain.services.AppCloser
import app.what.domain.services.InstallSource
import app.what.domain.services.UpdatePolicy
import app.what.features.onboarding.presentation.MandatoryUpdateScreen
import app.what.features.onboarding.presentation.UpdateOnboardingContent
import app.what.foundation.services.auto_update.AppUpdateManager
import app.what.foundation.ui.controllers.rememberDialogController
import app.what.schedule.features.insts.dgtu.DgtuAccountContent
import app.what.schedule.features.insts.dgtu.DgtuFeature
import app.what.schedule.features.insts.rksi.RksiAccountContent
import app.what.schedule.features.insts.rksi.RksiFeature
import app.what.schedule.features.insts.sfedu.SfeduAccountContent
import app.what.schedule.features.insts.sfedu.SfeduFeature
import app.what.schedule.ui.components.Fallback
import kotlinx.coroutines.launch

import kotlinx.coroutines.flow.drop
import app.what.foundation.ui.icons.filled.Person
import app.what.foundation.utils.Analytics
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import kotlinx.serialization.Serializable
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

@Serializable
object AccountProvider : NavProvider()

class MainFeature(
    override val data: MainProvider
) : Feature<MainController, MainEvent>(),
    NavComponent<MainProvider>,
    KoinComponent {
    
    override val controller: MainController by inject()
    
    val children: List<NavItem>
        get() = buildList {
            add(navItem("Новости", WHATIcons.News, NewsProvider))
            add(navItem("Расписание", Icons.Default.DateRange, ScheduleProvider()))
            add(navItem("Настройки", Icons.Default.Settings, SettingsProvider))
            if (controller.getState().hasProfilePage) {
                add(0, navItem("Профиль", WHATIcons.Person, AccountProvider))
            }
        }
    
    val childrenRegistry: Registry = {
        val navTag = buildTag(LogScope.CORE, LogCat.NAV)
        Auditor.debug(navTag, "childrenRegistry executing on NavGraphBuilder: registering settings, news, schedule, dev, account")
        this.settingsRegistry()
        this.newsRegistry()
        this.scheduleRegistry()
        this.devRegistry()
        composable<AccountProvider> {
            val navTag = buildTag(LogScope.CORE, LogCat.NAV)
            val mainState by controller.collectStates()
            val ui = mainState.ui
            Auditor.debug(navTag, "AccountProvider composable entered: hasProfilePage=${mainState.hasProfilePage}, ui=$ui")
            when (val account = ui) {
                is RksiFeature -> {
                    Auditor.debug(navTag, "Rendering RksiFeature directly: invoking RksiAccountContent...")
                    RksiAccountContent(Modifier.fillMaxSize())
                    Auditor.debug(navTag, "RksiAccountContent returned!")
                }
                is DgtuFeature -> {
                    Auditor.debug(navTag, "Rendering DgtuFeature directly: invoking DgtuAccountContent...")
                    DgtuAccountContent(Modifier.fillMaxSize())
                    Auditor.debug(navTag, "DgtuAccountContent returned!")
                }
                is SfeduFeature -> {
                    Auditor.debug(navTag, "Rendering SfeduFeature(${account.institutionId}) directly: invoking SfeduAccountContent...")
                    SfeduAccountContent(
                        modifier = Modifier.fillMaxSize(),
                        institutionId = account.institutionId
                    )
                    Auditor.debug(navTag, "SfeduAccountContent returned!")
                }
                null -> {
                    Auditor.debug(navTag, "Rendering Fallback (ui is null) for AccountProvider")
                    Fallback(
                        text = "Профиль недоступен для выбранного учебного заведения",
                        modifier = Modifier.fillMaxSize()
                    )
                }
                else -> {
                    Auditor.debug(navTag, "Rendering generic UIComponent: ${account::class.simpleName}")
                    account.content(Modifier.fillMaxSize())
                }
            }
        }
    }
    
    @Composable
    override fun content(modifier: Modifier) {
        val state = controller.collectStates()
        val navigator = rememberHostNavigator()
        val appValues = rememberAppValues()
        val deliveryClient: DeliveryClient = koinInject()
        val uriHandler = LocalUriHandler.current
        val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
        val devFeaturesEnabled by appValues.devPanelEnabled.collect()
        val currentInstitution by appValues.institution.collect()
        val dgtuToken by appValues.dgtuToken.collect()
        val rksiCookies by appValues.rksiCookies.collect()
        val sfeduGradeToken by appValues.sfeduAccountPrefs("sfedu").gradeToken.collect()
        val sfeduIfispnGradeToken by appValues.sfeduAccountPrefs("sfedu_ifispn").gradeToken.collect()
        val enableProfileTab by appValues.enableProfileTab.collect()
        val isAccountAuthorized = state.value.hasProfilePage && enableProfileTab != false && when (currentInstitution?.lowercase()) {
            "dgtu" -> !dgtuToken.isNullOrBlank()
            "rksi" -> !rksiCookies.isNullOrBlank()
            "sfedu" -> !sfeduGradeToken.isNullOrBlank()
            "sfedu_ifispn" -> !sfeduIfispnGradeToken.isNullOrBlank()
            else -> false
        }

        val screens = remember(isAccountAuthorized, state.value.hasProfilePage, enableProfileTab) {
            buildList {
                if (!isAccountAuthorized) {
                    add(navItem("Новости", WHATIcons.News, NewsProvider))
                }
                add(navItem("Расписание", Icons.Default.DateRange, ScheduleProvider()))
                add(navItem("Настройки", Icons.Default.Settings, SettingsProvider))
                if (state.value.hasProfilePage && enableProfileTab != false) {
                    add(0, navItem("Профиль", WHATIcons.Person, AccountProvider))
                }
            }
        }
        val navTag = remember { buildTag(LogScope.CORE, LogCat.NAV) }
        Auditor.debug(navTag, "content composed: currentInstitution=$currentInstitution, isAccountAuthorized=$isAccountAuthorized, screensCount=${screens.size}")
//        var showBottomNavBar by useState(true)
        
        LaunchedEffect(Unit) {
            navigator.c.addOnDestinationChangedListener { _, destination, _ ->
                Auditor.debug(navTag, "Навигация: ${destination.route}")
                Analytics.logScreenView(destination.route ?: "no route")
            }
        }

        var handledAccountTrigger by useState(0L)
        val pendingAccountTarget by AccountLaunchTarget.pendingMain.collectAsState()

        LaunchedEffect(pendingAccountTarget, state.value.hasProfilePage, currentInstitution) {
            val target = pendingAccountTarget ?: return@LaunchedEffect
            if (!state.value.hasProfilePage) return@LaunchedEffect
            val activeInst = currentInstitution?.lowercase()
            if (target.institutionId != null && activeInst != target.institutionId) return@LaunchedEffect
            AccountLaunchTarget.consumeMain(target.requestId)
            navigator.c.navigate(AccountProvider) {
                popUpTo(navigator.c.graph.startDestinationId) {
                    inclusive = false
                }
                launchSingleTop = true
            }
        }

        LaunchedEffect(state.value.openAccountTrigger, state.value.hasProfilePage) {
            val trigger = state.value.openAccountTrigger
            if (trigger > handledAccountTrigger && state.value.hasProfilePage) {
                handledAccountTrigger = trigger
                kotlinx.coroutines.delay(50)
                navigator.c.navigate(AccountProvider) {
                    popUpTo(navigator.c.graph.startDestinationId) {
                        inclusive = false
                    }
                    launchSingleTop = true
                }
            }
        }

        val dialog = rememberDialogController()
        val sheet = rememberSheetController()
        val appUpdateManager = remember { getKoin().getOrNull<AppUpdateManager>() }
        val installSource = remember { getKoin().getOrNull<InstallSource>() }
        val appCloser = remember { getKoin().getOrNull<AppCloser>() }
        val updateInfo = appUpdateManager?.updateInfo
        val cachedNotesJson = appValues.cachedReleaseNotes.get()

        val isMandatory = remember(updateInfo, cachedNotesJson) {
            if (updateInfo == null) false
            else UpdatePolicy.isMandatory(
                info = updateInfo,
                currentVersion = AppConstants.VERSION_NAME,
                cachedNotesJson = cachedNotesJson
            )
        }
        val pendingDeliveryLink by DeliveryLaunchTarget.pending.collectAsState()
        val pendingScheduleNav by ScheduleLaunchTarget.pendingNav.collectAsState()
        val activeDeliveryItems by deliveryClient.notifications.collectAsState()
        var promptHandledThisSession by useState(false)

        LaunchedEffect(pendingScheduleNav) {
            val target = pendingScheduleNav ?: return@LaunchedEffect
            ScheduleLaunchTarget.consumeNav(target.requestId)
            if (target.institutionId != null && appValues.institution.get()?.lowercase() != target.institutionId) {
                appValues.institution.set(target.institutionId)
            }
            navigator.c.navigate(ScheduleProvider()) {
                popUpTo(navigator.c.graph.startDestinationId) {
                    inclusive = false
                }
                launchSingleTop = true
            }
        }

        LaunchedEffect(pendingDeliveryLink) {
            val link = pendingDeliveryLink ?: return@LaunchedEffect
            DeliveryLaunchTarget.consume(link.requestId)
            val appCtx = buildDeliveryAppContext(appValues)
            when (link) {
                is DeliveryDeepLink.Settings -> {
                    navigator.c.navigate(SettingsProvider) {
                        popUpTo(navigator.c.graph.startDestinationId) {
                            inclusive = false
                        }
                        launchSingleTop = true
                    }
                }
                is DeliveryDeepLink.Notifications -> {
                    val items = try {
                        deliveryClient.fetchActiveNotifications(appCtx)
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        deliveryClient.notifications.value
                    }
                    if (items.isNotEmpty()) {
                        deliveryClient.markNonSurveyNotificationsAsRead(items)
                    }
                    dialog.open(full = true) {
                        val dialogNotifications by deliveryClient.notifications.collectAsState()
                        val dialogReadIds by deliveryClient.readIds.collectAsState()
                        var isRefreshing by useState(false)
                        DeliveryNotificationsContent(
                            notifications = dialogNotifications,
                            readNotificationIds = dialogReadIds,
                            onNotificationDismiss = { id -> deliveryClient.dismissNotification(id) },
                            onClearAll = {
                                deliveryClient.dismissAllNotifications(dialogNotifications.map { it.id })
                                dialog.close()
                            },
                            onRefresh = {
                                if (!isRefreshing) {
                                    coroutineScope.launch {
                                        isRefreshing = true
                                        try {
                                            deliveryClient.fetchActiveNotifications(appCtx, forceRefresh = true)
                                        } catch (e: Throwable) {
                                            if (e is CancellationException) throw e
                                        }
                                        isRefreshing = false
                                    }
                                }
                            },
                            isRefreshing = isRefreshing,
                            onSurveyClick = { notif ->
                                dialog.openDeliverySurvey(
                                    notification = notif,
                                    deliveryClient = deliveryClient,
                                    appValues = appValues,
                                    pushOnStack = true
                                )
                            },
                            onActionClick = { url ->
                                if (DeliveryLaunchTarget.handleUri(url)) {
                                    dialog.close()
                                } else {
                                    uriHandler.openUri(url)
                                }
                            },
                            onClose = { dialog.close() }
                        )
                    }
                }
                is DeliveryDeepLink.Survey -> {
                    val items = deliveryClient.notifications.value.ifEmpty {
                        try {
                            deliveryClient.fetchActiveNotifications(appCtx)
                        } catch (e: Throwable) {
                            if (e is CancellationException) throw e
                            emptyList()
                        }
                    }
                    val matched = items.firstOrNull { it.survey?.surveyId == link.surveyId || it.id == link.surveyId }
                        ?: items.firstOrNull { it.type == DeliveryType.SURVEY && it.survey != null }
                    if (matched?.survey != null) {
                        dialog.openDeliverySurvey(
                            notification = matched,
                            deliveryClient = deliveryClient,
                            appValues = appValues,
                            pushOnStack = false
                        )
                    } else {
                        DeliveryLaunchTarget.requestNotifications()
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            try {
                val appCtx = buildDeliveryAppContext(appValues)
                deliveryClient.getCachedActiveNotifications(appCtx)
                deliveryClient.fetchActiveNotifications(appCtx)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
            }
        }

        LaunchedEffect(
            activeDeliveryItems,
            dialog.opened,
            sheet.opened,
            isMandatory,
            TestUpdateController.showTestOnboarding,
            pendingDeliveryLink,
            pendingAccountTarget,
            promptHandledThisSession
        ) {
            if (promptHandledThisSession) return@LaunchedEffect
            val isFirstRun = appValues.isFirstLaunch.get() ?: true
            if (isFirstRun || isMandatory || TestUpdateController.showTestOnboarding) return@LaunchedEffect
            if (dialog.opened || sheet.opened || pendingDeliveryLink != null || pendingAccountTarget != null) {
                return@LaunchedEffect
            }
            val candidate = deliveryClient.getPromptCandidate(activeDeliveryItems) ?: return@LaunchedEffect
            kotlinx.coroutines.delay(350)
            if (dialog.opened || sheet.opened ||
                DeliveryLaunchTarget.pending.value != null ||
                AccountLaunchTarget.pendingMain.value != null
            ) {
                return@LaunchedEffect
            }
            promptHandledThisSession = true
            sheet.open(full = false, cancellable = true) {
                val srv = candidate.survey
                DeliveryPromptSheet(
                    notification = candidate,
                    onPrimaryAction = {
                        sheet.animateClose()
                        if (candidate.type == DeliveryType.SURVEY && srv != null) {
                            dialog.openDeliverySurvey(
                                notification = candidate,
                                deliveryClient = deliveryClient,
                                appValues = appValues,
                                pushOnStack = false
                            )
                        } else {
                            deliveryClient.markNotificationAsRead(candidate.id)
                            val url = candidate.deepLink ?: candidate.actionUrl
                            if (!url.isNullOrBlank() && !DeliveryLaunchTarget.handleUri(url)) {
                                uriHandler.openUri(url)
                            }
                        }
                    },
                    onLater = {
                        deliveryClient.snoozePrompt(
                            candidate.id,
                            candidate.prompt?.cooldownHours ?: 24
                        )
                        sheet.animateClose()
                    },
                    onDismissForever = {
                        deliveryClient.dismissNotification(candidate.id)
                        sheet.animateClose()
                    }
                )
            }
        }

        LaunchedEffect(Unit) {
            appValues.institution.observe().drop(1).collect {
                dialog.close()
                if (
                    AccountLaunchTarget.pendingMain.value != null ||
                    controller.getState().openAccountTrigger > handledAccountTrigger
                ) {
                    return@collect
                }
                navigator.c.navigate(ScheduleProvider()) {
                    popUpTo(navigator.c.graph.startDestinationId) {
                        inclusive = false
                    }
                    launchSingleTop = true
                }
            }
        }
        LaunchedEffect(Unit) {
            val currentVersion = AppConstants.VERSION_NAME
            if (appValues.lastSeenVersion.get() != currentVersion) {
                appValues.lastSeenVersion.set(currentVersion)
            }
        }

        LaunchedEffect(TestUpdateController.showTestOnboarding) {
            if (TestUpdateController.showTestOnboarding) {
                dialog.open(full = true) {
                    UpdateOnboardingContent(
                        releaseNotes = TestUpdateController.testInfo.releaseNotesData!!,
                        appValues = appValues,
                        onDismiss = {
                            TestUpdateController.showTestOnboarding = false
                            dialog.close()
                        },
                        onNavigate = { _ ->
                            TestUpdateController.showTestOnboarding = false
                            dialog.close()
                        }
                    )
                }
            }
        }
        
        val notificationService = rememberAppNotificationService()

        CompositionLocalProvider(
            LocalNotificationService provides notificationService
        ) {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .background(colorScheme.background)
            ) {
                SeasonalThemeBackground(modifier = Modifier.fillMaxSize())

                val isLandscape = maxWidth > maxHeight && maxWidth >= 480.dp
                val isWideScreen = isDesktop || maxWidth >= 760.dp || isLandscape
                Auditor.debug(navTag, "BoxWithConstraints: maxWidth=$maxWidth, maxHeight=$maxHeight, isLandscape=$isLandscape, isWideScreen=$isWideScreen")

                if (isWideScreen) {
                    Row(
                        Modifier.fillMaxSize()
                    ) {
                        Box(
                            modifier = Modifier
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(
                                        WindowInsetsSides.Vertical + WindowInsetsSides.Start
                                    )
                                )
                                .consumeWindowInsets(WindowInsets.systemBars)
                        ) {
                            SideNavBar(
                                navigator = navigator,
                                screens = screens,
                                modifier = Modifier.padding(start = 8.dp, end = 8.dp)
                            ) {
                                if (!devFeaturesEnabled!!) null
                                else NavAction("Для разработчиков", WHATIcons.FrameBug) {
                                    Analytics.logDevPanelOpen()
                                    navigator.c.navigate(DevProvider)
                                }
                            }
                        }

                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.End)
                                )
                        ) {
                            NavigationHost(
                                modifier = Modifier.fillMaxSize(),
                                navigator = navigator,
                                start = ScheduleProvider()
                            ) {
                                this.childrenRegistry()
                            }
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize()) {
                        NavigationHost(
                            modifier = Modifier.fillMaxSize(),
                            navigator = navigator,
                            start = ScheduleProvider()
                        ) {
                            this.childrenRegistry()
                        }

                        AnimatedEnter(
                            modifier = Modifier.align(Alignment.BottomCenter)
                        ) {
                            BottomNavBar(
                                navigator = navigator,
                                screens = screens,
                            ) {
                                if (!devFeaturesEnabled!!) null
                                else NavAction("Для разработчиков", WHATIcons.FrameBug) {
                                    Analytics.logDevPanelOpen()
                                    navigator.c.navigate(DevProvider)
                                }
                            }
                        }
                    }
                }

                notificationService.content(
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 8.dp)
                        .zIndex(99f)
                )

                if ((isMandatory && updateInfo != null && appUpdateManager != null) || TestUpdateController.showTestScreen) {
                    val activeInfo = if (TestUpdateController.showTestScreen) TestUpdateController.testInfo else updateInfo!!
                    val activeManager = if (TestUpdateController.showTestScreen) TestUpdateController.mockManager else appUpdateManager!!
                    MandatoryUpdateScreen(
                        info = activeInfo,
                        manager = activeManager,
                        isRuStore = installSource == InstallSource.RuStore,
                        onExitApp = {
                            if (TestUpdateController.showTestScreen) {
                                TestUpdateController.showTestScreen = false
                            } else {
                                appCloser?.exit()
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(100f)
                    )
                }
            }
        }
    }
}
package app.what.compose
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.LogCat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.Analytics
import app.what.navigation.core.NavigationHost
import app.what.schedule.data.local.settings.ProvideGLobalAppValues
import app.what.navigation.core.ProvideGlobalSheet
import app.what.navigation.core.rememberHostNavigator
import androidx.compose.runtime.getValue
import app.what.foundation.theming.client.SeasonalThemeManager
import app.what.foundation.theming.ui.ProvideSeasonalTheme
import app.what.schedule.features.settings.navigation.buildSeasonalThemeAppContext
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.features.main.navigation.MainProvider
import app.what.schedule.features.main.navigation.mainRegistry
import app.what.schedule.features.newsDetail.navigation.newsDetailRegistry
import app.what.schedule.features.onboarding.navigation.OnboardingProvider
import app.what.schedule.features.onboarding.navigation.onboardingRegistry
import app.what.compose.theme.AppTheme
import org.koin.compose.koinInject

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier

@Composable
fun App(
    headerBanner: @Composable () -> Unit = {}
) {
    val navigator = rememberHostNavigator()
    val settings = koinInject<AppValues>()
    val seasonalThemeManager = koinInject<SeasonalThemeManager>()
    val holidayDecoration by settings.holidayDecoration.collect()
    val themeOverride by settings.devSeasonalThemeOverride.collect()
    val useAnimation by settings.useAnimation.collect()

    val navTag = buildTag(LogScope.CORE, LogCat.NAV)

    LaunchedEffect(Unit) {
        navigator.c.addOnDestinationChangedListener { _, destination, _ ->
            Auditor.debug(navTag, "Root Nav: ${destination.route}")
            Analytics.logScreenView(destination.route ?: "no route")
        }
    }

    ProvideGLobalAppValues(settings) {
        AppTheme(settings) {
            ProvideSeasonalTheme(
                manager = seasonalThemeManager,
                appContext = buildSeasonalThemeAppContext(),
                enabled = holidayDecoration != false,
                animated = useAnimation != false,
                overrideThemeId = themeOverride
            ) {
                ProvideAppDialog {
                    ProvideGlobalSheet {
                        Column(Modifier.fillMaxSize()) {
                            headerBanner()
                            NavigationHost(
                                modifier = Modifier.fillMaxSize(),
                                navigator = navigator,
                                start = if (settings.isFirstLaunch.get() == true) OnboardingProvider
                                else MainProvider
                            ) {
                                Auditor.debug(navTag, "Root NavigationHost registry executing: mainRegistry, newsDetailRegistry, onboardingRegistry")
                                this.mainRegistry()
                                this.newsDetailRegistry()
                                this.onboardingRegistry()
                            }
                        }
                    }
                }
            }
        }
    }
}

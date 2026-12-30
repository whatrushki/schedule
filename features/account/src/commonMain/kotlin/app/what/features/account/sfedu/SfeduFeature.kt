package app.what.schedule.features.insts.sfedu
import app.what.schedule.features.news.navigation.NewsProvider
import app.what.schedule.features.newsDetail.navigation.NewsDetailProvider

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.navigation.compose.composable
import app.what.foundation.core.Feature
import app.what.navigation.core.NavigationHost
import app.what.navigation.core.rememberHostNavigator
import app.what.navigation.core.rememberNavigator
import app.what.schedule.features.insts.sfedu.domain.SfeduController
import app.what.schedule.features.insts.sfedu.domain.models.SfeduAction
import app.what.schedule.features.insts.sfedu.domain.models.SfeduEvent
import app.what.schedule.features.insts.sfedu.navigation.SFEDUAuthProvider
import app.what.schedule.features.insts.sfedu.navigation.SFEDUMainProvider
import app.what.schedule.features.insts.sfedu.presentation.pages.SfeduLoginScreen
import app.what.schedule.features.insts.sfedu.presentation.pages.SfeduMainScreen
import app.what.schedule.features.schedule.navigation.ScheduleProvider
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named

import app.what.foundation.services.AppLogger.Companion.Auditor

fun sfeduControllerQualifier(institutionId: String) =
    named("${institutionId.lowercase()}AccountController")

private fun sfeduInstitutionLabel(institutionId: String): String = when (institutionId.lowercase()) {
    "sfedu_ifispn" -> "ЮФУ (ИФиСПН)"
    "sfedu" -> "ЮФУ (Мехмат)"
    else -> "ЮФУ"
}

class SfeduFeature(
    val institutionId: String = "sfedu"
) : Feature<SfeduController, SfeduEvent>(), KoinComponent {
    override val controller: SfeduController by inject(qualifier = sfeduControllerQualifier(institutionId))

    @Composable
    override fun content(modifier: Modifier) {
        SfeduAccountContent(modifier, institutionId, controller, listener)
    }
}

@Composable
fun SfeduAccountContent(
    modifier: Modifier = Modifier,
    institutionId: String = "sfedu",
    controller: SfeduController = org.koin.compose.koinInject(qualifier = sfeduControllerQualifier(institutionId)),
    listener: (SfeduEvent) -> Unit = { controller.obtainEvent(it) }
) {
    val action = controller.collectActions()
    val state = controller.collectStates()
    val nav = rememberHostNavigator()
    val midNav = rememberNavigator(1)
    val globalNav = rememberNavigator(2)

    Auditor.debug("SfeduFeature", "SfeduAccountContent($institutionId) composed: isAuthorized=${state.value.isAuthorized}, modifier=$modifier")

    NavigationHost(
        modifier,
        start = if (state.value.isAuthorized) SFEDUMainProvider else SFEDUAuthProvider,
        navigator = nav,
    ) {
        composable<SFEDUAuthProvider> {
            SfeduLoginScreen(
                state = state,
                listener = listener,
                institutionLabel = sfeduInstitutionLabel(institutionId)
            )
        }

        composable<SFEDUMainProvider> {
            SfeduMainScreen(
                state = state,
                listener = listener,
                controller = controller,
                institutionId = institutionId
            )
        }
    }

    LaunchedEffect(action.value) {
        val ac = action.value ?: return@LaunchedEffect

        when (ac) {
            is SfeduAction.OpenSchedule -> midNav.c.navigate(
                ScheduleProvider(
                    ac.search.name,
                    ac.search.id,
                    true
                )
            )

            is SfeduAction.OpenNews -> midNav.c.navigate(NewsProvider)

            is SfeduAction.OpenNewDetail -> globalNav.c.navigate(
                NewsDetailProvider(
                    ac.id, ac.url, ac.bannerUrl, ac.title, ac.description
                )
            )

            SfeduAction.OpenAuth -> nav.c.navigate(SFEDUAuthProvider) {
                popUpTo(0) { inclusive = true }
            }

            SfeduAction.OpenMain -> nav.c.navigate(SFEDUMainProvider) {
                popUpTo(0) { inclusive = true }
            }
        }

        controller.clearAction()
    }
}

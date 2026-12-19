package app.what.schedule.features.settings.navigation

import androidx.compose.runtime.Composable
import app.what.domain.constants.AppConstants
import app.what.foundation.delivery.client.DeliveryAppContext
import app.what.foundation.delivery.client.DeliveryClient
import app.what.foundation.delivery.model.DeliveryNotification
import app.what.foundation.delivery.ui.SurveyContent
import app.what.foundation.theming.client.SeasonalThemeAppContext
import app.what.foundation.ui.controllers.DialogController
import app.what.foundation.utils.isDesktop
import app.what.schedule.data.local.settings.AppValues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface DeliveryDeepLink {
    val requestId: Long

    data class Notifications(override val requestId: Long) : DeliveryDeepLink
    data class Survey(val surveyId: String, override val requestId: Long) : DeliveryDeepLink
    data class Settings(override val requestId: Long) : DeliveryDeepLink
}

object DeliveryLaunchTarget {
    private val _pending = MutableStateFlow<DeliveryDeepLink?>(null)
    val pending = _pending.asStateFlow()

    private var counter = 1L

    fun requestNotifications(): DeliveryDeepLink {
        val target = DeliveryDeepLink.Notifications(counter++)
        _pending.value = target
        return target
    }

    fun requestSurvey(surveyId: String): DeliveryDeepLink {
        val target = DeliveryDeepLink.Survey(surveyId, counter++)
        _pending.value = target
        return target
    }

    fun requestSettings(): DeliveryDeepLink {
        val target = DeliveryDeepLink.Settings(counter++)
        _pending.value = target
        return target
    }

    fun consume(requestId: Long) {
        if (_pending.value?.requestId == requestId) {
            _pending.value = null
        }
    }

    fun handleUri(uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        val normalized = uriString.trim()
        val prefix = "whatschedule://"
        if (!normalized.startsWith(prefix, ignoreCase = true)) return false

        val withoutScheme = normalized.substring(prefix.length)
        val pathPart = withoutScheme.substringBefore('?').substringBefore('#')
        val segments = pathPart.split('/').filter { it.isNotBlank() }
        val host = segments.firstOrNull()?.lowercase() ?: return false

        return when (host) {
            "notifications" -> {
                requestNotifications()
                true
            }
            "survey" -> {
                val id = segments.getOrNull(1)?.takeIf { it.isNotBlank() }
                if (id != null) requestSurvey(id) else requestNotifications()
                true
            }
            "settings" -> {
                requestSettings()
                true
            }
            else -> false
        }
    }
}

private fun parseAppVersionCode(versionName: String): Int {
    val parts = versionName.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val major = parts.getOrElse(0) { 0 }
    val minor = parts.getOrElse(1) { 0 }
    val patch = parts.getOrElse(2) { 0 }
    return major * 10000 + minor * 100 + patch
}

fun buildDeliveryAppContext(appValues: AppValues): DeliveryAppContext = DeliveryAppContext(
    appId = "app.what.schedule",
    versionCode = parseAppVersionCode(AppConstants.VERSION_NAME),
    institutionId = appValues.institution.get().orEmpty(),
    platform = if (isDesktop) "desktop" else "android",
    language = "ru"
)

fun buildSeasonalThemeAppContext(): SeasonalThemeAppContext = SeasonalThemeAppContext(
    appId = "app.what.schedule",
    versionCode = parseAppVersionCode(AppConstants.VERSION_NAME),
    platform = if (isDesktop) "desktop" else "android"
)

@Composable
fun DeliverySurveyDialogBody(
    notification: DeliveryNotification,
    deliveryClient: DeliveryClient,
    appValues: AppValues,
    onClose: () -> Unit
) {
    val srv = notification.survey ?: return
    SurveyContent(
        survey = srv,
        deliveryClient = deliveryClient,
        userId = appValues.userId.get()?.ifBlank { "anonymous_user" } ?: "anonymous_user",
        appId = "app.what.schedule",
        appVersion = AppConstants.VERSION_NAME,
        institution = appValues.institution.get().orEmpty(),
        inBottomSheet = false,
        onSubmitted = {
            deliveryClient.markSurveyCompleted(notification.id)
        },
        onDismiss = onClose,
        onSubmitSuccess = onClose
    )
}

fun DialogController.openDeliverySurvey(
    notification: DeliveryNotification,
    deliveryClient: DeliveryClient,
    appValues: AppValues,
    pushOnStack: Boolean = false
) {
    if (notification.survey == null) return
    if (pushOnStack) {
        push(full = true, cancellable = true) {
            DeliverySurveyDialogBody(
                notification = notification,
                deliveryClient = deliveryClient,
                appValues = appValues,
                onClose = { pop() }
            )
        }
    } else {
        open(full = true, cancellable = true) {
            DeliverySurveyDialogBody(
                notification = notification,
                deliveryClient = deliveryClient,
                appValues = appValues,
                onClose = { close() }
            )
        }
    }
}

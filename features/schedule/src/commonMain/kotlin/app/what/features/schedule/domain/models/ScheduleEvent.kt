package app.what.schedule.features.schedule.domain.models

import app.what.domain.models.ScheduleSearch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ScheduleDeepLink(
    val institutionId: String? = null,
    val targetDate: String? = null,
    val requestId: Long = 0L
)

object ScheduleLaunchTarget {
    var pendingDayDate: String? = null

    private val _pendingNav = MutableStateFlow<ScheduleDeepLink?>(null)
    val pendingNav = _pendingNav.asStateFlow()

    private var counter = 1L

    fun request(institutionId: String? = null, targetDate: String? = null): ScheduleDeepLink {
        if (!targetDate.isNullOrBlank()) {
            pendingDayDate = targetDate
        }
        val link = ScheduleDeepLink(
            institutionId = institutionId?.lowercase()?.takeIf { it.isNotBlank() },
            targetDate = targetDate?.takeIf { it.isNotBlank() },
            requestId = counter++
        )
        _pendingNav.value = link
        return link
    }

    fun consumeNav(requestId: Long) {
        if (_pendingNav.value?.requestId == requestId) {
            _pendingNav.value = null
        }
    }
}

sealed interface ScheduleEvent {
    object Init : ScheduleEvent
    object UpdateSchedule : ScheduleEvent
    object OnRefresh : ScheduleEvent
    object OnRefreshSearches : ScheduleEvent
    object OnCloudSync : ScheduleEvent
    class OnSearchClicked(val value: ScheduleSearch, val targetDate: String? = null) : ScheduleEvent
    class OnSearchLongPressed(val value: ScheduleSearch) : ScheduleEvent
    class SelectDayDate(val date: String?) : ScheduleEvent
}

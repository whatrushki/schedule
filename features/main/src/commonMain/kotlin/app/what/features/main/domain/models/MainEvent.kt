package app.what.schedule.features.main.domain.models

sealed interface MainEvent {
    data object RequestOpenAccount : MainEvent
}

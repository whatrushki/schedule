package app.what.features.schedule.di

import app.what.foundation.delivery.client.DeliveryClient
import app.what.foundation.theming.client.SeasonalThemeManager
import app.what.schedule.features.schedule.domain.ScheduleController
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val scheduleFeatureModule = module {
    singleOf(::ScheduleController)
    single { DeliveryClient(httpClient = get(), storage = get()) }
    single { SeasonalThemeManager(httpClient = get(), storage = get()) }
}

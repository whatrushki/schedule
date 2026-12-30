package app.what.features.account.di

import app.what.foundation.core.Feature
import app.what.schedule.features.insts.dgtu.DgtuFeature
import app.what.schedule.features.insts.dgtu.domain.DgtuController
import app.what.schedule.features.insts.rksi.RksiFeature
import app.what.schedule.features.insts.rksi.domain.RksiController
import app.what.schedule.features.insts.sfedu.SfeduFeature
import app.what.schedule.features.insts.sfedu.domain.SfeduController
import app.what.schedule.features.insts.sfedu.sfeduControllerQualifier
import org.koin.core.module.dsl.singleOf
import org.koin.core.qualifier.named
import org.koin.dsl.module

val accountFeatureModule = module {
    singleOf(::DgtuController)
    single<Feature<*, *>>(named("dgtuAccount")) { DgtuFeature() }

    singleOf(::RksiController)
    single<Feature<*, *>>(named("rksiAccount")) { RksiFeature() }

    single(sfeduControllerQualifier("sfedu")) {
        SfeduController(
            institutionManager = get(),
            gradeClient = get(),
            appValues = get(),
            institutionId = "sfedu",
            institutionShortName = "ЮФУ (Мехмат)"
        )
    }
    single<Feature<*, *>>(named("sfeduAccount")) { SfeduFeature("sfedu") }

    single(sfeduControllerQualifier("sfedu_ifispn")) {
        SfeduController(
            institutionManager = get(),
            gradeClient = get(),
            appValues = get(),
            institutionId = "sfedu_ifispn",
            institutionShortName = "ЮФУ (ИФиСПН)"
        )
    }
    single<Feature<*, *>>(named("sfeduIfispnAccount")) { SfeduFeature("sfedu_ifispn") }
}

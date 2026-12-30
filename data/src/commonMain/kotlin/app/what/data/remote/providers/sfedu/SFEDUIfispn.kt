package app.what.schedule.data.remote.providers.sfedu

import app.what.data.adapters.AdaptedNewsService
import app.what.data.adapters.AdaptedScheduleService
import app.what.data.remote.CloudScheduleClient
import app.what.domain.models.MetaInfo
import app.what.domain.models.SourceType
import app.what.foundation.core.Feature
import app.what.schedule.core.cache.FileCache
import app.what.schedule.data.remote.api.Institution
import app.what.schedule.data.remote.api.NewsService
import app.what.schedule.data.remote.api.ScheduleService
import app.what.schedule.sfedu.SFEDUNewsClient
import app.what.schedule.sfedu.ifispn.SFEDUIfispnScheduleClient
import app.what.schedule.core.pdf.PdfReader
import io.ktor.client.HttpClient
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.qualifier.named

private val SFEDUIfispnMetadata
    get() = MetaInfo(
        id = "sfedu_ifispn",
        name = "ЮФУ (ИФиСПН)",
        fullName = "Южный федеральный университет (Институт философии и социально-политических наук)",
        description = "ЮФУ (ИФиСПН) — расписание занятий из PDF, новости и БРС",
        sourceTypes = setOf(SourceType.PARSER, SourceType.PDF),
        sourceUrl = "https://sfedu.ru/s7/schedule?esEsId=3&tfTfId=1"
    )

class SFEDUIfispn(
    httpClient: HttpClient,
    scheduleClient: SFEDUIfispnScheduleClient,
    cloudClient: CloudScheduleClient? = null
) : Institution {
    companion object Factory : Institution.Factory, KoinComponent {
        override val metadata by lazy { SFEDUIfispnMetadata }
        override fun create(): Institution {
            val client: HttpClient = get()
            val fileCache: FileCache = get()
            val pdfReader = getKoin().getOrNull<PdfReader>()
            val scheduleClient = SFEDUIfispnScheduleClient(
                client = client,
                fileCache = fileCache,
                pdfReader = pdfReader
            )
            val cloudClient = CloudScheduleClient(metadata.id, client)
            return SFEDUIfispn(client, scheduleClient, cloudClient)
        }
    }

    override val metadata: MetaInfo = Factory.metadata
    override val scheduleService: ScheduleService = AdaptedScheduleService(scheduleClient, cloudClient)
    override val newsService: NewsService =
        AdaptedNewsService(SFEDUNewsClient(httpClient))
    override val accountFeature: Feature<*, *>?
        get() = getKoin().getOrNull(named("sfeduIfispnAccount"))
}

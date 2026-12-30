package app.what.schedule.data.remote.providers.rkk

import app.what.data.adapters.AdaptedNewsService
import app.what.data.adapters.AdaptedScheduleService
import app.what.data.remote.CloudScheduleClient
import app.what.domain.models.MetaInfo
import app.what.domain.models.SourceType
import app.what.foundation.core.Feature
import app.what.schedule.core.cache.FileCache
import app.what.schedule.core.pdf.PdfReader
import app.what.schedule.data.remote.api.Institution
import app.what.schedule.data.remote.api.NewsService
import app.what.schedule.data.remote.api.ScheduleService
import app.what.schedule.rkk.RKKNewsClient
import app.what.schedule.rkk.RKKScheduleClient
import io.ktor.client.HttpClient
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

private val RKKMetadata
    get() = MetaInfo(
        id = "rkk",
        name = "РКК",
        fullName = "Ростовский колледж культуры",
        description = "РКК — расписание занятий очной формы (PDF) и новости колледжа",
        sourceTypes = setOf(SourceType.PARSER, SourceType.PDF),
        sourceUrl = "https://rk-culture.ru/raspisanie_zanyatiy_ochniki"
    )

class RKK(
    httpClient: HttpClient,
    scheduleClient: RKKScheduleClient,
    cloudClient: CloudScheduleClient? = null
) : Institution {
    companion object Factory : Institution.Factory, KoinComponent {
        override val metadata by lazy { RKKMetadata }
        override fun create(): Institution {
            val client: HttpClient = get()
            val fileCache: FileCache = get()
            val pdfReader = getKoin().getOrNull<PdfReader>()
            val scheduleClient = RKKScheduleClient(
                client = client,
                fileCache = fileCache,
                pdfReader = pdfReader
            )
            val cloudClient = CloudScheduleClient(metadata.id, client)
            return RKK(client, scheduleClient, cloudClient)
        }
    }

    override val metadata: MetaInfo = Factory.metadata
    override val scheduleService: ScheduleService = AdaptedScheduleService(scheduleClient, cloudClient)
    override val newsService: NewsService = AdaptedNewsService(RKKNewsClient(httpClient))
    override val accountFeature: Feature<*, *>? = null
}

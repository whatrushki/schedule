package app.what.schedule.rkk

import app.what.schedule.core.cache.FileCache
import app.what.schedule.core.cache.NoOpFileCache
import app.what.schedule.core.pdf.PdfReader
import io.ktor.client.HttpClient

class RKKProvider(
    client: HttpClient,
    baseUrl: String = "https://rk-culture.ru",
    fileCache: FileCache = NoOpFileCache(),
    pdfReader: PdfReader? = null,
    log: ((String) -> Unit)? = null
) {
    val scheduleClient = RKKScheduleClient(
        client = client,
        baseUrl = baseUrl,
        fileCache = fileCache,
        pdfReader = pdfReader,
        log = log
    )
    val newsClient = RKKNewsClient(
        client = client,
        baseUrl = baseUrl,
        log = log
    )
}

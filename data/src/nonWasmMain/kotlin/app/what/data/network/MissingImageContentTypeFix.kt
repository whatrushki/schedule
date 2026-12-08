package app.what.data.network

import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.statement.HttpReceivePipeline
import io.ktor.client.statement.HttpResponse
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlin.coroutines.CoroutineContext

private val IMAGE_MIME_BY_EXTENSION = mapOf(
    "webp" to "image/webp",
    "png" to "image/png",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "jfif" to "image/jpeg",
    "gif" to "image/gif",
    "bmp" to "image/bmp",
    "svg" to "image/svg+xml"
)

@OptIn(InternalAPI::class)
private class PatchedContentTypeHttpResponse(
    private val delegate: HttpResponse,
    override val headers: Headers
) : HttpResponse() {
    override val call: HttpClientCall get() = delegate.call
    override val status: HttpStatusCode get() = delegate.status
    override val version: HttpProtocolVersion get() = delegate.version
    override val requestTime: GMTDate get() = delegate.requestTime
    override val responseTime: GMTDate get() = delegate.responseTime
    override val rawContent: ByteReadChannel get() = delegate.rawContent
    override val coroutineContext: CoroutineContext get() = delegate.coroutineContext
}

/**
 * Некоторые серверы (например www.rgups.ru) отдают .webp-изображения без заголовка Content-Type.
 * Подставляем MIME по расширению пути, чтобы Coil/сетевые потребители корректно определяли формат.
 */
fun HttpClient.installMissingImageContentTypeFix(): HttpClient = apply {
    receivePipeline.intercept(HttpReceivePipeline.Before) { subject ->
        if (!subject.headers[HttpHeaders.ContentType].isNullOrBlank()) return@intercept

        val ext = subject.call.request.url.encodedPath
            .substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase()
        val inferredMime = IMAGE_MIME_BY_EXTENSION[ext] ?: return@intercept

        val patchedHeaders = Headers.build {
            appendAll(subject.headers)
            append(HttpHeaders.ContentType, inferredMime)
        }
        proceedWith(PatchedContentTypeHttpResponse(subject, patchedHeaders))
    }
}

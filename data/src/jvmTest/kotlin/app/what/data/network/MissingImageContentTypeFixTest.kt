package app.what.data.network

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class MissingImageContentTypeFixTest {

    @Test
    fun `infers image webp Content-Type when server omits header`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/photo.1140x1140.webp") { ex ->
            val payload = byteArrayOf(0x52, 0x49, 0x46, 0x46)
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.createContext("/with-ct.png") { ex ->
            val payload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            ex.responseHeaders.add("Content-Type", "image/png")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()

        val client = HttpClient(CIO).installMissingImageContentTypeFix()
        try {
            val webpResp = client.get("http://127.0.0.1:${server.address.port}/photo.1140x1140.webp")
            assertEquals("image/webp", webpResp.headers[HttpHeaders.ContentType])

            val pngResp = client.get("http://127.0.0.1:${server.address.port}/with-ct.png")
            assertEquals("image/png", pngResp.headers[HttpHeaders.ContentType])
        } finally {
            client.close()
            server.stop(0)
        }
    }
}

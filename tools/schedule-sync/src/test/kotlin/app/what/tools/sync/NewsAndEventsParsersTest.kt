package app.what.tools.sync

import app.what.schedule.core.models.NewContentBlockDto
import app.what.schedule.dgtu.models.ApiResponse
import app.what.schedule.dgtu.models.DGTUApi
import app.what.schedule.rgups.RGUPSNewsClient
import app.what.schedule.sfedu.SFEDUNewsClient
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NewsAndEventsParsersTest {

    private val apiJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        coerceInputValues = true
    }

    @Test
    fun `DGTU EventListForCalendar and Event detail json deserialize properly`() {
        val listPayload = """
            {
              "data": [
                {
                  "eventID": 1971,
                  "name": "Кураторский час с психологом",
                  "description": "Встреча с учебными группами",
                  "tags": "цпп",
                  "color": "#D219AA",
                  "place": "8-701",
                  "aud": "",
                  "dateStart": "2031-11-14T15:00:00",
                  "dateEnd": "2031-11-14T16:00:00",
                  "registration": true,
                  "limitParticipants": 50,
                  "typeEventID": 38,
                  "typeEvent": "Центра психологической \r\nподдержки",
                  "level": "Внутривузовский",
                  "format": "Очный",
                  "initiators": [{"userID": 9792, "name": "Евдокимова А. В.", "photo": "/photoP/9792.jpeg"}],
                  "participant": false
                }
              ],
              "state": 1,
              "msg": "OK"
            }
        """.trimIndent()

        val listResp = apiJson.decodeFromString<ApiResponse<List<DGTUApi.Models.Event>>>(listPayload)
        assertEquals(1, listResp.data.size)
        assertEquals(1971, listResp.data.first().eventId)
        assertEquals("8-701", listResp.data.first().place)

        val detailPayload = """
            {
              "data": {
                "eventID": 1971,
                "name": "Кураторский час с психологом",
                "description": "Встреча",
                "dateStart": "2031-11-14T15:00:00",
                "dateEnd": "2031-11-14T16:00:00",
                "place": "8-701",
                "registration": true,
                "target": "психогигиена",
                "entryBefore": "2031-11-14T20:00:00",
                "noCancelRecord": false,
                "isDelete": false,
                "initiators": [{"userID": 9792, "name": "Евдокимова А. В.", "photo": "/photoP/9792.jpeg"}],
                "level": {"levelID": 5, "name": "Внутривузовский"},
                "typeEvent": {"typeID": 38, "name": "Центра психологической \r\nподдержки"},
                "format": {"id": 1, "name": "Очный"},
                "status": {"id": 3, "name": "Опубликовано"}
              },
              "state": 1,
              "msg": "Мероприятия"
            }
        """.trimIndent()

        val detailResp = apiJson.decodeFromString<ApiResponse<DGTUApi.Events.EventDetailDto>>(detailPayload)
        assertEquals(1971L, detailResp.data.eventId)
        assertEquals("Внутривузовский", detailResp.data.level?.name)
        assertEquals("Евдокимова А. В.", detailResp.data.initiators.first().name)
    }

    @Test
    fun `SFEDUNewsClient parses new mmcs sfedu layout without duplicating on page 2`() = runBlocking {
        val html = """
            <html><body>
              <div class="news-cards" id="news-cards">
                <article class="news-item">
                  <div class="news-photo"><img src="news-photos/news-olympiad.jpeg" alt="Олимпиада"></div>
                  <div class="news-body">
                    <div class="news-item-top">
                      <span class="news-tag">Олимпиада · ИИ</span>
                      <span class="news-date">12 декабря 2026</span>
                    </div>
                    <h3>Олимпиада по программированию</h3>
                    <p>Мехмат ЮФУ приглашает учащихся 9–11 классов.</p>
                    <div class="news-meta">
                      <div><strong>Начало</strong>14:00</div>
                      <div><strong>Место</strong>ул. Мильчакова, 8а</div>
                    </div>
                    <div class="news-item-actions">
                      <a href="https://forms.gle/test" class="btn btn-primary">Зарегистрироваться</a>
                    </div>
                  </div>
                </article>
              </div>
            </body></html>
        """.trimIndent()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val bytes = html.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()

        val httpClient = HttpClient(CIO)
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val client = SFEDUNewsClient(httpClient, baseUrl = baseUrl)

            val page1 = client.getNews(1)
            assertEquals(1, page1.size)
            val item = page1.first()
            assertEquals("Олимпиада по программированию", item.title)
            assertEquals(LocalDate(2026, 12, 12), item.date)
            assertEquals("$baseUrl/news-photos/news-olympiad.jpeg", item.imageUrl)
            assertEquals(listOf("Олимпиада · ИИ"), item.tags)

            val page2 = client.getNews(2)
            assertTrue(page2.isEmpty(), "Modern landing page without pagination should return empty on page 2")

            val detail = client.getNewDetail(item.id)
            assertEquals("Олимпиада по программированию", detail.title)
            assertTrue(detail.contentBlocks.isNotEmpty(), "Detail content blocks must preserve card body & meta")
        } finally {
            httpClient.close()
            server.stop(0)
        }
    }

    @Test
    fun `RGUPSNewsClient parses webp images nested inside div alongside paragraphs`() {
        val html = """
            <html><body>
              <h1>Встреча в РГУПС</h1>
              <time class="publication-time">07.12.2026</time>
              <div class="text">
                <div>
                  <p>Текст новости.</p>
                  <img src='/site/assets/files/239630/img_0496.1140x1140.webp'>
                </div>
                <figure>
                  <img data-src="site/assets/files/239630/img_0498.1140x1140.webp">
                </figure>
              </div>
            </body></html>
        """.trimIndent()

        val detail = RGUPSNewsClient().parseNewsDetail(html, "https://www.rgups.ru/news/test/")
        assertEquals(2, detail.images.size)
        assertEquals("https://www.rgups.ru/site/assets/files/239630/img_0496.1140x1140.webp", detail.images[0])
        assertEquals("https://www.rgups.ru/site/assets/files/239630/img_0498.1140x1140.webp", detail.images[1])
        assertTrue(detail.contentBlocks.any { it is NewContentBlockDto.ImageCarousel })
    }
}

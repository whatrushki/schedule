package app.what.schedule.dgtu

import app.what.schedule.dgtu.models.ApiResponse
import app.what.schedule.dgtu.models.DGTUApi
import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DGTUMailSerializationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    @Test
    fun `parses inbox mail payload when nullable teacher and group fields are null or omitted`() {
        val sampleJson = """
        {
            "state": 1,
            "msg": null,
            "data": {
                "page": 1,
                "totalPages": 1,
                "hiddenNextPage": true,
                "showParent": false,
                "messages": [
                    {
                        "id": 1001,
                        "folderID": null,
                        "recipientID": 500,
                        "recipientsCount": 1,
                        "photoLinkRecipientID": null,
                        "photoLinkUserID": null,
                        "isDelete": 0,
                        "dateRead": null,
                        "starMessage": null,
                        "userIdFromMessage": "Иванов И.И.",
                        "userIdGroupFromMessage": null,
                        "userIdGroupToMessage": null,
                        "userIdToMessage": null,
                        "emailUserID": null,
                        "emailRecipientID": null,
                        "messageID": 9001,
                        "dispatchDate": "2026-12-15T10:20:30+03:00",
                        "userID": 42,
                        "typeID": 1,
                        "typeName": null,
                        "theme": "Важное объявление",
                        "messageName": null,
                        "messageIsDelete": null,
                        "files": null,
                        "message": {
                            "messageID": 9001,
                            "userID": 42,
                            "theme": "Важное объявление",
                            "htmlMessage": "<p>Текст письма</p>",
                            "markdownMessage": null,
                            "message": "Текст письма",
                            "dispatchDate": "2026-12-15 10:20:30"
                        }
                    }
                ]
            }
        }
        """.trimIndent()

        val parsed = json.decodeFromString<ApiResponse<DGTUApi.Mails.GetAllResponse>>(sampleJson)
        val data = parsed._data
        assertNotNull(data)
        assertTrue(data.hiddenNextPage)
        assertEquals(1, data.messageThreads.size)

        val thread = data.messageThreads.first()
        assertEquals(1001, thread.id)
        assertEquals("", thread.userIdGroupFromMessage)
        assertEquals("", thread.emailUserID)
        assertEquals("", thread.photoLinkUserID)
        assertEquals("Важное объявление", thread.theme)
        assertEquals("Текст письма", thread.message.message)
        assertTrue(thread.files.isEmpty())
    }

    @Test
    fun `generateImageLink handles empty placeholders and relative paths cleanly`() {
        val client = DGTUAccountClient(HttpClient())
        assertEquals("", client.generateImageLink(""))
        assertEquals("", client.generateImageLink("/photo/"))
        assertEquals("", client.generateImageLink("/photoP/"))
        assertEquals(
            "https://lk.donstu.ru/api/UserInfo/Photo?userID=42",
            client.generateImageLink("/api/UserInfo/Photo?userID=42")
        )
        assertFalse(client.generateImageLink("api/UserInfo/Photo").endsWith("//api/UserInfo/Photo"))
    }

    @Test
    fun `parses zachBook when markNumber and nullable item fields are null`() {
        val sampleJson = """
        {
            "state": 1,
            "msg": null,
            "data": {
                "studentName": "Петров П.П.",
                "recordbook": "220123",
                "avgPoint": 4.6,
                "currentSem": 1,
                "markCountStatistic": [
                    { "mark": "Отл", "count": 5, "percent": 50.0 }
                ],
                "avgCourseStatistic": [
                    { "course": 1, "avg": 4.6 }
                ],
                "zachBook": [
                    {
                        "key": 0,
                        "course": 1,
                        "sem": 1,
                        "session": 1,
                        "dis": "Проектирование информационных систем",
                        "mark": null,
                        "hours": 108,
                        "vedID": null,
                        "block": null,
                        "controlForm": "Экзамен",
                        "date": null,
                        "teacherName": null,
                        "year": "2026-2027",
                        "markNumber": null,
                        "zet": null,
                        "closed": false
                    }
                ]
            }
        }
        """.trimIndent()

        val parsed = json.decodeFromString<ApiResponse<DGTUApi.ZachBook.GetResponse>>(sampleJson)
        val data = parsed._data
        assertNotNull(data)
        assertEquals(1, data.zachBook.size)
        val item = data.zachBook.first()
        assertEquals("Проектирование информационных систем", item.dis)
        assertEquals("", item.mark)
        assertEquals(0, item.markNumber)
        assertEquals("", item.teacherName)
        assertEquals(0f, item.zet)
    }
}

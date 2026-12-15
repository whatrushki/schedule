package app.what.schedule.dgtu

import app.what.schedule.core.network.setData
import app.what.schedule.dgtu.models.ApiResponse
import app.what.schedule.dgtu.models.DGTUApi
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlin.math.absoluteValue

class DGTUAccountClient(
    private val client: HttpClient,
    private val accountBaseUrl: String = "https://lk.donstu.ru/api"
) {
    private val queryJson = Json { encodeDefaults = true }

    fun generateImageLink(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed == "/photo/" || trimmed == "/photoP/") return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        val host = try {
            Url(accountBaseUrl).host
        } catch (_: Exception) {
            "lk.donstu.ru"
        }
        val normalizedPath = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "https://$host$normalizedPath"
    }

    suspend fun auth(
        login: String,
        password: String,
        fingerprint: String
    ): ApiResponse<ApiResponse<DGTUApi.Auth.LoginResponse>> = client.post("$accountBaseUrl/tokenauth") {
        contentType(ContentType.Application.Json)
        setBody(DGTUApi.Auth.Login(login, password, fingerprint))
    }.body()

    suspend fun getUnreadMessagesId(token: String): ApiResponse<DGTUApi.Mails.GetUnreadIdsResponse> =
        client.get("$accountBaseUrl/Mail/CheckMail") {
            bearerAuth(token)
        }.body()

    suspend fun getMails(
        token: String,
        data: DGTUApi.Mails.GetAllRequest
    ): ApiResponse<DGTUApi.Mails.GetAllResponse> = client.get("$accountBaseUrl/Mail/InboxMail") {
        bearerAuth(token)
        setData(data, queryJson)
    }.body()

    suspend fun getDetailMail(
        token: String,
        threadId: Int,
        messageId: Int
    ): ApiResponse<DGTUApi.Mails.GetAllResponse> = client.get("$accountBaseUrl/Mail/InboxMail") {
        bearerAuth(token)
        parameter("id", threadId)
        parameter("messageID", messageId)
        parameter("type", "0")
    }.body()

    suspend fun getZachBook(token: String): ApiResponse<DGTUApi.ZachBook.GetResponse> =
        client.get("$accountBaseUrl/EducationalActivity/ZachBook") {
            bearerAuth(token)
            parameter("studentID", "undefined")
        }.body()

    suspend fun getStudentInfo(
        token: String,
        studentId: Int
    ): ApiResponse<DGTUApi.Profile.GetStudentInfoResponse> =
        client.get("$accountBaseUrl/UserInfo/Student") {
            bearerAuth(token)
            parameter("studentID", studentId)
        }.body()

    suspend fun generatePassNumber(token: String): ApiResponse<Int> =
        client.get("$accountBaseUrl/UserInfo/PassGeneration") {
            bearerAuth(token)
        }.body()

    suspend fun getEvents(token: String): ApiResponse<List<DGTUApi.Models.Event>> =
        client.get("$accountBaseUrl/EventCalendar/EventListForCalendar") {
            bearerAuth(token)
        }.body()

    suspend fun getDetailEvent(
        token: String,
        eventId: String
    ): ApiResponse<DGTUApi.Events.EventDetailDto> =
        client.get("$accountBaseUrl/EventCalendar/Event") {
            bearerAuth(token)
            parameter("eventID", eventId)
        }.body()

    suspend fun getFeed(token: String): ApiResponse<DGTUApi.Feeds.GetAllResponse> =
        client.get("$accountBaseUrl/Feed") {
            bearerAuth(token)
        }.body()

    suspend fun getMarksCount(
        token: String,
        studentId: Int
    ): ApiResponse<DGTUApi.Stats.GetMarksCountResponse> =
        client.get("$accountBaseUrl/EducationalActivity/StatisticsMarksCount") {
            bearerAuth(token)
            parameter("studentID", studentId.absoluteValue)
        }.body()

    suspend fun getAvgMark(
        token: String,
        studentId: Int
    ): ApiResponse<DGTUApi.Stats.GetAvgMarkResponse> =
        client.get("$accountBaseUrl/EducationalActivity/StudentAvgMark") {
            bearerAuth(token)
            parameter("studentID", studentId.absoluteValue)
        }.body()
}

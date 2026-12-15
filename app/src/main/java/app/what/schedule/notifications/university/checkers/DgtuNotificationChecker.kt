package app.what.schedule.notifications.university.checkers

import app.what.features.account.AccountLaunchTarget
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.dgtu.DGTUAccountClient
import app.what.schedule.dgtu.models.DGTUApi
import app.what.schedule.notifications.university.UniversityNotification
import app.what.schedule.notifications.university.UniversityNotificationChecker
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class DgtuNotificationChecker(
    private val appValues: AppValues,
    private val dgtuClient: DGTUAccountClient
) : UniversityNotificationChecker {

    override val institutionId: String = "dgtu"
    override val name: String = "ЛК ДГТУ"

    override suspend fun isAvailable(): Boolean {
        return !appValues.dgtuToken.get().isNullOrBlank()
    }

    override suspend fun check(): List<UniversityNotification> {
        val token = appValues.dgtuToken.get() ?: return emptyList()
        val result = mutableListOf<UniversityNotification>()
        result += checkFeed(token)
        result += checkUnreadMails(token)
        return result
    }

    private suspend fun checkFeed(token: String): List<UniversityNotification> {
        val feedResponse = try {
            dgtuClient.getFeed(token)
        } catch (_: Exception) {
            return emptyList()
        }
        val feeds = feedResponse._data?.feed ?: return emptyList()
        val latestFeed = feeds.maxByOrNull { it.notificationID } ?: return emptyList()

        val lastNotified = appValues.lastNotifiedUniversityNotificationId.get()
        // Первый запуск: тихо запоминаем последний ID без спама старыми объявлениями
        if (lastNotified.isNullOrBlank()) {
            appValues.lastNotifiedUniversityNotificationId.set(latestFeed.notificationID.toString())
            return emptyList()
        }

        val lastId = lastNotified.toIntOrNull() ?: 0
        val newFeeds = feeds
            .filter { it.notificationID > lastId }
            .sortedBy { it.notificationID }
        if (newFeeds.isEmpty()) return emptyList()

        appValues.lastNotifiedUniversityNotificationId.set(newFeeds.last().notificationID.toString())

        if (newFeeds.size <= 3) {
            return newFeeds.map { item ->
                val cleanText = stripHtml(item.text ?: item.html ?: "")
                val title = if (item.category.isNotBlank()) item.category else "Объявление ДГТУ"
                UniversityNotification(
                    id = 3001 + (item.notificationID % 400),
                    title = title,
                    content = cleanText.ifBlank { "Новое объявление в ЛК" },
                    bigText = cleanText.ifBlank { null },
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId)
                )
            }
        }

        val summary = "Новых объявлений: ${newFeeds.size}"
        val details = newFeeds.takeLast(5).joinToString("\n") { item ->
            val cleanText = stripHtml(item.text ?: item.html ?: "").take(120)
            "• ${item.category.ifBlank { "ДГТУ" }}: $cleanText"
        }
        return listOf(
            UniversityNotification(
                id = 3001 + (newFeeds.last().notificationID % 400),
                title = "Лента объявлений ДГТУ",
                content = summary,
                bigText = "$summary\n$details",
                institutionId = institutionId,
                deepLink = AccountLaunchTarget.buildUri(institutionId)
            )
        )
    }

    private suspend fun checkUnreadMails(token: String): List<UniversityNotification> {
        val unreadResponse = try {
            dgtuClient.getUnreadMessagesId(token)
        } catch (_: Exception) {
            return emptyList()
        }
        if (unreadResponse.state == -1) return emptyList()

        val currentUnreadIds = unreadResponse._data?.messagesIDs ?: emptyList()
        val rawSnapshot = appValues.dgtuLastKnownUnreadMailIds.get()

        // Первый запуск: сохраняем текущий список непрочитанных писем без спама
        if (rawSnapshot.isNullOrEmpty()) {
            appValues.dgtuLastKnownUnreadMailIds.set(Json.encodeToString(currentUnreadIds))
            return emptyList()
        }

        val oldIds: Set<Int> = try {
            Json.decodeFromString<List<Int>>(rawSnapshot).toSet()
        } catch (_: Exception) {
            emptySet()
        }

        appValues.dgtuLastKnownUnreadMailIds.set(Json.encodeToString(currentUnreadIds))
        val newIds = currentUnreadIds.filter { it !in oldIds }
        if (newIds.isEmpty()) return emptyList()

        val threads = try {
            dgtuClient.getMails(
                token,
                DGTUApi.Mails.GetAllRequest(page = 1, pageEl = 25, unreadMessages = true)
            )._data?.messageThreads ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        val matchingThreads = threads.filter { it.messageID in newIds || it.id in newIds }
        if (matchingThreads.isEmpty()) {
            val count = newIds.size
            return listOf(
                UniversityNotification(
                    id = 3401 + (newIds.first() % 90),
                    title = if (count == 1) "Новое письмо ДГТУ" else "Новые письма ДГТУ ($count)",
                    content = if (count == 1) "У вас 1 новое непрочитанное сообщение" else "Непрочитанных сообщений: $count",
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "mail")
                )
            )
        }

        return if (matchingThreads.size == 1) {
            val mail = matchingThreads.first()
            val theme = mail.theme.ifBlank { mail.message.theme.ifBlank { "Без темы" } }
            val sender = mail.userIdFromMessage.ifBlank { "ЛК ДГТУ" }
            val rawBody = mail.message.message.ifBlank { mail.message.htmlMessage ?: "" }
            val body = stripHtml(rawBody).ifBlank { theme }
            listOf(
                UniversityNotification(
                    id = 3401 + (mail.messageID % 90),
                    title = "Письмо ДГТУ: $sender",
                    content = theme,
                    bigText = "$theme\n$body",
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "mail", mail.id.toString(), mail.messageID.toString())
                )
            )
        } else {
            val summary = "Новых писем: ${matchingThreads.size}"
            val details = matchingThreads.take(5).joinToString("\n") { mail ->
                val theme = mail.theme.ifBlank { mail.message.theme.ifBlank { "Без темы" } }
                val sender = mail.userIdFromMessage.ifBlank { "Отправитель" }
                "• $sender: $theme"
            }
            listOf(
                UniversityNotification(
                    id = 3401 + (matchingThreads.first().messageID % 90),
                    title = "Почта ДГТУ ($summary)",
                    content = summary,
                    bigText = "$summary\n$details",
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "mail")
                )
            )
        }
    }

    private fun stripHtml(raw: String): String =
        raw.replace(Regex("<[^>]*>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}

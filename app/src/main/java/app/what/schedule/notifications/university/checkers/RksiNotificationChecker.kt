package app.what.schedule.notifications.university.checkers

import app.what.features.account.AccountLaunchTarget
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.notifications.university.UniversityNotification
import app.what.schedule.notifications.university.UniversityNotificationChecker
import app.what.schedule.rksi.RKSIAccountClient
import app.what.schedule.rksi.RksiSessionExpiredException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class RksiNotificationChecker(
    private val appValues: AppValues,
    private val rksiClient: RKSIAccountClient
) : UniversityNotificationChecker {

    override val institutionId: String = "rksi"
    override val name: String = "ЛК РКСИ"

    override suspend fun isAvailable(): Boolean {
        return !appValues.rksiCookies.get().isNullOrBlank() ||
            (!appValues.rksiLogin.get().isNullOrBlank() && !appValues.rksiPassword.get().isNullOrBlank())
    }

    override suspend fun check(): List<UniversityNotification> {
        val savedCookies = appValues.rksiCookies.get()
        if (!savedCookies.isNullOrBlank()) {
            rksiClient.sessionCookies = savedCookies.split(";;").filter { it.isNotBlank() }
        } else if (!reLogin()) {
            return emptyList()
        }

        val notifications = mutableListOf<UniversityNotification>()
        notifications += checkEnquiries()
        notifications += checkReAttestations()
        return notifications
    }

    private suspend fun reLogin(): Boolean {
        val login = appValues.rksiLogin.get()?.takeIf { it.isNotBlank() } ?: return false
        val pass = appValues.rksiPassword.get()?.takeIf { it.isNotBlank() } ?: return false
        val success = try {
            rksiClient.login(login, pass)
        } catch (_: Exception) {
            false
        }
        if (success && rksiClient.sessionCookies.isNotEmpty()) {
            appValues.rksiCookies.set(rksiClient.sessionCookies.joinToString(";;"))
        }
        return success
    }

    private suspend fun <T> withReLogin(block: suspend () -> T): T? {
        return try {
            block()
        } catch (_: RksiSessionExpiredException) {
            if (!reLogin()) return null
            try {
                block()
            } catch (_: Exception) {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun checkEnquiries(): List<UniversityNotification> {
        val (enquiries, _) = withReLogin { rksiClient.getEnquiries() } ?: return emptyList()
        val currentMap = enquiries.associate { "${it.title}|${it.orderDate}|${it.count}" to it.status }

        val rawSnapshot = appValues.rksiLastKnownEnquiries.get()
        if (rawSnapshot.isNullOrBlank()) {
            appValues.rksiLastKnownEnquiries.set(Json.encodeToString(currentMap))
            return emptyList()
        }

        val oldMap: Map<String, String> = try {
            Json.decodeFromString(rawSnapshot)
        } catch (_: Exception) {
            emptyMap()
        }

        appValues.rksiLastKnownEnquiries.set(Json.encodeToString(currentMap))

        val changed = enquiries.filter { item ->
            val key = "${item.title}|${item.orderDate}|${item.count}"
            val oldStatus = oldMap[key]
            oldStatus != null && oldStatus != item.status
        }
        if (changed.isEmpty()) return emptyList()

        return if (changed.size == 1) {
            val item = changed.first()
            val pickup = item.pickupLocation.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            listOf(
                UniversityNotification(
                    id = 3701 + (item.title.hashCode().and(0xFF)),
                    title = "РКСИ: Статус справки",
                    content = "${item.title}: ${item.status}$pickup",
                    bigText = "${item.title}: ${item.status}$pickup",
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "enquiries")
                )
            )
        } else {
            val details = changed.joinToString("\n") { "• ${it.title}: ${it.status}" }
            listOf(
                UniversityNotification(
                    id = 3701,
                    title = "РКСИ: Обновлены справки (${changed.size})",
                    content = "Изменился статус по ${changed.size} справкам",
                    bigText = details,
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "enquiries")
                )
            )
        }
    }

    private suspend fun checkReAttestations(): List<UniversityNotification> {
        val items = withReLogin { rksiClient.getReAttestations() } ?: return emptyList()
        val currentKeys = items.map { "${it.discipline}|${it.teacher}|${it.issueDate}|${it.deadlineDate}" }

        val rawSnapshot = appValues.rksiLastKnownReAttestations.get()
        if (rawSnapshot.isNullOrBlank()) {
            appValues.rksiLastKnownReAttestations.set(Json.encodeToString(currentKeys))
            return emptyList()
        }

        val oldKeys: Set<String> = try {
            Json.decodeFromString<List<String>>(rawSnapshot).toSet()
        } catch (_: Exception) {
            emptySet()
        }

        appValues.rksiLastKnownReAttestations.set(Json.encodeToString(currentKeys))

        val added = items.filter {
            "${it.discipline}|${it.teacher}|${it.issueDate}|${it.deadlineDate}" !in oldKeys
        }
        if (added.isEmpty()) return emptyList()

        return if (added.size == 1) {
            val item = added.first()
            val text = "${item.discipline} (${item.teacher}) • до ${item.deadlineDate}"
            listOf(
                UniversityNotification(
                    id = 3851 + (item.discipline.hashCode().and(0x7F)),
                    title = "РКСИ: Новая пересдача",
                    content = text,
                    bigText = text,
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "reattestations")
                )
            )
        } else {
            val details = added.joinToString("\n") { "• ${it.discipline} (до ${it.deadlineDate})" }
            listOf(
                UniversityNotification(
                    id = 3851,
                    title = "РКСИ: Новые пересдачи (${added.size})",
                    content = "Добавлено направлений: ${added.size}",
                    bigText = details,
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "reattestations")
                )
            )
        }
    }
}

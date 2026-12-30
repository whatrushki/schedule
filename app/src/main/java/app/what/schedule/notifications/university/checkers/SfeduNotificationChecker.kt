package app.what.schedule.notifications.university.checkers

import app.what.features.account.AccountLaunchTarget
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.notifications.university.UniversityNotification
import app.what.schedule.notifications.university.UniversityNotificationChecker
import app.what.schedule.sfedu.grade.SfeduGradeClient
import app.what.schedule.sfedu.grade.SfeduGradeTokenInvalidException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SfeduNotificationChecker(
    private val appValues: AppValues,
    private val sfeduGradeClient: SfeduGradeClient,
    override val institutionId: String = "sfedu",
    override val name: String = "БРС ЮФУ",
    private val notificationIdBase: Int = 3501
) : UniversityNotificationChecker {

    private val accountPrefs get() = appValues.sfeduAccountPrefs(institutionId)

    override suspend fun isAvailable(): Boolean {
        return !accountPrefs.gradeToken.get().isNullOrBlank()
    }

    override suspend fun check(): List<UniversityNotification> {
        val token = accountPrefs.gradeToken.get() ?: return emptyList()

        val disciplines = try {
            val defaultData = sfeduGradeClient.getStudentData(token)
            val defaultVisible = defaultData.Disciplines.filter { !it.Hidden && !it.WasRemoved }
            if (defaultVisible.isNotEmpty()) {
                defaultVisible
            } else {
                val semesters = sfeduGradeClient.getSemesters(token).values.sortedByDescending { it.ID }
                semesters.firstNotNullOfOrNull { sem ->
                    val semVisible = sfeduGradeClient.getStudentData(token, sem.ID)
                        .Disciplines.filter { !it.Hidden && !it.WasRemoved }
                    semVisible.takeIf { it.isNotEmpty() }
                } ?: emptyList()
            }
        } catch (_: SfeduGradeTokenInvalidException) {
            return emptyList()
        } catch (e: Exception) {
            throw e
        }

        if (disciplines.isEmpty()) return emptyList()

        val currentMap = disciplines.associate { it.ID.toString() to it.Rate }
        val rawSnapshot = accountPrefs.lastKnownGrades.get()

        // Первый запуск после входа: сохраняем базовый снимок баллов без отправки уведомления
        if (rawSnapshot.isNullOrBlank()) {
            accountPrefs.lastKnownGrades.set(Json.encodeToString(currentMap))
            return emptyList()
        }

        val oldMap: Map<String, Int> = try {
            Json.decodeFromString(rawSnapshot)
        } catch (_: Exception) {
            emptyMap()
        }

        data class DisciplineChange(
            val id: Int,
            val name: String,
            val oldRate: Int,
            val newRate: Int
        ) {
            val diff: Int get() = newRate - oldRate
        }

        val changes = mutableListOf<DisciplineChange>()
        for (disc in disciplines) {
            val key = disc.ID.toString()
            val oldRate = oldMap[key]
            if (oldRate != null) {
                if (disc.Rate != oldRate) {
                    changes.add(DisciplineChange(disc.ID, disc.SubjectName, oldRate, disc.Rate))
                }
            } else if (disc.Rate > 0) {
                changes.add(DisciplineChange(disc.ID, disc.SubjectName, 0, disc.Rate))
            }
        }

        // Сохраняем актуальный снимок баллов
        accountPrefs.lastKnownGrades.set(Json.encodeToString(currentMap))

        if (changes.isEmpty()) return emptyList()

        return if (changes.size == 1) {
            val change = changes.first()
            val diffStr = if (change.diff > 0) "+${change.diff}" else "${change.diff}"
            val title = "${change.name} ($diffStr)"
            val text = "$name: ${change.oldRate} → ${change.newRate}"
            val notifId = notificationIdBase + (change.id % 400)
            listOf(
                UniversityNotification(
                    id = notifId,
                    title = title,
                    content = text,
                    bigText = text,
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "discipline", change.id.toString())
                )
            )
        } else {
            val allPositive = changes.all { it.diff > 0 }
            val title = if (allPositive) {
                "Новые баллы по ${changes.size} предметам"
            } else {
                "Обновились баллы по ${changes.size} предметам"
            }
            val restCount = changes.size - 1
            val summary = if (restCount > 0) {
                "${changes.first().name} и ещё $restCount · $name"
            } else {
                changes.first().name
            }
            val details = changes.joinToString("\n") { ch ->
                val diffStr = if (ch.diff > 0) "+${ch.diff}" else "${ch.diff}"
                "• ${ch.name}: ${ch.oldRate} → ${ch.newRate} ($diffStr)"
            }
            val notifId = notificationIdBase + (changes.first().id % 400)
            listOf(
                UniversityNotification(
                    id = notifId,
                    title = title,
                    content = summary,
                    bigText = "$name\n$details",
                    institutionId = institutionId,
                    deepLink = AccountLaunchTarget.buildUri(institutionId, "grades")
                )
            )
        }
    }
}

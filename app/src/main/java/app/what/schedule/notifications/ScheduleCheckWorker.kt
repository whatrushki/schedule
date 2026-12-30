package app.what.schedule.notifications
import app.what.schedule.notifications.university.UniversityNotificationManager

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.what.data.managers.WorkerHistoryStore
import app.what.domain.models.DaySchedule
import app.what.domain.models.Lesson
import app.what.domain.models.LessonState
import app.what.domain.models.ScheduleResponse
import app.what.domain.models.ScheduleSearch
import app.what.domain.models.toScheduleSearch
import app.what.domain.repositories.ScheduleRepository
import app.what.domain.services.ReplacementDetector
import app.what.domain.services.ReplacementNotificationFormatter
import app.what.domain.services.WorkerRunStatus
import app.what.foundation.delivery.client.DeliveryClient
import app.what.schedule.features.settings.navigation.buildDeliveryAppContext
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.foundation.utils.currentLocalDate
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.remote.api.InstitutionManager
import app.what.schedule.data.remote.utils.formatTime
import app.what.schedule.features.widget.ScheduleWidget
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class ScheduleCheckWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params), KoinComponent {

    private val appValues: AppValues by inject()
    private val institutionManager: InstitutionManager by inject()
    private val scheduleRepository: ScheduleRepository by inject()

    override suspend fun doWork(): Result {
        val tag = buildTag(LogScope.CORE, LogCat.NET)
        Auditor.info(tag, "ScheduleCheckWorker: запуск фоновой проверки")

        val historyStore: WorkerHistoryStore? = getKoin().getOrNull()
        val runId = "schedule_check_${id}_${System.currentTimeMillis()}"
        val isImmediate = tags.contains(ScheduleWorkManager.TAG_IMMEDIATE)
        val triggerLabel = buildString {
            append(if (isImmediate) "immediate" else "periodic")
            if (runAttemptCount > 0) append(" (попытка #${runAttemptCount + 1})")
        }
        historyStore?.recordStart(
            id = runId,
            workerName = "ScheduleCheckWorker",
            title = "Проверка расписания, ЛК и push",
            trigger = triggerLabel
        )

        val detailsLog = mutableListOf<String>()
        detailsLog += "Триггер: $triggerLabel"

        return try {
            val pushSentCount = checkDeliveryPushNotifications(tag)
            detailsLog += "Delivery push отправлено: $pushSentCount"

            val replEnabled = appValues.enableReplacementNotifications.get() == true
            val univEnabled = appValues.enableUniversityNotifications.get() == true

            if (!replEnabled && !univEnabled) {
                Auditor.debug(tag, "ScheduleCheckWorker: все уведомления отключены в настройках")
                historyStore?.recordFinish(
                    id = runId,
                    status = if (pushSentCount > 0) WorkerRunStatus.SUCCESS else WorkerRunStatus.SKIPPED,
                    summary = if (pushSentCount > 0) {
                        "Push: $pushSentCount • замены и ЛК отключены"
                    } else {
                        "Уведомления о заменах и ЛК отключены"
                    },
                    details = detailsLog.joinToString("\n")
                )
                return Result.success()
            }

            if (univEnabled) {
                checkUniversityNotifications(tag)
                detailsLog += "ЛК вуза: проверено"
            }

            if (!replEnabled) {
                Auditor.debug(tag, "ScheduleCheckWorker: уведомления о заменах отключены в настройках")
                historyStore?.recordFinish(
                    id = runId,
                    status = WorkerRunStatus.SUCCESS,
                    summary = "ЛК проверен • Push: $pushSentCount (замены выкл.)",
                    details = detailsLog.joinToString("\n")
                )
                return Result.success()
            }

            val searchesToCheck = LinkedHashSet<ScheduleSearch>()
            appValues.lastSearch.get()?.let { last ->
                val enriched = if (last.institutionId == null) {
                    val currentInstId = institutionManager.getSavedInstitution()?.metadata?.id
                    last.copy(institutionId = currentInstId)
                } else last
                searchesToCheck.add(enriched)
            }

            if (appValues.notifyFavoritesReplacements.get() == true) {
                try {
                    val favGroups = scheduleRepository.getAllFavoriteGroups().map { it.toScheduleSearch() }
                    val favTeachers = scheduleRepository.getAllFavoriteTeachers().map { it.toScheduleSearch() }
                    searchesToCheck.addAll(favGroups)
                    searchesToCheck.addAll(favTeachers)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Auditor.debug(tag, "ScheduleCheckWorker: ошибка получения избранного: ${e.message}")
                    detailsLog += "Ошибка чтения избранного: ${e.message}"
                }
            }

            if (searchesToCheck.isEmpty()) {
                Auditor.debug(tag, "ScheduleCheckWorker: нет групп для проверки")
                historyStore?.recordFinish(
                    id = runId,
                    status = WorkerRunStatus.SKIPPED,
                    summary = "Нет выбранной или избранных групп",
                    details = detailsLog.joinToString("\n")
                )
                return Result.success()
            }

            val today = currentLocalDate()
            val rawKnownSignatures = appValues.lastNotifiedReplacementsHash.get()
            var currentSignatures = ReplacementDetector.deserializeSignatures(rawKnownSignatures)
            var hasAnySuccess = false
            var checkedSuccessCount = 0
            var newReplacementsTotal = 0
            var failedGroupsCount = 0

            for (search in searchesToCheck) {
                try {
                    val response = scheduleRepository.getSchedule(
                        search = search,
                        useCache = false,
                        requiresData = true,
                        forceLive = false
                    )

                    val schedules: List<DaySchedule> = when (response) {
                        is ScheduleResponse.Available -> response.schedules
                        else -> {
                            failedGroupsCount++
                            Auditor.debug(tag, "ScheduleCheckWorker: расписание не получено для ${search.name} ($response)")
                            detailsLog += "${search.name}: нет данных ($response)"
                            continue
                        }
                    }
                    hasAnySuccess = true
                    checkedSuccessCount++

                    val detection = ReplacementDetector.detect(
                        searchId = "${search.institutionId ?: "default"}_${search.id}",
                        schedules = schedules,
                        today = today,
                        knownSignatures = currentSignatures,
                        daysAhead = 2
                    )

                    currentSignatures = detection.updatedSignatures

                    if (!detection.hasNewReplacements) {
                        Auditor.debug(tag, "ScheduleCheckWorker: новых замен для ${search.name} не обнаружено")
                        detailsLog += "${search.name}: без новых замен"
                        continue
                    }

                    newReplacementsTotal += detection.newReplacements.size
                    val formatted = ReplacementNotificationFormatter.format(
                        searchName = search.name,
                        newReplacements = detection.newReplacements,
                        today = today
                    )

                    val notificationId = 2001 + ("${search.institutionId}_${search.id}".hashCode() and 0x7FFF)
                    NotificationHelper.showReplacementsNotification(
                        context = applicationContext,
                        title = formatted.title,
                        content = formatted.summary,
                        details = formatted.details,
                        search = search,
                        notificationId = notificationId
                    )

                    detailsLog += "${search.name}: найдено ${detection.newReplacements.size} замен(ы), уведомление отправлено"
                    Auditor.info(tag, "ScheduleCheckWorker: успешно отправлено уведомление для ${search.name} (${search.institutionId}) о ${detection.newReplacements.size} новых заменах")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failedGroupsCount++
                    detailsLog += "${search.name}: ошибка (${e.message})"
                    Auditor.debug(tag, "ScheduleCheckWorker: ошибка проверки для ${search.name}: ${e.message}")
                }
            }

            // Всегда сохраняем обновленные сигнатуры (с очисткой устаревших дат)
            val updatedRaw = ReplacementDetector.serializeSignatures(currentSignatures)
            appValues.lastNotifiedReplacementsHash.set(updatedRaw)

            // Автоматически обновляем виджеты свежими данными
            try {
                ScheduleWidget.instance.updateAll(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }

            // Актуализируем напоминание о первой паре
            try {
                FirstLessonScheduler.scheduleNext(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }

            val summary = buildString {
                append("Групп: $checkedSuccessCount/${searchesToCheck.size}")
                if (newReplacementsTotal > 0) append(" • новых замен: $newReplacementsTotal")
                if (pushSentCount > 0) append(" • push: $pushSentCount")
                if (failedGroupsCount > 0) append(" • ошибок: $failedGroupsCount")
            }

            if (hasAnySuccess || searchesToCheck.isEmpty()) {
                historyStore?.recordFinish(
                    id = runId,
                    status = if (failedGroupsCount > 0) WorkerRunStatus.WARNING else WorkerRunStatus.SUCCESS,
                    summary = summary,
                    details = detailsLog.joinToString("\n")
                )
                Result.success()
            } else if (!isImmediate && runAttemptCount >= MAX_PERIODIC_RETRIES) {
                // Останавливаем бесконечный retry: сбрасываем счётчик попыток, чтобы ЛК, push
                // и следующие плановые проверки не откладывались системой на несколько часов
                historyStore?.recordFinish(
                    id = runId,
                    status = WorkerRunStatus.WARNING,
                    summary = "Сбой расписания ($failedGroupsCount/${searchesToCheck.size}) — повтор по обычному расписанию",
                    details = detailsLog.joinToString("\n")
                )
                Result.success()
            } else {
                historyStore?.recordFinish(
                    id = runId,
                    status = WorkerRunStatus.FAILED,
                    summary = "Сбой загрузки расписания ($failedGroupsCount/${searchesToCheck.size}) — запланирован retry",
                    details = detailsLog.joinToString("\n")
                )
                Result.retry()
            }
        } catch (e: CancellationException) {
            historyStore?.recordFinish(
                id = runId,
                status = WorkerRunStatus.CANCELLED,
                summary = "Отменено системой или планировщиком",
                details = detailsLog.joinToString("\n")
            )
            throw e
        } catch (e: Exception) {
            Auditor.debug(tag, "ScheduleCheckWorker глобальная ошибка проверки: ${e.message}")
            if (!isImmediate && runAttemptCount >= MAX_PERIODIC_RETRIES) {
                historyStore?.recordFinish(
                    id = runId,
                    status = WorkerRunStatus.WARNING,
                    summary = "Исключение (${e.message ?: e::class.simpleName}) — повтор по расписанию",
                    details = (detailsLog + (e.stackTraceToString().take(800))).joinToString("\n")
                )
                Result.success()
            } else {
                historyStore?.recordFinish(
                    id = runId,
                    status = WorkerRunStatus.FAILED,
                    summary = "Исключение: ${e.message ?: e::class.simpleName}",
                    details = (detailsLog + (e.stackTraceToString().take(800))).joinToString("\n")
                )
                Result.retry()
            }
        }
    }

    private companion object {
        const val MAX_PERIODIC_RETRIES = 2
    }

    private suspend fun checkUniversityNotifications(tag: String) {
        try {
            val universityNotificationManager: UniversityNotificationManager? = getKoin().getOrNull()
            universityNotificationManager?.checkAll(applicationContext, tag)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Auditor.debug(tag, "ScheduleCheckWorker: ошибка проверки уведомлений университета: ${e.message}")
        }
    }

    private suspend fun checkDeliveryPushNotifications(tag: String): Int {
        return try {
            val deliveryClient: DeliveryClient = getKoin().getOrNull() ?: return 0
            val items = deliveryClient.fetchActiveNotifications(buildDeliveryAppContext(appValues))
            val pending = deliveryClient.getPendingPushNotifications(items)
            var sent = 0
            for (notif in pending) {
                val nid = 5001 + (notif.id.hashCode() and 0x7FFF)
                NotificationHelper.showEcosystemNotification(
                    context = applicationContext,
                    title = notif.effectivePushTitle,
                    content = notif.effectivePushMessage,
                    notificationId = nid,
                    deepLink = notif.effectiveDeepLink("whatschedule")
                )
                deliveryClient.markPushDelivered(notif.id)
                sent++
                Auditor.info(tag, "ScheduleCheckWorker: отправлен экосистемный push для ${notif.id}")
            }
            sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Auditor.debug(tag, "ScheduleCheckWorker: ошибка проверки delivery push: ${e.message}")
            0
        }
    }
}

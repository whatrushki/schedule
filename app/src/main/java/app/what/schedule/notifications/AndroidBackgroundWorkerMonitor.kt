package app.what.schedule.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.what.data.managers.WorkerHistoryStore
import app.what.domain.services.BackgroundWorkerMonitor
import app.what.domain.services.WorkerQueueStatus
import app.what.domain.services.WorkerRunRecord
import app.what.schedule.data.local.settings.AppValues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

class AndroidBackgroundWorkerMonitor(
    private val context: Context,
    private val historyStore: WorkerHistoryStore,
    private val appValues: AppValues
) : BackgroundWorkerMonitor {

    override val isSupported: Boolean = true

    private val _queues = MutableStateFlow<List<WorkerQueueStatus>>(emptyList())
    override val queues: StateFlow<List<WorkerQueueStatus>> = _queues.asStateFlow()

    override val history: StateFlow<List<WorkerRunRecord>> = historyStore.history

    override suspend fun refresh() {
        val list = withContext(Dispatchers.IO) {
            buildList {
                val wm = runCatching { WorkManager.getInstance(context) }.getOrNull()
                if (wm != null) {
                    val periodicInfo = runCatching {
                        wm.getWorkInfosForUniqueWork(ScheduleWorkManager.WORK_NAME).get().firstOrNull()
                    }.getOrNull()

                    val periodHours = appValues.replacementNotificationsPeriod.get()?.hours ?: 3
                    val periodLabel = if (appValues.enableReplacementNotifications.get() == true ||
                        appValues.enableUniversityNotifications.get() == true
                    ) "каждые $periodHours ч." else "экосистема (12 ч.)"

                    add(
                        workInfoToQueueStatus(
                            id = ScheduleWorkManager.WORK_NAME,
                            title = "Периодическая проверка (ScheduleCheckWorker)",
                            info = periodicInfo,
                            extra = "Режим: $periodLabel • Сеть: CONNECTED",
                            triggerable = true
                        )
                    )

                    val immediateInfo = runCatching {
                        wm.getWorkInfosForUniqueWork(ScheduleWorkManager.ONE_TIME_WORK_NAME).get().firstOrNull()
                    }.getOrNull()

                    add(
                        workInfoToQueueStatus(
                            id = ScheduleWorkManager.ONE_TIME_WORK_NAME,
                            title = "Разовая проверка (Immediate)",
                            info = immediateInfo,
                            extra = "Запускается при включении или вручную",
                            triggerable = true
                        )
                    )
                }

                // Будильник «Первая пара» (AlarmManager)
                val cancelIntent = Intent(context, FirstLessonAlarmReceiver::class.java)
                val alarmExists = PendingIntent.getBroadcast(
                    context,
                    FirstLessonScheduler.REQUEST_CODE,
                    cancelIntent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                ) != null
                val (nextAlarmMs, alarmDetails) = historyStore.getNextAlarmInfo()
                val alarmEnabled = appValues.enableFirstLessonNotification.get() == true
                val alarmState = when {
                    !alarmEnabled -> "DISABLED"
                    alarmExists && nextAlarmMs != null && nextAlarmMs > System.currentTimeMillis() -> "SCHEDULED"
                    alarmExists -> "PENDING"
                    else -> "NOT_SCHEDULED"
                }

                add(
                    WorkerQueueStatus(
                        id = QUEUE_FIRST_LESSON_ALARM,
                        title = "Напоминание «Первая пара» (AlarmManager)",
                        state = alarmState,
                        nextRunAtMs = if (alarmEnabled) nextAlarmMs else null,
                        details = if (!alarmEnabled) {
                            "Отключено в настройках уведомлений"
                        } else {
                            alarmDetails.ifBlank { "Пересчитывается после обновления расписания" }
                        },
                        triggerable = alarmEnabled
                    )
                )
            }
        }
        _queues.value = list
    }

    override fun triggerNow(queueId: String) {
        when (queueId) {
            ScheduleWorkManager.WORK_NAME,
            ScheduleWorkManager.ONE_TIME_WORK_NAME -> {
                ScheduleWorkManager.triggerImmediateCheck(context)
            }
            QUEUE_FIRST_LESSON_ALARM -> {
                FirstLessonScheduler.scheduleNext(context)
            }
        }
    }

    override fun clearHistory() {
        historyStore.clear()
    }

    private fun workInfoToQueueStatus(
        id: String,
        title: String,
        info: WorkInfo?,
        extra: String,
        triggerable: Boolean
    ): WorkerQueueStatus {
        if (info == null) {
            return WorkerQueueStatus(
                id = id,
                title = title,
                state = "NOT_ENQUEUED",
                details = extra,
                triggerable = triggerable
            )
        }
        val nextAt = info.nextScheduleTimeMillis.takeIf { it > 0L && it != Long.MAX_VALUE }
        val stopReason = if (info.stopReason != WorkInfo.STOP_REASON_NOT_STOPPED) {
            " • stopReason=${info.stopReason}"
        } else ""
        return WorkerQueueStatus(
            id = id,
            title = title,
            state = info.state.name,
            runAttemptCount = info.runAttemptCount,
            nextRunAtMs = nextAt,
            details = "$extra$stopReason",
            triggerable = triggerable
        )
    }

    companion object {
        const val QUEUE_FIRST_LESSON_ALARM = "first_lesson_alarm"
    }
}

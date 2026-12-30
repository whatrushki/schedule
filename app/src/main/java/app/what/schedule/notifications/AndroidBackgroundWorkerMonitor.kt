package app.what.schedule.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.what.data.managers.WorkerHistoryStore
import app.what.domain.repositories.ScheduleRepository
import app.what.domain.services.BackgroundWorkerMonitor
import app.what.domain.services.BatteryOptimizationController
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
    private val appValues: AppValues,
    private val batteryOptimizationController: BatteryOptimizationController,
    private val scheduleRepository: ScheduleRepository? = null
) : BackgroundWorkerMonitor {

    override val isSupported: Boolean = true

    private val _queues = MutableStateFlow<List<WorkerQueueStatus>>(emptyList())
    override val queues: StateFlow<List<WorkerQueueStatus>> = _queues.asStateFlow()

    override val history: StateFlow<List<WorkerRunRecord>> = historyStore.history

    override suspend fun refresh() {
        val list = withContext(Dispatchers.IO) {
            val allHistory = historyStore.history.value
            val targets = buildMonitoredTargetsSummary()

            buildList {
                val wm = runCatching { WorkManager.getInstance(context) }.getOrNull()
                if (wm != null) {
                    val periodicInfo = runCatching {
                        wm.getWorkInfosForUniqueWork(ScheduleWorkManager.WORK_NAME).get().firstOrNull()
                    }.getOrNull()

                    val periodHours = appValues.replacementNotificationsPeriod.get()?.hours ?: 3
                    val notificationsActive = appValues.enableReplacementNotifications.get() == true ||
                        appValues.enableUniversityNotifications.get() == true
                    val intervalLabel = if (notificationsActive) "Каждые $periodHours ч." else "Экосистема (раз в 12 ч.)"

                    val lastPeriodicRun = allHistory
                        .firstOrNull { !it.trigger.contains("immediate", ignoreCase = true) }
                        ?.startedAtMs

                    add(
                        workInfoToQueueStatus(
                            id = ScheduleWorkManager.WORK_NAME,
                            title = "Периодическая проверка",
                            workerClass = "ScheduleCheckWorker • UniquePeriodic",
                            info = periodicInfo,
                            scheduleSummary = intervalLabel,
                            lastRunAtMs = lastPeriodicRun,
                            monitoredTargets = targets,
                            fallbackConstraints = listOf("Сеть: CONNECTED", "Retry: EXPONENTIAL 15m"),
                            extra = "Проверяет замены в расписании, ЛК и delivery push",
                            triggerable = true
                        )
                    )

                    val immediateInfo = runCatching {
                        wm.getWorkInfosForUniqueWork(ScheduleWorkManager.ONE_TIME_WORK_NAME).get().firstOrNull()
                    }.getOrNull()

                    val lastImmediateRun = allHistory
                        .firstOrNull { it.trigger.contains("immediate", ignoreCase = true) }
                        ?.startedAtMs

                    add(
                        workInfoToQueueStatus(
                            id = ScheduleWorkManager.ONE_TIME_WORK_NAME,
                            title = "Разовая проверка (ручной / старт)",
                            workerClass = "ScheduleCheckWorker • OneTime",
                            info = immediateInfo,
                            scheduleSummary = "По требованию или смене настроек",
                            lastRunAtMs = lastImmediateRun,
                            monitoredTargets = targets,
                            fallbackConstraints = listOf("Сеть: CONNECTED"),
                            extra = "Запускается при включении уведомлений или кнопкой ниже",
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

                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    alarmManager?.canScheduleExactAlarms() == true
                } else true

                val alarmTargets = buildList {
                    appValues.lastSearch.get()?.let { add("Группа: ${it.name}") }
                    add("За 40 мин до 1-й пары")
                }

                add(
                    WorkerQueueStatus(
                        id = QUEUE_FIRST_LESSON_ALARM,
                        title = "Напоминание «Первая пара»",
                        workerClass = "FirstLessonAlarmReceiver • AlarmManager",
                        state = alarmState,
                        scheduleSummary = "RTC_WAKEUP • Idle-allowed",
                        nextRunAtMs = if (alarmEnabled) nextAlarmMs else null,
                        constraints = listOf(
                            if (canExact) "Точные будильники: разрешены" else "Точные будильники: неточный Doze",
                            "PendingIntent #${FirstLessonScheduler.REQUEST_CODE}: ${if (alarmExists) "активен" else "нет"}"
                        ),
                        monitoredTargets = alarmTargets,
                        details = if (!alarmEnabled) {
                            "Отключено в настройках уведомлений"
                        } else {
                            alarmDetails.ifBlank { "Пересчитывается после обновления расписания" }
                        },
                        triggerable = alarmEnabled
                    )
                )

                batteryOptimizationController.refresh()
                val ignoringBattery = batteryOptimizationController.isIgnoringOptimizations.value
                add(
                    WorkerQueueStatus(
                        id = QUEUE_BATTERY_OPTIMIZATION,
                        title = "Экономия заряда",
                        workerClass = "PowerManager • Background Policy",
                        state = if (ignoringBattery) "SCHEDULED" else "PENDING",
                        scheduleSummary = if (ignoringBattery) "Без ограничений (фон разрешён)" else "Ограничено системой (Doze/OEM)",
                        constraints = listOf(
                            if (ignoringBattery) "Система не замораживает воркеры и будильники" else "Система может откладывать или замораживать проверки"
                        ),
                        monitoredTargets = listOf("Пакет: ${context.packageName}"),
                        details = if (ignoringBattery) {
                            "Оптимизация батареи отключена для приложения"
                        } else {
                            "Нажмите запуск, чтобы отключить экономию заряда для стабильной работы в фоне"
                        },
                        triggerable = true
                    )
                )
            }
        }
        _queues.value = list
    }

    private suspend fun buildMonitoredTargetsSummary(): List<String> = buildList {
        val replOn = appValues.enableReplacementNotifications.get() == true
        val univOn = appValues.enableUniversityNotifications.get() == true
        val favOn = appValues.notifyFavoritesReplacements.get() == true
        val inst = appValues.institution.get()?.uppercase() ?: "AUTO"

        appValues.lastSearch.get()?.let {
            val suffix = it.institutionId?.uppercase() ?: inst
            add("Текущая: ${it.name} ($suffix)")
        }

        if (favOn && scheduleRepository != null) {
            runCatching {
                val favGroups = scheduleRepository.getAllFavoriteGroups()
                val favTeachers = scheduleRepository.getAllFavoriteTeachers()
                if (favGroups.isNotEmpty()) {
                    add("Избранных групп: ${favGroups.size}")
                }
                if (favTeachers.isNotEmpty()) {
                    add("Избранных преп.: ${favTeachers.size}")
                }
            }
        }

        add(if (replOn) "Замены: ВКЛ" else "Замены: ВЫКЛ")
        add(if (univOn) "ЛК ($inst): ВКЛ" else "ЛК: ВЫКЛ")
        add("Delivery Push: ВКЛ")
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
            QUEUE_BATTERY_OPTIMIZATION -> {
                batteryOptimizationController.requestDisableOptimization()
            }
        }
    }

    override fun clearHistory() {
        historyStore.clear()
    }

    private fun workInfoToQueueStatus(
        id: String,
        title: String,
        workerClass: String,
        info: WorkInfo?,
        scheduleSummary: String,
        lastRunAtMs: Long?,
        monitoredTargets: List<String>,
        fallbackConstraints: List<String>,
        extra: String,
        triggerable: Boolean
    ): WorkerQueueStatus {
        if (info == null) {
            return WorkerQueueStatus(
                id = id,
                title = title,
                workerClass = workerClass,
                state = "NOT_ENQUEUED",
                scheduleSummary = scheduleSummary,
                lastRunAtMs = lastRunAtMs,
                constraints = fallbackConstraints,
                monitoredTargets = monitoredTargets,
                details = extra,
                triggerable = triggerable
            )
        }
        val nextAt = info.nextScheduleTimeMillis.takeIf { it > 0L && it != Long.MAX_VALUE }
        val periodicityLabel = info.periodicityInfo?.let { p ->
            val h = p.repeatIntervalMillis / 3_600_000L
            val m = (p.repeatIntervalMillis % 3_600_000L) / 60_000L
            val flexM = p.flexIntervalMillis / 60_000L
            buildString {
                if (h > 0) append("${h}ч ")
                if (m > 0 || h == 0L) append("${m}м")
                if (flexM > 0) append(" (flex ${flexM}м)")
            }.trim()
        }

        val effectiveSchedule = periodicityLabel?.let { "Период: $it • gen #${info.generation}" }
            ?: "$scheduleSummary • gen #${info.generation}"

        val constraintsList = buildList {
            val c = info.constraints
            val netLabel = when (c.requiredNetworkType) {
                NetworkType.CONNECTED -> "CONNECTED"
                NetworkType.UNMETERED -> "UNMETERED (Wi-Fi)"
                NetworkType.NOT_ROAMING -> "NOT_ROAMING"
                NetworkType.METERED -> "METERED"
                else -> "ANY"
            }
            add("Сеть: $netLabel")
            if (c.requiresBatteryNotLow()) add("BatteryNotLow")
            if (c.requiresCharging()) add("RequiresCharging")
            if (c.requiresDeviceIdle()) add("DeviceIdle")
            if (c.requiresStorageNotLow()) add("StorageNotLow")
            if (info.initialDelayMillis > 0L) {
                add("Задержка: ${info.initialDelayMillis / 1000}с")
            }
        }

        val stopReasonLabel = formatStopReason(info.stopReason)

        return WorkerQueueStatus(
            id = id,
            title = title,
            workerClass = workerClass,
            state = info.state.name,
            scheduleSummary = effectiveSchedule,
            runAttemptCount = info.runAttemptCount,
            nextRunAtMs = nextAt,
            lastRunAtMs = lastRunAtMs,
            workUuid = info.id.toString().take(8),
            constraints = constraintsList,
            tags = info.tags.filterNot { it.startsWith("app.what.") }.sorted(),
            monitoredTargets = monitoredTargets,
            stopReasonText = stopReasonLabel,
            details = extra,
            triggerable = triggerable
        )
    }

    private fun formatStopReason(reason: Int): String? {
        if (reason == WorkInfo.STOP_REASON_NOT_STOPPED) return null
        val name = when (reason) {
            WorkInfo.STOP_REASON_CANCELLED_BY_APP -> "CANCELLED_BY_APP"
            WorkInfo.STOP_REASON_PREEMPT -> "PREEMPT"
            WorkInfo.STOP_REASON_TIMEOUT -> "TIMEOUT"
            WorkInfo.STOP_REASON_DEVICE_STATE -> "DEVICE_STATE"
            WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "BATTERY_NOT_LOW"
            WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> "CHARGING"
            WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "NO_CONNECTIVITY"
            WorkInfo.STOP_REASON_CONSTRAINT_DEVICE_IDLE -> "DEVICE_IDLE"
            WorkInfo.STOP_REASON_CONSTRAINT_STORAGE_NOT_LOW -> "STORAGE_LOW"
            WorkInfo.STOP_REASON_QUOTA -> "APP_STANDBY_QUOTA"
            WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "BACKGROUND_RESTRICTED"
            WorkInfo.STOP_REASON_APP_STANDBY -> "APP_STANDBY"
            WorkInfo.STOP_REASON_USER -> "USER_STOPPED"
            WorkInfo.STOP_REASON_SYSTEM_PROCESSING -> "SYSTEM_PROCESSING"
            WorkInfo.STOP_REASON_UNKNOWN -> "UNKNOWN"
            else -> "CODE_$reason"
        }
        return "$name ($reason)"
    }

    companion object {
        const val QUEUE_FIRST_LESSON_ALARM = "first_lesson_alarm"
        const val QUEUE_BATTERY_OPTIMIZATION = "battery_optimization"
    }
}

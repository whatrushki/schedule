package app.what.schedule.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import java.util.concurrent.TimeUnit

object ScheduleWorkManager {
    const val WORK_NAME = "schedule_replacements_check"
    const val ONE_TIME_WORK_NAME = "schedule_replacements_check_immediate"
    const val TAG_IMMEDIATE = "trigger_immediate"
    const val TAG_PERIODIC = "trigger_periodic"

    fun schedulePeriodicCheck(context: Context, periodHours: Int, forceUpdate: Boolean = false) {
        val tag = buildTag(LogScope.CORE, LogCat.INIT)
        try {
            Auditor.info(tag, "ScheduleWorkManager: планирование проверки замен каждые $periodHours ч. (forceUpdate=$forceUpdate)")

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val hours = periodHours.coerceIn(1, 24).toLong()

            val workRequest = PeriodicWorkRequestBuilder<ScheduleCheckWorker>(
                hours, TimeUnit.HOURS
            )
                .addTag(TAG_PERIODIC)
                .setConstraints(constraints)
                .setBackoffCriteria(
                    androidx.work.BackoffPolicy.EXPONENTIAL,
                    15,
                    TimeUnit.MINUTES
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                if (forceUpdate) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        } catch (e: Throwable) {
            Auditor.debug(tag, "ScheduleWorkManager: ошибка при планировании проверки замен: ${e.message}")
        }
    }

    fun triggerImmediateCheck(context: Context) {
        val tag = buildTag(LogScope.CORE, LogCat.INIT)
        try {
            Auditor.info(tag, "ScheduleWorkManager: запуск немедленной разовой проверки замен")

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = androidx.work.OneTimeWorkRequestBuilder<ScheduleCheckWorker>()
                .addTag(TAG_IMMEDIATE)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                androidx.work.ExistingWorkPolicy.REPLACE,
                workRequest
            )
        } catch (e: Throwable) {
            Auditor.debug(tag, "ScheduleWorkManager: ошибка при запуске немедленной проверки: ${e.message}")
        }
    }

    fun cancelPeriodicCheck(context: Context) {
        val tag = buildTag(LogScope.CORE, LogCat.INIT)
        try {
            Auditor.info(tag, "ScheduleWorkManager: отмена фоновой проверки замен")
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork(ONE_TIME_WORK_NAME)
        } catch (e: Throwable) {
            Auditor.debug(tag, "ScheduleWorkManager: ошибка при отмене проверки замен: ${e.message}")
        }
    }
}

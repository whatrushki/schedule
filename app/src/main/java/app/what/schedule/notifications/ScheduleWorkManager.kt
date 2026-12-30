package app.what.schedule.notifications

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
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
    private const val PREFS_NAME = "schedule_work_manager_meta"
    private const val KEY_POLICY_VERSION = "periodic_policy_version"
    // Bump whenever backoff policy, constraints, or scheduling parameters change so existing
    // KEEP-ed WorkSpecs migrate once upon upgrade without resetting timers on every launch.
    private const val CURRENT_POLICY_VERSION = 2

    /**
     * Checks whether the existing periodic job matches [periodHours], policy version, and health.
     * Uses UPDATE only when something actually changed or the job is cancelled/failed.
     */
    fun ensurePeriodicCheck(context: Context, periodHours: Int) {
        val hours = periodHours.coerceIn(1, 24).toLong()
        val expectedIntervalMs = TimeUnit.HOURS.toMillis(hours)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedPolicyVersion = prefs.getInt(KEY_POLICY_VERSION, 0)
        val policyNeedsMigration = storedPolicyVersion < CURRENT_POLICY_VERSION

        val shouldForceUpdate = try {
            val existing = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(WORK_NAME)
                .get()
                .firstOrNull()
            when {
                existing == null -> false
                policyNeedsMigration -> true
                existing.state == WorkInfo.State.CANCELLED || existing.state == WorkInfo.State.FAILED -> true
                existing.periodicityInfo?.repeatIntervalMillis != expectedIntervalMs -> true
                else -> false
            }
        } catch (_: Throwable) {
            policyNeedsMigration
        }
        schedulePeriodicCheck(context, periodHours, forceUpdate = shouldForceUpdate)
        if (policyNeedsMigration) {
            prefs.edit().putInt(KEY_POLICY_VERSION, CURRENT_POLICY_VERSION).apply()
        }
    }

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
                    BackoffPolicy.LINEAR,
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

            val workRequest = OneTimeWorkRequestBuilder<ScheduleCheckWorker>()
                .addTag(TAG_IMMEDIATE)
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,
                    15,
                    TimeUnit.MINUTES
                )
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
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

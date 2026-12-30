package app.what.schedule.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.schedule.data.local.settings.AppValues
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class ScheduleRescheduleReceiver : BroadcastReceiver(), KoinComponent {
    private val appValues: AppValues by inject()

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val tag = buildTag(LogScope.CORE, LogCat.INIT)
        Auditor.info(tag, "ScheduleRescheduleReceiver: $action — перепланирование фоновых задач")

        val repEnabled = appValues.enableReplacementNotifications.get() == true
        val uniEnabled = appValues.enableUniversityNotifications.get() == true
        val hours = if (repEnabled || uniEnabled) {
            appValues.replacementNotificationsPeriod.get()?.hours ?: 3
        } else {
            12
        }

        ScheduleWorkManager.ensurePeriodicCheck(context, hours)

        val pendingResult = goAsync()
        FirstLessonScheduler.scheduleNext(context) {
            pendingResult.finish()
        }
    }

    private companion object {
        val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.intent.action.QUICKBOOT_POWERON"
        )
    }
}

package app.what.schedule.notifications

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import app.what.domain.services.BatteryOptimizationController
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.CurrentActivityHolder
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AndroidBatteryOptimizationController(
    private val context: Context
) : BatteryOptimizationController {

    private val appContext = context.applicationContext
    private val powerManager: PowerManager? =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    override val isSupported: Boolean = true

    private val _isIgnoringOptimizations = MutableStateFlow(queryIgnoringState())
    override val isIgnoringOptimizations: StateFlow<Boolean> = _isIgnoringOptimizations.asStateFlow()

    override fun refresh() {
        _isIgnoringOptimizations.value = queryIgnoringState()
    }

    override fun requestDisableOptimization() {
        val tag = buildTag(LogScope.CORE, LogCat.STATE)
        val packageUri = Uri.fromParts("package", appContext.packageName, null)
        val candidates = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        )

        val hostActivity = CurrentActivityHolder.currentActivity
        for (intent in candidates) {
            try {
                if (hostActivity != null) {
                    hostActivity.startActivity(intent)
                } else {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    appContext.startActivity(intent)
                }
                Auditor.info(tag, "Opened battery optimization screen: ${intent.action}")
                return
            } catch (e: Exception) {
                Auditor.debug(tag, "Intent ${intent.action} unavailable: ${e.message}")
            }
        }
    }

    private fun queryIgnoringState(): Boolean =
        powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) == true
}

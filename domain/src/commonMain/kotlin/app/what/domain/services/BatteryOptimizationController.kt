package app.what.domain.services

import kotlinx.coroutines.flow.StateFlow

interface BatteryOptimizationController {
    val isSupported: Boolean
    val isIgnoringOptimizations: StateFlow<Boolean>

    fun refresh()
    fun requestDisableOptimization()
}

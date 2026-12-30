package app.what.domain.services

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class WorkerRunStatus {
    RUNNING,
    SUCCESS,
    WARNING,
    FAILED,
    SKIPPED,
    CANCELLED
}

@Serializable
data class WorkerQueueStatus(
    val id: String,
    val title: String,
    val state: String,
    val workerClass: String = "",
    val scheduleSummary: String = "",
    val runAttemptCount: Int = 0,
    val nextRunAtMs: Long? = null,
    val lastRunAtMs: Long? = null,
    val workUuid: String? = null,
    val constraints: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val monitoredTargets: List<String> = emptyList(),
    val stopReasonText: String? = null,
    val details: String = "",
    val triggerable: Boolean = false
)

@Serializable
data class WorkerRunRecord(
    val id: String,
    val workerName: String,
    val title: String,
    val trigger: String,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val status: WorkerRunStatus,
    val summary: String,
    val details: String = ""
)

interface BackgroundWorkerMonitor {
    val isSupported: Boolean
    val queues: StateFlow<List<WorkerQueueStatus>>
    val history: StateFlow<List<WorkerRunRecord>>

    suspend fun refresh()
    fun triggerNow(queueId: String)
    fun clearHistory()
}

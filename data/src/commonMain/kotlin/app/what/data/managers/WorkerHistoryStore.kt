package app.what.data.managers

import app.what.domain.services.WorkerRunRecord
import app.what.domain.services.WorkerRunStatus
import app.what.foundation.data.settings.KeyValueStorage
import app.what.foundation.utils.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class WorkerHistoryStore(
    private val storage: KeyValueStorage
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<WorkerRunRecord>> = _history.asStateFlow()

    fun recordStart(
        id: String,
        workerName: String,
        title: String,
        trigger: String,
        summary: String = "Запущен..."
    ) {
        val now = currentTimeMillis()
        val entry = WorkerRunRecord(
            id = id,
            workerName = workerName,
            title = title,
            trigger = trigger,
            startedAtMs = now,
            finishedAtMs = null,
            status = WorkerRunStatus.RUNNING,
            summary = summary
        )
        upsert(entry)
    }

    fun recordFinish(
        id: String,
        status: WorkerRunStatus,
        summary: String,
        details: String = ""
    ) {
        val now = currentTimeMillis()
        val current = _history.value
        val existing = current.firstOrNull { it.id == id }
        val updated = if (existing != null) {
            existing.copy(
                finishedAtMs = now,
                status = status,
                summary = summary,
                details = details
            )
        } else {
            WorkerRunRecord(
                id = id,
                workerName = "BackgroundWorker",
                title = "Фоновая задача",
                trigger = "unknown",
                startedAtMs = now,
                finishedAtMs = now,
                status = status,
                summary = summary,
                details = details
            )
        }
        upsert(updated)
    }

    fun recordInstant(
        workerName: String,
        title: String,
        trigger: String,
        status: WorkerRunStatus,
        summary: String,
        details: String = ""
    ) {
        val now = currentTimeMillis()
        val entry = WorkerRunRecord(
            id = "${workerName}_$now",
            workerName = workerName,
            title = title,
            trigger = trigger,
            startedAtMs = now,
            finishedAtMs = now,
            status = status,
            summary = summary,
            details = details
        )
        upsert(entry)
    }

    fun updateNextAlarm(triggerAtMs: Long?, details: String) {
        if (triggerAtMs == null) {
            storage.putString(KEY_ALARM_NEXT_MS, "")
            storage.putString(KEY_ALARM_DETAILS, details)
        } else {
            storage.putString(KEY_ALARM_NEXT_MS, triggerAtMs.toString())
            storage.putString(KEY_ALARM_DETAILS, details)
        }
    }

    fun getNextAlarmInfo(): Pair<Long?, String> {
        val ms = storage.getString(KEY_ALARM_NEXT_MS)?.toLongOrNull()
        val details = storage.getString(KEY_ALARM_DETAILS).orEmpty()
        return ms to details
    }

    fun clear() {
        _history.value = emptyList()
        storage.putString(KEY_HISTORY, "[]")
    }

    private fun upsert(entry: WorkerRunRecord) {
        val updated = (listOf(entry) + _history.value.filterNot { it.id == entry.id })
            .sortedByDescending { it.startedAtMs }
            .take(MAX_RECORDS)
        _history.value = updated
        persist(updated)
    }

    private fun loadHistory(): List<WorkerRunRecord> {
        val raw = storage.getString(KEY_HISTORY).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(WorkerRunRecord.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<WorkerRunRecord>) {
        runCatching {
            val encoded = json.encodeToString(ListSerializer(WorkerRunRecord.serializer()), list)
            storage.putString(KEY_HISTORY, encoded)
        }
    }

    private companion object {
        const val KEY_HISTORY = "dev_worker_history_v1"
        const val KEY_ALARM_NEXT_MS = "dev_alarm_first_lesson_next_ms"
        const val KEY_ALARM_DETAILS = "dev_alarm_first_lesson_details"
        const val MAX_RECORDS = 60
    }
}

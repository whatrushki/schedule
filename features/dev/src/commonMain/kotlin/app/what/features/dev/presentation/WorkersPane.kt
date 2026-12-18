package app.what.schedule.features.dev.presentation

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.shapes
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.what.domain.services.BackgroundWorkerMonitor
import app.what.domain.services.WorkerQueueStatus
import app.what.domain.services.WorkerRunRecord
import app.what.domain.services.WorkerRunStatus
import app.what.foundation.ui.Gap
import app.what.foundation.ui.bclick
import app.what.foundation.ui.useState
import app.what.schedule.ui.components.Fallback
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.getKoin

private enum class HistoryFilter(val label: String) {
    ALL("Все"),
    SUCCESS("Успех"),
    PROBLEMS("Предупр./Ошибки")
}

@Composable
fun WorkersPane(modifier: Modifier = Modifier) {
    val koin = getKoin()
    val monitor = remember(koin) { koin.getOrNull<BackgroundWorkerMonitor>() }

    if (monitor == null || !monitor.isSupported) {
        Fallback(
            text = "Мониторинг фоновых воркеров доступен на Android",
            modifier = modifier.fillMaxSize()
        )
        return
    }

    val queues by monitor.queues.collectAsState()
    val history by monitor.history.collectAsState()
    val scope = rememberCoroutineScope()
    var filter by useState(HistoryFilter.ALL)

    LaunchedEffect(monitor) {
        monitor.refresh()
    }

    val filteredHistory = remember(history, filter) {
        when (filter) {
            HistoryFilter.ALL -> history
            HistoryFilter.SUCCESS -> history.filter { it.status == WorkerRunStatus.SUCCESS }
            HistoryFilter.PROBLEMS -> history.filter {
                it.status == WorkerRunStatus.FAILED || it.status == WorkerRunStatus.WARNING
            }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "queues_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Фоновые задачи",
                        style = typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface
                    )
                    Text(
                        text = "WorkManager и будильники напоминаний",
                        style = typography.labelSmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { scope.launch { monitor.refresh() } }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Обновить",
                            tint = colorScheme.primary
                        )
                    }
                    if (history.isNotEmpty()) {
                        IconButton(onClick = { monitor.clearHistory() }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Очистить историю",
                                tint = colorScheme.error
                            )
                        }
                    }
                }
            }
        }

        items(queues, key = { it.id }) { queue ->
            WorkerQueueCard(
                queue = queue,
                onTrigger = {
                    monitor.triggerNow(queue.id)
                    scope.launch {
                        delay(350)
                        monitor.refresh()
                    }
                }
            )
        }

        item(key = "history_header") {
            Column(modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    text = "История запусков (${filteredHistory.size})",
                    style = typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                )
                Gap(8)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HistoryFilter.entries.forEach { item ->
                        val selected = filter == item
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (selected) colorScheme.primaryContainer
                                    else colorScheme.surfaceContainerHigh
                                )
                                .bclick { filter = item }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = item.label,
                                style = typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        if (filteredHistory.isEmpty()) {
            item(key = "history_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.medium)
                        .background(colorScheme.surfaceContainerLow)
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Запусков по выбранному фильтру пока нет",
                        style = typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filteredHistory, key = { it.id }) { record ->
                WorkerRunRecordCard(record = record)
            }
        }
    }
}

@Composable
private fun WorkerQueueCard(
    queue: WorkerQueueStatus,
    onTrigger: () -> Unit
) {
    val statusColor = when (queue.state.uppercase()) {
        "RUNNING" -> Color(0xFF3B82F6)
        "ENQUEUED", "SCHEDULED", "PENDING" -> Color(0xFF10B981)
        "FAILED", "BLOCKED" -> Color(0xFFEF4444)
        "CANCELLED", "DISABLED", "NOT_SCHEDULED", "NOT_ENQUEUED" -> colorScheme.outline
        else -> colorScheme.primary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.medium)
            .background(colorScheme.surfaceContainer)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = queue.title,
                style = typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Gap(8)
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = queue.state,
                    style = typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
        }

        if (queue.details.isNotBlank()) {
            Text(
                text = queue.details,
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val nextLabel = queue.nextRunAtMs?.let { "Следующий: ${formatEpochMs(it)}" }
                ?: if (queue.runAttemptCount > 0) "Попытка: ${queue.runAttemptCount}" else ""

            Text(
                text = nextLabel,
                style = typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.onSurfaceVariant
            )

            if (queue.triggerable) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colorScheme.primary.copy(alpha = 0.14f))
                        .bclick { onTrigger() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Запустить",
                        style = typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.primary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkerRunRecordCard(
    record: WorkerRunRecord
) {
    var expanded by useState(false)

    val statusColor = when (record.status) {
        WorkerRunStatus.RUNNING -> Color(0xFF3B82F6)
        WorkerRunStatus.SUCCESS -> Color(0xFF10B981)
        WorkerRunStatus.WARNING -> Color(0xFFF59E0B)
        WorkerRunStatus.FAILED -> Color(0xFFEF4444)
        WorkerRunStatus.SKIPPED -> colorScheme.outline
    }

    val durationText = record.finishedAtMs?.let { end ->
        val diff = (end - record.startedAtMs).coerceAtLeast(0L)
        if (diff < 1000L) "$diff мс" else "${diff / 1000}.${(diff % 1000) / 100} с"
    } ?: "в процессе"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.medium)
            .background(colorScheme.surfaceContainerLow)
            .border(1.dp, statusColor.copy(alpha = 0.25f), shapes.medium)
            .animateContentSize()
            .bclick(record.details.isNotBlank()) { expanded = !expanded }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = record.title,
                style = typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Gap(6)
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = record.status.name,
                    style = typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = formatEpochMs(record.startedAtMs, withSeconds = true),
                style = typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.onSurfaceVariant
            )
            Text(
                text = "• ${record.trigger}",
                style = typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.primary
            )
            Text(
                text = "• $durationText",
                style = typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.onSurfaceVariant
            )
        }

        Text(
            text = record.summary,
            style = typography.bodySmall,
            color = colorScheme.onSurface
        )

        if (expanded && record.details.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.small)
                    .background(colorScheme.surfaceContainerHighest.copy(alpha = 0.6f))
                    .padding(8.dp)
            ) {
                Text(
                    text = record.details,
                    style = typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    ),
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatEpochMs(epochMs: Long, withSeconds: Boolean = false): String {
    val ldt = Instant.fromEpochMilliseconds(epochMs)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    fun Int.pad2() = toString().padStart(2, '0')
    val date = "${ldt.dayOfMonth.pad2()}.${ldt.monthNumber.pad2()}"
    val time = if (withSeconds) {
        "${ldt.hour.pad2()}:${ldt.minute.pad2()}:${ldt.second.pad2()}"
    } else {
        "${ldt.hour.pad2()}:${ldt.minute.pad2()}"
    }
    return "$date $time"
}

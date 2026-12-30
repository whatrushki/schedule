package app.what.schedule.features.dev.presentation

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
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
import androidx.compose.ui.graphics.luminance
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
import app.what.foundation.utils.ShareData
import app.what.foundation.utils.currentTimeMillis
import app.what.foundation.utils.rememberShareManager
import app.what.schedule.features.dev.presentation.components.Filter
import app.what.schedule.features.dev.presentation.components.FilteredList
import app.what.schedule.ui.components.Fallback
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.getKoin

private class WorkerFilter : Filter<WorkerRunRecord> {
    private val statusFilters = mutableListOf<WorkerRunStatus>()
    private val triggerFilters = mutableListOf<String>()
    private val textFilters = mutableListOf<String>()

    override fun clearFilters() {
        statusFilters.clear()
        triggerFilters.clear()
        textFilters.clear()
    }

    override fun parseQuery(query: String) {
        clearFilters()
        if (query.isBlank()) return

        query.trim().split("\\s+".toRegex()).forEach { rawToken ->
            val token = rawToken.removeSurrounding("\"").removeSurrounding("'")
            when {
                token.startsWith("status:", ignoreCase = true) -> {
                    val value = token.substringAfter(":").uppercase()
                    WorkerRunStatus.entries.find { it.name == value }?.let(statusFilters::add)
                }
                token.startsWith("trigger:", ignoreCase = true) -> {
                    val value = token.substringAfter(":").lowercase()
                    if (value.isNotBlank()) triggerFilters.add(value)
                }
                else -> if (token.isNotBlank()) textFilters.add(token)
            }
        }
    }

    override fun matches(value: WorkerRunRecord): Boolean {
        if (statusFilters.isNotEmpty() && value.status !in statusFilters) return false
        if (triggerFilters.isNotEmpty() && triggerFilters.none { value.trigger.contains(it, ignoreCase = true) }) {
            return false
        }
        if (textFilters.isNotEmpty()) {
            val haystack = "${value.workerName} ${value.title} ${value.summary} ${value.details}"
            if (textFilters.any { !haystack.contains(it, ignoreCase = true) }) return false
        }
        return true
    }
}

@Composable
fun WorkersPane(modifier: Modifier = Modifier) {
    val koin = getKoin()
    val monitor = remember(koin) { koin.getOrNull<BackgroundWorkerMonitor>() }
    val shareManager = rememberShareManager()
    val scope = rememberCoroutineScope()

    if (monitor == null || !monitor.isSupported) {
        Fallback(
            text = "Мониторинг фоновых воркеров доступен на Android",
            modifier = modifier.fillMaxSize()
        )
        return
    }

    val queues by monitor.queues.collectAsState()
    val history by monitor.history.collectAsState()

    LaunchedEffect(monitor) {
        monitor.refresh()
    }

    // FilteredList разворачивает список (новейшие первыми), поэтому отдаём в хронологическом порядке
    val chronologicalHistory = remember(history) {
        history.sortedBy { it.startedAtMs }
    }

    FilteredList(
        title = "Фоновые воркеры",
        values = chronologicalHistory,
        vKey = { it.id },
        vContent = { WorkerRunRecordItem(it) },
        exportValues = {
            val report = buildString {
                appendLine("=== Очереди и задачи (${queues.size}) ===")
                queues.forEach { q ->
                    appendLine("${q.title} [${q.state}] (${q.workerClass})")
                    if (q.scheduleSummary.isNotBlank()) appendLine("  Расписание: ${q.scheduleSummary}")
                    q.nextRunAtMs?.let { appendLine("  Следующий запуск: ${formatEpochMs(it, true)} (${formatRelativeTime(it)})") }
                    q.lastRunAtMs?.let { appendLine("  Последний запуск: ${formatEpochMs(it, true)}") }
                    q.workUuid?.let { appendLine("  UUID: $it • попыток: ${q.runAttemptCount}") }
                    if (q.constraints.isNotEmpty()) appendLine("  Условия: ${q.constraints.joinToString(", ")}")
                    if (q.monitoredTargets.isNotEmpty()) appendLine("  Цели: ${q.monitoredTargets.joinToString(", ")}")
                    if (q.stopReasonText != null) appendLine("  StopReason: ${q.stopReasonText}")
                    if (q.details.isNotBlank()) appendLine("  ${q.details}")
                }
                appendLine("\n=== История запусков (${history.size}) ===")
                history.forEach { r ->
                    appendLine("[${formatEpochMs(r.startedAtMs, true)}] ${r.status.name} (${r.trigger}) — ${r.summary}")
                    if (r.details.isNotBlank()) appendLine(r.details)
                }
            }
            shareManager.share(ShareData.Text(text = report, title = "Отчёт фоновых воркеров"))
        },
        clearValues = monitor::clearHistory,
        setIsMonitoringPaused = {},
        isMonitoringPaused = false,
        showPauseButton = false,
        statusText = "Очередей: ${queues.size} • Запусков: ${history.size}",
        extraAction = {
            IconButton(
                onClick = { scope.launch { monitor.refresh() } },
                modifier = Modifier
                    .size(48.dp)
                    .background(colorScheme.primaryContainer, CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Обновить",
                    tint = colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        },
        topListContent = {
            if (queues.isNotEmpty()) {
                item(key = "workers_queues_section_header") {
                    WorkersSectionLabel(
                        text = "Очереди и будильники (${queues.size})"
                    )
                }
                items(queues, key = { "queue_${it.id}" }) { queue ->
                    WorkerQueueVerticalCard(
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
                item(key = "workers_history_section_header") {
                    WorkersSectionLabel(
                        text = "История запусков (${history.size})",
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        },
        filter = remember { WorkerFilter() },
        filterHelpItems = listOf(
            "status:success" to "Фильтр по статусу (running, success, warning, failed, skipped)",
            "trigger:periodic" to "Фильтр по триггеру (periodic, immediate, alarm)",
            "замен" to "Поиск текста в описании или деталях прогона"
        ),
        quickFilters = listOf(
            "Ошибки" to "status:failed",
            "Успех" to "status:success",
            "Период" to "trigger:periodic",
            "Вручную" to "trigger:immediate",
            "Будильник" to "trigger:alarm"
        ),
        modifier = modifier
    )
}

@Composable
private fun WorkersSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text.uppercase(),
        style = typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        color = colorScheme.primary,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkerQueueVerticalCard(
    queue: WorkerQueueStatus,
    onTrigger: () -> Unit
) {
    var expanded by useState(false)
    val isDark = colorScheme.background.luminance() < 0.5f
    val (badgeBg, badgeFg) = when (queue.state.uppercase()) {
        "RUNNING" -> colorScheme.primaryContainer to colorScheme.onPrimaryContainer
        "ENQUEUED", "SCHEDULED", "PENDING" -> if (isDark) {
            Color(0xFF143A26) to Color(0xFF81C784)
        } else {
            Color(0xFFE8F5E9) to Color(0xFF2E7D32)
        }
        "FAILED", "BLOCKED", "DISABLED" -> colorScheme.errorContainer to colorScheme.onErrorContainer
        else -> colorScheme.surfaceContainerHigh to colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier
            .animateContentSize()
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(shapes.medium)
            .background(colorScheme.surfaceContainerLow)
            .bclick { expanded = !expanded }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = queue.state,
                        style = typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = badgeFg
                    )
                }

                if (queue.scheduleSummary.isNotBlank()) {
                    Text(
                        text = queue.scheduleSummary,
                        style = typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (queue.triggerable) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colorScheme.primary.copy(alpha = 0.14f))
                            .bclick(block = onTrigger)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Запустить",
                            tint = colorScheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = "Запуск",
                            style = typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Text(
            text = queue.title,
            style = typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface
        )

        val nextText = queue.nextRunAtMs?.let {
            "Следующий: ${formatEpochMs(it)} (${formatRelativeTime(it)})"
        } ?: queue.details.ifBlank { "Не запланирован" }
        Text(
            text = nextText,
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            fontSize = 12.sp
        )

        if (queue.lastRunAtMs != null || queue.runAttemptCount > 0 || queue.stopReasonText != null) {
            val secondaryMeta = buildList {
                queue.lastRunAtMs?.let { add("Посл. запуск: ${formatEpochMs(it, true)}") }
                if (queue.runAttemptCount > 0) add("Попытка #${queue.runAttemptCount + 1}")
                queue.stopReasonText?.let { add("Стоп: $it") }
            }.joinToString(" • ")

            if (secondaryMeta.isNotBlank()) {
                Text(
                    text = secondaryMeta,
                    style = typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = colorScheme.primary.copy(alpha = 0.85f)
                )
            }
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.small)
                    .background(colorScheme.surfaceContainerHighest.copy(alpha = 0.55f))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val technicalLine = buildList {
                    if (queue.workerClass.isNotBlank()) add(queue.workerClass)
                    queue.workUuid?.let { add("UUID: $it") }
                }.joinToString(" • ")
                if (technicalLine.isNotBlank()) {
                    Text(
                        text = technicalLine,
                        style = typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = colorScheme.onSurface
                    )
                }

                if (queue.details.isNotBlank()) {
                    Text(
                        text = queue.details,
                        style = typography.bodySmall,
                        fontSize = 11.sp,
                        color = colorScheme.onSurfaceVariant
                    )
                }

                if (queue.monitoredTargets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Отслеживается",
                            style = typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                            color = colorScheme.primary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            queue.monitoredTargets.forEach { target ->
                                WorkerMetaChip(text = target, highlighted = true)
                            }
                        }
                    }
                }

                if (queue.constraints.isNotEmpty() || queue.tags.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Ограничения и теги",
                            style = typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                            color = colorScheme.secondary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            queue.constraints.forEach { c ->
                                WorkerMetaChip(text = c, highlighted = false)
                            }
                            queue.tags.forEach { tag ->
                                WorkerMetaChip(text = "#$tag", highlighted = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkerMetaChip(
    text: String,
    highlighted: Boolean
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (highlighted) colorScheme.primary.copy(alpha = 0.12f)
                else colorScheme.surfaceContainerHigh
            )
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = if (highlighted) colorScheme.primary else colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun WorkerRunRecordItem(record: WorkerRunRecord) {
    var expanded by useState(false)
    val isDark = colorScheme.background.luminance() < 0.5f

    val isError = record.status == WorkerRunStatus.FAILED
    val (badgeBg, badgeFg) = when (record.status) {
        WorkerRunStatus.RUNNING -> colorScheme.primaryContainer to colorScheme.onPrimaryContainer
        WorkerRunStatus.SUCCESS -> if (isDark) {
            Color(0xFF143A26) to Color(0xFF81C784)
        } else {
            Color(0xFFE8F5E9) to Color(0xFF2E7D32)
        }
        WorkerRunStatus.WARNING -> if (isDark) {
            Color(0xFF422E12) to Color(0xFFFFB74D)
        } else {
            Color(0xFFFFF3E0) to Color(0xFFEF6C00)
        }
        WorkerRunStatus.FAILED -> colorScheme.errorContainer to colorScheme.onErrorContainer
        WorkerRunStatus.SKIPPED -> colorScheme.surfaceContainerHigh to colorScheme.onSurfaceVariant
        WorkerRunStatus.CANCELLED -> colorScheme.secondaryContainer to colorScheme.onSecondaryContainer
    }

    val durationText = record.finishedAtMs?.let { end ->
        val diff = (end - record.startedAtMs).coerceAtLeast(0L)
        if (diff < 1000L) "$diff мс" else "${diff / 1000}.${(diff % 1000) / 100} с"
    } ?: "..."

    Column(
        modifier = Modifier
            .animateContentSize()
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(shapes.medium)
            .bclick(record.details.isNotBlank()) { expanded = !expanded }
            .background(
                if (isError) colorScheme.errorContainer.copy(alpha = 0.25f)
                else colorScheme.surfaceContainerLow
            )
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = record.status.name,
                        color = badgeFg,
                        style = typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp
                    )
                }

                Gap(8)

                Text(
                    text = record.trigger,
                    style = typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = "${formatEpochMs(record.startedAtMs, withSeconds = true)} • $durationText",
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                style = typography.labelSmall,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        Gap(4)

        Text(
            text = record.summary,
            style = typography.bodySmall,
            color = colorScheme.onSurface,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis
        )

        if (expanded && record.details.isNotBlank()) {
            Gap(6)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.small)
                    .background(colorScheme.surfaceContainerHighest.copy(alpha = 0.55f))
                    .padding(8.dp)
            ) {
                Text(
                    text = record.details,
                    color = colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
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

private fun formatRelativeTime(targetMs: Long): String {
    val diffSec = (targetMs - currentTimeMillis()) / 1000L
    if (diffSec <= 0L) return "скоро"
    val mins = diffSec / 60L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        days > 0 -> "через ${days}д ${hours % 24}ч"
        hours > 0 -> "через ${hours}ч ${mins % 60}м"
        mins > 0 -> "через ${mins}м"
        else -> "через ${diffSec}с"
    }
}

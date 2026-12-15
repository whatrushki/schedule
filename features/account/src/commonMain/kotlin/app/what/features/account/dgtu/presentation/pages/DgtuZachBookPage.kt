package app.what.schedule.features.insts.dgtu.presentation.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.shapes
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.what.foundation.core.Listener
import app.what.foundation.data.RemoteState
import app.what.foundation.ui.AppPullToRefresh
import app.what.foundation.ui.Gap
import app.what.foundation.ui.SystemBarsGap
import app.what.foundation.ui.bclick
import app.what.foundation.ui.icons.WHATIcons
import app.what.foundation.ui.icons.filled.Person
import app.what.schedule.dgtu.models.DGTUApi
import app.what.schedule.features.insts.dgtu.domain.models.DgtuEvent
import app.what.schedule.features.insts.dgtu.domain.models.DgtuState
import app.what.schedule.ui.components.Fallback
import kotlin.math.round

@Composable
fun DgtuZachBookPage(
    state: State<DgtuState>,
    listener: Listener<DgtuEvent>,
    onBack: () -> Unit
) {
    LaunchedEffect(Unit) {
        if (state.value.zachBook == null && state.value.zachBookFetchState != RemoteState.Loading) {
            listener(DgtuEvent.ZachBookOpened)
        }
    }

    val zachBookData = state.value.zachBook
    val isInitialLoading = state.value.zachBookFetchState == RemoteState.Loading && zachBookData == null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 860.dp)
    ) {
        AppPullToRefresh(
            isRefreshing = state.value.zachBookFetchState == RemoteState.Loading && zachBookData != null,
            onRefresh = { listener(DgtuEvent.ZachBookOpened) },
            modifier = Modifier.fillMaxSize()
        ) {
            when {
                state.value.zachBookFetchState is RemoteState.Error && zachBookData == null -> {
                    Fallback(
                        "Не удалось загрузить зачетную книжку",
                        Modifier.fillMaxSize(),
                        "Попробовать снова" to { listener(DgtuEvent.ZachBookOpened) }
                    )
                }

                isInitialLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = colorScheme.primary)
                    }
                }

                zachBookData != null -> {
                    val data = zachBookData

                    val semesterMap = remember(data.zachBook) {
                        data.zachBook
                            .groupBy { it.course to it.sem }
                            .toList()
                            .sortedWith(
                                compareByDescending<Pair<Pair<Int, Int>, *>> { it.first.first }
                                    .thenByDescending { it.first.second }
                            )
                    }

                    var selectedSemesterIndex by remember(semesterMap) {
                        val initialIdx = semesterMap.indexOfFirst { (key, _) ->
                            key.second == data.currentSem
                        }.takeIf { it >= 0 } ?: 0
                        mutableIntStateOf(initialIdx)
                    }

                    val totalZet = remember(data.zachBook) {
                        data.zachBook.sumOf { it.zet.toDouble() }.toFloat()
                    }
                    val avgValue = data.avgPoint.takeIf { it > 0f } ?: data.avg

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        // Top app-style header (matching DgtuMainPage & SfeduMainPage)
                        item {
                            ZachBookHeader(
                                data = data,
                                avgValue = avgValue,
                                totalZet = totalZet
                            )
                        }

                        // Semester pills
                        if (semesterMap.isNotEmpty()) {
                            item {
                                LazyRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp)
                                ) {
                                    itemsIndexed(semesterMap) { index, (key, _) ->
                                        val (course, sem) = key
                                        val isSelected = index == selectedSemesterIndex
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(
                                                    if (isSelected) colorScheme.primary
                                                    else colorScheme.surfaceContainerHigh
                                                )
                                                .bclick { selectedSemesterIndex = index }
                                                .padding(horizontal = 14.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = "$course курс • $sem сем",
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                fontSize = 13.sp,
                                                color = if (isSelected) colorScheme.onPrimary else colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Selected semester disciplines
                        val selectedSemester = semesterMap.getOrNull(selectedSemesterIndex)
                        if (selectedSemester != null) {
                            val (course, sem) = selectedSemester.first
                            val disciplines = selectedSemester.second
                            val year = disciplines.firstOrNull()?.year.orEmpty()

                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .padding(top = 6.dp, bottom = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "$course курс • $sem семестр",
                                            style = typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = colorScheme.onSurface
                                        )
                                        if (year.isNotBlank()) {
                                            Text(
                                                text = "$year уч. год",
                                                fontSize = 12.sp,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colorScheme.surfaceContainerHigh)
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "${disciplines.size} предм.",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            itemsIndexed(
                                disciplines,
                                key = { index, item -> "${item.key}_${item.dis}_$index" }
                            ) { _, zachItem ->
                                ZachDisciplineCard(
                                    item = zachItem,
                                    hideZET = data.hideZET,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }

                        item {
                            SystemBarsGap()
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}

@Composable
private fun ZachBookHeader(
    data: DGTUApi.ZachBook.GetResponse,
    avgValue: Float?,
    totalZet: Float
) {
    val name = data.studentName.ifBlank { data.studentInfo?.name.orEmpty() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
            .background(colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Зачетная книжка",
                    style = typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                )

                if (data.recordbook.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "№ ${data.recordbook}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary
                        )
                    }
                }
            }

            if (name.isNotBlank() || !data.studentInfo?.group.isNullOrBlank() || !data.studentInfo?.specialty.isNullOrBlank()) {
                Gap(8)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (name.isNotBlank()) {
                        Text(
                            text = name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }

                    data.studentInfo?.group?.takeIf { it.isNotBlank() }?.let { group ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = group,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = colorScheme.secondary
                            )
                        }
                    }
                }

                data.studentInfo?.specialty?.takeIf { it.isNotBlank() }?.let { spec ->
                    Gap(2)
                    Text(
                        text = spec,
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Gap(14)

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val avgText = if (avgValue != null && avgValue > 0f) {
                    val rounded = (round(avgValue * 100f) / 100f)
                    rounded.toString()
                } else "—"

                StatBox(
                    data = avgText,
                    text = "Ср. балл",
                    accentColor = colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )

                StatBox(
                    data = data.zachBook.size.toString(),
                    text = "Дисциплин",
                    accentColor = colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )

                val thirdValue = if (!data.hideZET && totalZet > 0f) {
                    val zetStr = if (totalZet % 1f == 0f) totalZet.toInt().toString() else (round(totalZet * 10f) / 10f).toString()
                    zetStr to "ЗЕТ"
                } else {
                    val excellentCount = data.zachBook.count {
                        it.mark.contains("Отл", ignoreCase = true) || it.mark == "5"
                    }
                    excellentCount.toString() to "Отлично"
                }

                StatBox(
                    data = thirdValue.first,
                    text = thirdValue.second,
                    accentColor = colorScheme.tertiary,
                    modifier = Modifier.weight(1f)
                )
            }

            if (data.markCountStatistic.isNotEmpty()) {
                Gap(10)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (stat in data.markCountStatistic) {
                        val markColor = getMarkColor(stat.mark)
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(markColor.copy(alpha = 0.14f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(markColor)
                            )
                            Text(
                                text = "${stat.mark}: ${stat.count}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = markColor
                            )
                            Text(
                                text = "${stat.percent.toInt()}%",
                                fontSize = 11.sp,
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (data.avgCourseStatistic.isNotEmpty()) {
                Gap(8)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (courseStat in data.avgCourseStatistic.sortedByDescending { it.course }) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "${courseStat.course} курс • ${courseStat.avg}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZachDisciplineCard(
    item: DGTUApi.Models.ZachItem,
    hideZET: Boolean,
    modifier: Modifier = Modifier
) {
    val markColor = getMarkColor(item.mark)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.large)
            .background(colorScheme.surfaceContainer)
            .padding(14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.dis,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Gap(6)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (item.controlForm.isNotBlank()) {
                    Text(
                        text = item.controlForm,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.primary
                    )
                }

                val hoursInfo = buildString {
                    if (item.hours > 0) append("${item.hours} ч.")
                    if (!hideZET && item.zet > 0f) {
                        if (isNotEmpty()) append(" • ")
                        val zetValue = if (item.zet % 1f == 0f) item.zet.toInt().toString() else item.zet.toString()
                        append("$zetValue ЗЕТ")
                    }
                }

                if (hoursInfo.isNotBlank()) {
                    if (item.controlForm.isNotBlank()) {
                        Text(
                            text = "•",
                            fontSize = 12.sp,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = hoursInfo,
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }

            if (item.teacherName.isNotBlank()) {
                Gap(4)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = WHATIcons.Person,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = item.teacherName,
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Gap(12)

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(markColor.copy(alpha = 0.16f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = item.mark.ifBlank { "—" },
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = markColor
                )
            }

            if (item.date.isNotBlank()) {
                Text(
                    text = item.date,
                    fontSize = 11.sp,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun getMarkColor(mark: String): Color = when {
    mark.contains("Не зачтено", ignoreCase = true) ||
        mark.contains("Незачет", ignoreCase = true) ||
        mark.contains("Неуд", ignoreCase = true) ||
        mark == "2" -> Color(0xFFEF4444)

    mark.contains("Отл", ignoreCase = true) || mark == "5" -> Color(0xFF22C55E)
    mark.contains("Хор", ignoreCase = true) || mark == "4" -> Color(0xFF3B82F6)
    mark.contains("Удов", ignoreCase = true) || mark == "3" -> Color(0xFFF59E0B)
    mark.contains("Зачтено", ignoreCase = true) || mark.contains("Зачет", ignoreCase = true) -> Color(0xFF14B8A6)
    else -> Color(0xFF8E8E93)
}

package app.what.schedule.features.insts.sfedu.presentation.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.shapes
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.what.foundation.data.RemoteState
import app.what.foundation.ui.Gap
import app.what.foundation.ui.SystemBarsGap
import app.what.foundation.ui.icons.WHATIcons
import app.what.foundation.ui.icons.filled.Person
import app.what.schedule.features.insts.sfedu.domain.models.SfeduState
import app.what.schedule.sfedu.grade.SfeduGradeDisciplineDetail
import app.what.schedule.sfedu.grade.SfeduGradeSubmodule
import app.what.schedule.ui.components.Fallback
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.round

@Composable
internal fun SfeduDisciplineDetailPage(
    state: State<SfeduState>,
    onBack: () -> Unit,
    onDisposeReset: () -> Unit = {}
) {
    DisposableEffect(Unit) {
        onDispose { onDisposeReset() }
    }

    val detail = state.value.disciplineDetail

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 860.dp)
    ) {
        when {
            state.value.disciplineDetailFetchState is RemoteState.Error -> {
                SimpleDetailTopBar(onBack = onBack)
                Fallback(
                    "Не удалось загрузить детали",
                    Modifier.fillMaxSize()
                )
            }

            state.value.disciplineDetailFetchState == RemoteState.Loading -> {
                SimpleDetailTopBar(onBack = onBack)
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = colorScheme.primary)
                }
            }

            detail != null -> {
                val modules = detail.DisciplineMap?.Modules ?: emptyMap()
                val examId = (detail.DisciplineMap?.Exam as? JsonPrimitive)?.content
                    ?: detail.DisciplineMap?.Exam?.toString()?.takeIf { it != "null" }
                val bonusId = (detail.DisciplineMap?.Bonus as? JsonPrimitive)?.content
                    ?: detail.DisciplineMap?.Bonus?.toString()?.takeIf { it != "null" }

                val mappedSubIds = buildSet {
                    modules.values.forEach { addAll(it.submoduleIds) }
                    examId?.let { add(it) }
                    bonusId?.let { add(it) }
                }
                val unmappedSubmodules = detail.Submodules.filterKeys { it !in mappedSubIds }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    item {
                        DisciplineDetailHeader(detail = detail, onBack = onBack)
                    }

                    // Преподаватели
                    if (detail.Teachers.isNotEmpty()) {
                        item {
                            Text(
                                text = "Преподаватели",
                                style = typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                        items(detail.Teachers) { teacher ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .clip(shapes.large)
                                    .background(colorScheme.surfaceContainer)
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(colorScheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = WHATIcons.Person,
                                        contentDescription = null,
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = teacher.Name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (teacher.JobPositionName.isNotBlank()) {
                                        Text(
                                            text = teacher.JobPositionName,
                                            fontSize = 12.sp,
                                            color = colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (teacher.IsAuthor) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colorScheme.primary.copy(alpha = 0.14f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "Автор",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Модули и контрольные точки
                    if (detail.Submodules.isNotEmpty()) {
                        item {
                            Text(
                                text = "Модули и оценки",
                                style = typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colorScheme.onSurface,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(top = 6.dp, bottom = 2.dp)
                            )
                        }

                        modules.forEach { (moduleId, module) ->
                            val moduleSubmodules = module.submoduleIds.mapNotNull { detail.Submodules[it] }
                            if (moduleSubmodules.isNotEmpty()) {
                                item(key = "module_$moduleId") {
                                    ModuleSectionCard(
                                        title = module.Title.ifBlank { "Модуль" },
                                        submodules = moduleSubmodules
                                    )
                                }
                            }
                        }

                        if (examId != null) {
                            detail.Submodules[examId]?.let { examSub ->
                                item(key = "exam") {
                                    ModuleSectionCard(
                                        title = "Экзамен / Контроль",
                                        submodules = listOf(examSub)
                                    )
                                }
                            }
                        }

                        if (bonusId != null) {
                            detail.Submodules[bonusId]?.let { bonusSub ->
                                item(key = "bonus") {
                                    ModuleSectionCard(
                                        title = "Бонусные баллы",
                                        submodules = listOf(bonusSub)
                                    )
                                }
                            }
                        }

                        if (unmappedSubmodules.isNotEmpty()) {
                            item(key = "other_submodules") {
                                ModuleSectionCard(
                                    title = "Контрольные точки",
                                    submodules = unmappedSubmodules.values.toList()
                                )
                            }
                        }
                    }

                    item { SystemBarsGap() }
                }
            }

            else -> SimpleDetailTopBar(onBack = onBack)
        }
    }
}

@Composable
private fun SimpleDetailTopBar(onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Назад",
                tint = colorScheme.onSurface
            )
        }
        Text(
            text = "Детали дисциплины",
            style = typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
        )
    }
}

@Composable
private fun DisciplineDetailHeader(
    detail: SfeduGradeDisciplineDetail,
    onBack: () -> Unit
) {
    val seasonName = when (detail.Semester.Season) {
        "autumn" -> "Осень"
        "spring" -> "Весна"
        else -> detail.Semester.Season
    }
    val controlType = when (detail.Discipline.Type.trim().lowercase()) {
        "exam" -> "Экзамен"
        "credit" -> "Зачёт"
        "credit_grade", "grading_credit", "diff_credit", "differentiated_credit" -> "Дифф. зачёт"
        "course_work" -> "Курсовая работа"
        "course_project" -> "Курсовой проект"
        "practice" -> "Практика"
        "state_exam" -> "Госэкзамен"
        else -> detail.Discipline.Type
    }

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
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Назад",
                        tint = colorScheme.onSurface
                    )
                }

                Text(
                    text = "Детали дисциплины",
                    style = typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )

                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .clip(CircleShape)
                        .background(colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "$seasonName ${detail.Semester.CalendarYear}".trim(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }

            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(
                    text = detail.Discipline.SubjectName,
                    style = typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                )

                if (controlType.isNotBlank()) {
                    Gap(6)
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = controlType,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary
                        )
                    }
                }

                Gap(14)

                val bonusId = (detail.DisciplineMap?.Bonus as? JsonPrimitive)?.content
                    ?.takeIf { it.isNotBlank() && it != "null" }
                val bonusSubmodule = bonusId?.let { detail.Submodules[it] }
                val regularSubmodules = detail.Submodules
                    .filterKeys { it != bonusId }
                    .values
                val extraScore = detail.ExtraRate.takeIf { it > 0.0 }
                    ?: (bonusSubmodule?.Rate ?: 0.0)
                val earnedScore = detail.Discipline.Rate.takeIf { it > 0 }?.toDouble()
                    ?: (regularSubmodules.sumOf { it.Rate ?: 0.0 } + extraScore)
                val maxScore = detail.Discipline.MaxCurrentRate.takeIf { it > 0 }?.toDouble()
                    ?: regularSubmodules.filter { it.Rate != null }.sumOf { it.MaxRate }.takeIf { it > 0.0 }
                    ?: regularSubmodules.sumOf { it.MaxRate }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    DetailStatTile(
                        value = formatScore(earnedScore),
                        label = "Набрано",
                        accentColor = colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    DetailStatTile(
                        value = formatScore(maxScore),
                        label = "Максимум",
                        accentColor = colorScheme.secondary,
                        modifier = Modifier.weight(1f)
                    )
                    DetailStatTile(
                        value = formatScore(extraScore),
                        label = "Доп. баллы",
                        accentColor = colorScheme.tertiary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailStatTile(
    value: String,
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) = Box(
    contentAlignment = Alignment.Center,
    modifier = modifier
        .clip(shapes.medium)
        .background(colorScheme.surfaceContainerHigh)
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(vertical = 12.dp)
    ) {
        Text(
            text = value,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = accentColor
        )
        Gap(2)
        Text(
            text = label,
            fontSize = 12.sp,
            color = colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ModuleSectionCard(
    title: String,
    submodules: List<SfeduGradeSubmodule>
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shapes.large)
            .background(colorScheme.surfaceContainer)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = title,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = colorScheme.onSurface
        )

        submodules.forEach { sub ->
            SubmoduleRow(sub)
        }
    }
}

@Composable
private fun SubmoduleRow(sub: SfeduGradeSubmodule) {
    val rate = sub.Rate
    val progress = if (sub.MaxRate > 0.0 && rate != null) {
        (rate / sub.MaxRate).toFloat().coerceIn(0f, 1f)
    } else 0f

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = sub.Title.ifBlank { "Контрольная точка" },
                fontSize = 13.sp,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Gap(8)

            val rateStr = rate?.let(::formatScore) ?: "—"
            val maxStr = formatScore(sub.MaxRate)
            Text(
                text = "$rateStr / $maxStr",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = if (rate != null) colorScheme.primary else colorScheme.onSurfaceVariant
            )
        }

        Gap(6)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(colorScheme.surfaceContainerHigh)
        ) {
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(colorScheme.primary)
                )
            }
        }
    }
}

private fun formatScore(value: Double): String {
    val rounded = round(value * 100.0) / 100.0
    return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
}

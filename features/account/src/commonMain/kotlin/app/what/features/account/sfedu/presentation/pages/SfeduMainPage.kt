package app.what.schedule.features.insts.sfedu.presentation.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.shapes
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.what.features.account.AccountLaunchTarget
import app.what.features.account.components.InfoBlock
import app.what.features.account.components.KeyValueList
import app.what.features.account.components.NewItemView
import app.what.foundation.core.Listener
import app.what.foundation.data.RemoteState
import app.what.foundation.ui.Gap
import app.what.foundation.ui.Show
import app.what.foundation.ui.SystemBarsGap
import app.what.foundation.ui.animations.rememberShimmer
import app.what.foundation.ui.bclick
import app.what.foundation.ui.controllers.rememberDialogController
import app.what.foundation.ui.controllers.rememberSheetController
import app.what.foundation.ui.useState
import app.what.schedule.features.insts.sfedu.domain.SfeduController
import app.what.schedule.features.insts.sfedu.domain.models.SfeduEvent
import org.koin.compose.koinInject
import app.what.schedule.features.insts.sfedu.domain.models.SfeduState
import app.what.schedule.sfedu.grade.SfeduGradeDiscipline
import app.what.schedule.ui.components.StyledTextField
import app.what.foundation.ui.icons.WHATIcons
import app.what.foundation.ui.icons.filled.Features
import app.what.foundation.ui.icons.filled.Person as FilledPersonIcon

import app.what.features.account.components.rememberStackDialogController
import app.what.features.account.components.rememberStackSheetController

@Composable
internal fun SfeduMainScreen(
    state: State<SfeduState>,
    listener: Listener<SfeduEvent>
) {
    val dialog = rememberStackDialogController()
    val sheet = rememberStackSheetController()
    val shimmer = rememberShimmer()
    val uriHandler = LocalUriHandler.current
    
    val openDisciplineDetail: (Int) -> Unit = { disciplineId ->
        listener(SfeduEvent.DisciplineClicked(disciplineId))
        dialog.open(full = true, inStack = true) {
            val liveState = koinInject<SfeduController>().collectStates()
            SfeduDisciplineDetailPage(
                state = liveState,
                onBack = {
                    listener(SfeduEvent.DisciplineDetailClosed)
                    dialog.back()
                },
                onDisposeReset = {
                    listener(SfeduEvent.DisciplineDetailClosed)
                }
            )
        }
    }

    val openBrsDialog: () -> Unit = {
        dialog.open(true) {
            val liveState = koinInject<SfeduController>().collectStates()
            SfeduBrsDialog(
                state = liveState,
                listener = listener,
                onBack = { dialog.close() },
                onDisciplineClick = { discipline ->
                    openDisciplineDetail(discipline.ID)
                }
            )
        }
    }

    LaunchedEffect(Unit) {
        listener(SfeduEvent.MainOpened)
    }

    val pendingSection by AccountLaunchTarget.pendingSection.collectAsState()
    LaunchedEffect(pendingSection?.requestId) {
        val target = pendingSection ?: return@LaunchedEffect
        if (target.institutionId != null && target.institutionId != "sfedu") return@LaunchedEffect
        when (target.section) {
            "grades", "brs" -> {
                AccountLaunchTarget.consumeSection(target.requestId)
                openBrsDialog()
            }
            "discipline" -> {
                AccountLaunchTarget.consumeSection(target.requestId)
                val discId = target.itemId?.toIntOrNull()
                openBrsDialog()
                if (discId != null) {
                    openDisciplineDetail(discId)
                }
            }
        }
    }
    
    if (state.value.disciplinesFetchState is RemoteState.Error && state.value.disciplines.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .padding(horizontal = 16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(colorScheme.errorContainer.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudOff,
                        contentDescription = null,
                        tint = colorScheme.error,
                        modifier = Modifier.size(36.dp)
                    )
                }
                
                Gap(20)
                
                Text(
                    "Не удалось загрузить данные",
                    color = colorScheme.onSurface,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                
                Gap(8)
                
                Text(
                    "Проверьте интернет-соединение или повторите попытку позже.",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center
                )
                
                Gap(24)
                
                Button(
                    onClick = { listener(SfeduEvent.RetryClicked) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Повторить попытку")
                }
                
                Gap(8)
                
                TextButton(
                    onClick = { listener(SfeduEvent.LogoutClicked) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Выйти из аккаунта", color = colorScheme.error)
                }
            }
        }
        return
    }
    
    Column(
        modifier = Modifier
            .fillMaxSize()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 860.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ==========================================
        // 1. КАРТОЧКА ПРОФИЛЯ СТУДЕНТА (HEADER CARD)
        // ==========================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
                .background(colorScheme.surfaceContainer)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
            ) {
                Gap(16)
                
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        // Аватар с инициалами студента (ФИ)
                        val initials = state.value.displayShortName
                            .split(" ")
                            .mapNotNull { it.firstOrNull()?.toString() }
                            .take(2)
                            .joinToString("")
                        
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .clip(CircleShape)
                                .background(colorScheme.primary.copy(alpha = 0.15f))
                                .border(2.dp, colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (initials.isNotBlank()) {
                                Text(
                                    text = initials,
                                    color = colorScheme.primary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = null,
                                    tint = colorScheme.primary,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }
                        
                        Gap(16)
                        
                        Column(
                            modifier = Modifier.bclick(enabled = state.value.studentName.isNullOrBlank()) {
                                dialog.open(false) {
                                    SfeduProfileEditDialog(
                                        currentName = "",
                                        currentGroup = state.value.displayGroup ?: "",
                                        currentDirection = state.value.displayDirection ?: "",
                                        onSave = { name, group, direction ->
                                            listener(SfeduEvent.SaveProfile(name, group, direction))
                                            dialog.close()
                                        },
                                        onClose = { dialog.close() }
                                    )
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = state.value.displayShortName,
                                    color = colorScheme.onSurface,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (state.value.studentName.isNullOrBlank()) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Указать ФИО",
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            
                            // Курс и степень обучения (например: 2 курс • Бакалавриат)
                            val courseAndDegree = buildList {
                                state.value.displayCourse?.let { add("$it курс") }
                                state.value.displayDegree?.let { add(it) }
                            }.joinToString(" • ")
                            
                            if (courseAndDegree.isNotBlank()) {
                                Text(
                                    text = courseAndDegree,
                                    color = colorScheme.primary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            
                            state.value.displayDirection?.let { direction ->
                                Text(
                                    text = direction,
                                    color = colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                
                Gap(16)
                
                // Статистика (3 карточки как в ДГТУ)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                ) {
                    val avgRate = state.value.averageRate
                    val avgText = if (avgRate != null) {
                        val rounded = (avgRate * 10).toInt() / 10.0
                        if (rounded % 1.0 == 0.0) "${rounded.toInt()}" else "$rounded"
                    } else "—"
                    
                    StatBox(
                        data = avgText,
                        text = "Ср. балл",
                        accentColor = colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    
                    StatBox(
                        data = state.value.currentSemesterDisciplines.size.toString(),
                        text = "Предметов",
                        modifier = Modifier.weight(1f)
                    )
                    
                    StatBox(
                        data = state.value.examCount.toString(),
                        text = "Экзаменов",
                        modifier = Modifier.weight(1f)
                    )
                }
                
                Gap(16)
                
                // Кнопки действий: "Подробнее" и "Выйти"
                Row(
                    modifier = Modifier
                        .height(IntrinsicSize.Min)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(shapes.small)
                            .background(colorScheme.primary)
                            .weight(1f)
                            .bclick {
                                sheet.open(true) {
                                    SfeduStudentDetailSheet(
                                        state = state.value,
                                        onEditClicked = {
                                            sheet.close()
                                            dialog.open(true) {
                                                SfeduProfileEditDialog(
                                                    currentName = state.value.displayStudentName,
                                                    currentGroup = state.value.displayGroup
                                                        ?: "",
                                                    currentDirection = state.value.displayDirection
                                                        ?: "",
                                                    onSave = { name, group, direction ->
                                                        listener(
                                                            SfeduEvent.SaveProfile(
                                                                name,
                                                                group,
                                                                direction
                                                            )
                                                        )
                                                        dialog.close()
                                                    },
                                                    onClose = { dialog.close() }
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                    ) {
                        Text(
                            text = "Подробнее",
                            modifier = Modifier.padding(12.dp, 8.dp),
                            color = colorScheme.onPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    
                    Gap(8)
                    
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(48.dp)
                            .fillMaxHeight()
                            .clip(shapes.small)
                            .background(colorScheme.error)
                            .bclick {
                                listener(SfeduEvent.LogoutClicked)
                            }
                    ) {
                        Icons.AutoMirrored.Filled.Logout.Show(colorScheme.onError, 22)
                    }
                }
                
                Gap(16)
            }
        }
        
        Gap(16)
        
        // ==========================================
        // 2. СЕРВИСЫ (БЛОК БАЛЛЫ)
        // ==========================================
        InfoBlock(
            accentColor = colorScheme.primary,
            icon = WHATIcons.Features,
            title = "Баллы",
            description = "Оценки и дисциплины",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
        ) {
            openBrsDialog()
        }
        
        Gap(12)
        
        // ==========================================
        // 3. БЛОК НОВОСТЕЙ (ИНСТИТУТ)
        // ==========================================
        Column(
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Новости института",
                    style = typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                )
                TextButton(
                    onClick = { listener(SfeduEvent.OnShowAllNewsClicked) }
                ) {
                    Text("Все", fontSize = 14.sp, color = colorScheme.primary)
                }
            }
            
            Gap(8)
            
            if (state.value.newsFetchState == RemoteState.Loading && state.value.news.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .clip(shapes.large)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        repeat(3) {
                            Box(
                                modifier = Modifier
                                    .width(220.dp)
                                    .height(130.dp)
                                    .clip(shapes.large)
                                    .background(shimmer)
                            )
                        }
                    }
                }
            } else if (state.value.news.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .clip(shapes.large)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        state.value.news.forEach { item ->
                            NewItemView(item) {
                                listener(SfeduEvent.OnNewClicked(item.id))
                            }
                        }
                    }
                }
            }
        }
        
        Gap(40)
        SystemBarsGap()
    }
}

/**
 * Диалоговое окно с баллами и дисциплинами студента БРС ЮФУ
 */
@Composable
private fun SfeduBrsDialog(
    state: State<SfeduState>,
    listener: Listener<SfeduEvent>,
    onBack: () -> Unit,
    onDisciplineClick: (SfeduGradeDiscipline) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 860.dp)
    ) {
        // Единая тональная шапка в стиле DgtuMainPage / DgtuZachBookPage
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
                    .padding(bottom = 14.dp)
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
                        text = "Баллы БРС",
                        style = typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )

                    Box(
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .clip(CircleShape)
                            .background(colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${state.value.currentSemesterDisciplines.size} предм.",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary
                        )
                    }
                }

                Gap(6)

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    val avgRate = state.value.averageRate
                    val avgText = if (avgRate != null) {
                        val rounded = (avgRate * 10).toInt() / 10.0
                        if (rounded % 1.0 == 0.0) "${rounded.toInt()}" else "$rounded"
                    } else "—"

                    StatBox(
                        data = avgText,
                        text = "Ср. балл",
                        accentColor = colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )

                    StatBox(
                        data = state.value.currentSemesterDisciplines.size.toString(),
                        text = "Дисциплин",
                        accentColor = colorScheme.secondary,
                        modifier = Modifier.weight(1f)
                    )

                    StatBox(
                        data = state.value.examCount.toString(),
                        text = "Экзаменов",
                        accentColor = colorScheme.tertiary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Переключатель семестров (при 1-2 семестрах тянем по всей ширине)
        if (state.value.semesters.isNotEmpty()) {
            val semesters = state.value.semesters
            if (semesters.size <= 2) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    semesters.forEach { semester ->
                        SfeduSemesterChip(
                            semester = semester,
                            isSelected = semester.ID == state.value.selectedSemesterId,
                            modifier = Modifier.weight(1f),
                            onClick = { listener(SfeduEvent.SemesterSelected(semester.ID)) }
                        )
                    }
                }
            } else {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp)
                ) {
                    items(semesters, key = { it.ID }) { semester ->
                        SfeduSemesterChip(
                            semester = semester,
                            isSelected = semester.ID == state.value.selectedSemesterId,
                            onClick = { listener(SfeduEvent.SemesterSelected(semester.ID)) }
                        )
                    }
                }
            }
        }

        // Список дисциплин
        if (state.value.disciplinesFetchState == RemoteState.Loading && state.value.disciplines.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = colorScheme.primary)
            }
        } else if (state.value.currentSemesterDisciplines.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Нет дисциплин за выбранный семестр",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                items(state.value.currentSemesterDisciplines, key = { it.ID }) { discipline ->
                    val mark = state.value.currentSemesterMarks[discipline.ID.toString()]
                    CompactDisciplineCard(
                        discipline = discipline,
                        rawMark = mark,
                        onClick = { onDisciplineClick(discipline) }
                    )
                }

                item {
                    SystemBarsGap()
                }
            }
        }
    }
}

@Composable
private fun SfeduSemesterChip(
    semester: app.what.schedule.sfedu.grade.SfeduGradeSemester,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val seasonName = when (semester.Season) {
        "autumn" -> "Осень"
        "spring" -> "Весна"
        else -> semester.Season
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(CircleShape)
            .background(
                if (isSelected) colorScheme.primary
                else colorScheme.surfaceContainerHigh
            )
            .bclick(block = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text = "$seasonName ${semester.CalendarYear}",
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (isSelected) colorScheme.onPrimary else colorScheme.onSurface
        )
    }
}

/**
 * Карточка дисциплины в стиле приложения: числовой балл в прогресс-кольце и бейдж оценки
 */
@Composable
private fun CompactDisciplineCard(
    discipline: SfeduGradeDiscipline,
    rawMark: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val progress = if (discipline.MaxCurrentRate > 0) {
        (discipline.Rate.toFloat() / discipline.MaxCurrentRate.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val markLabel = formatSfeduMark(rawMark)
    val accentColor = getSfeduScoreColor(rawMark, discipline.Rate)
    val trackColor = colorScheme.surfaceContainerHighest

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.large)
            .background(colorScheme.surfaceContainer)
            .bclick(block = onClick)
            .padding(14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = discipline.SubjectName,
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
                val controlType = formatSfeduControlType(discipline.Type)
                if (controlType.isNotBlank()) {
                    Text(
                        text = controlType,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.primary
                    )
                    Text(
                        text = "•",
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = "${discipline.Rate} / ${discipline.MaxCurrentRate} б.",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurfaceVariant
                )

                if (markLabel != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(accentColor.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = markLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor
                        )
                    }
                }
            }

            // Преподаватель
            val teacherName = buildString {
                if (discipline.LastName.isNotBlank()) {
                    append(discipline.LastName)
                    if (discipline.FirstName.isNotBlank()) {
                        append(" ${discipline.FirstName.first()}.")
                    }
                    if (discipline.SecondName.isNotBlank()) {
                        append("${discipline.SecondName.first()}.")
                    }
                }
            }
            if (teacherName.isNotBlank()) {
                Gap(4)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = WHATIcons.FilledPersonIcon,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = teacherName,
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Gap(12)

        // Чистый числовой прогресс-индикатор (всегда цифры баллов внутри)
        Box(
            modifier = Modifier.size(50.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeWidth = 4.dp.toPx()
                drawArc(
                    color = trackColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                )
                if (progress > 0f) {
                    drawArc(
                        color = accentColor,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                }
            }
            Text(
                text = if (discipline.MaxCurrentRate > 0 || discipline.Rate > 0) "${discipline.Rate}" else "—",
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = accentColor
            )
        }
    }
}

@Composable
private fun StatBox(
    data: String,
    text: String,
    modifier: Modifier = Modifier,
    accentColor: Color = colorScheme.primary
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
            text = data,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = accentColor
        )
        Gap(2)
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Normal,
            color = colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SfeduStudentDetailSheet(
    state: SfeduState,
    onEditClicked: () -> Unit
) = Column(
    Modifier
        .fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = 860.dp)
        .padding(18.dp)
        .systemBarsPadding()
        .verticalScroll(rememberScrollState())
) {
    Text(
        "Анкета студента",
        style = typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface,
        modifier = Modifier.padding(bottom = 16.dp)
    )
    
    val items = buildList {
        add("ФИО" to state.displayStudentName)
        state.displayDirection?.let { add("Направление" to it) }
        state.displayFaculty?.let { add("Подразделение" to it) }
        state.displayCourse?.let { add("Курс" to "$it курс") }
        state.displayDegree?.let { add("Уровень образования" to it) }
        state.displayGroup?.let { add("Группа" to it) }
        state.displayEmail?.let { add("E-Mail" to it) }
        state.token?.let {
            val masked = if (it.length > 8) "${it.take(4)}...${it.takeLast(4)}" else "***"
            add("Токен БРС" to masked)
        }
    }
    
    KeyValueList(items = items)
    
    Gap(24)
    
    Button(
        onClick = onEditClicked,
        modifier = Modifier.fillMaxWidth(),
        shape = shapes.medium
    ) {
        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
        Gap(8)
        Text("Редактировать анкету")
    }
    
    Gap(16)
}

@Composable
private fun SfeduProfileEditDialog(
    currentName: String,
    currentGroup: String,
    currentDirection: String,
    onSave: (String, String, String) -> Unit,
    onClose: () -> Unit
) {
    val (name, setName) = useState(currentName)
    val (group, setGroup) = useState(currentGroup)
    val (direction, setDirection) = useState(currentDirection)
    
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
    ) {
        Text(
            "Редактирование профиля",
            style = typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
        )
        
        Gap(16)
        
        StyledTextField(
            name, setName,
            modifier = Modifier.fillMaxWidth(),
            debounce = 500,
            placeholder = "ФИО (напр. Иванов Иван Иванович)",
            shape = shapes.medium
        )
        
        Gap(12)
        
        StyledTextField(
            group, setGroup,
            modifier = Modifier.fillMaxWidth(),
            debounce = 500,
            placeholder = "Группа (напр. 5 группа)",
            shape = shapes.medium
        )
        
        Gap(12)
        
        StyledTextField(
            direction, setDirection,
            modifier = Modifier.fillMaxWidth(),
            debounce = 500,
            placeholder = "Направление подготовки",
            shape = shapes.medium
        )
        
        Gap(20)
        
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(
                onClick = onClose,
                modifier = Modifier.weight(1f)
            ) {
                Text("Отмена")
            }
            
            Button(
                onClick = { onSave(name, group, direction) },
                modifier = Modifier.weight(1f),
                shape = shapes.medium
            ) {
                Text("Сохранить")
            }
        }
    }
}

private fun formatSfeduControlType(type: String): String = when (type.trim().lowercase()) {
    "exam" -> "Экзамен"
    "credit" -> "Зачёт"
    "credit_grade", "grading_credit", "diff_credit", "differentiated_credit" -> "Дифф. зачёт"
    "course_work" -> "Курсовая работа"
    "course_project" -> "Курсовой проект"
    "practice" -> "Практика"
    "state_exam" -> "Госэкзамен"
    else -> type.trim()
}

private fun formatSfeduMark(rawMark: String?): String? {
    val norm = rawMark?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val upper = norm.uppercase()
    return when (upper) {
        "UNDEFINED", "NONE", "NULL", "N/A", "NA", "NOMARK", "NO_MARK", "NOT_SET" -> null
        "ECTS-A", "ECTS_A", "A" -> "A"
        "ECTS-B", "ECTS_B", "B" -> "B"
        "ECTS-C", "ECTS_C", "C" -> "C"
        "ECTS-D", "ECTS_D", "D" -> "D"
        "ECTS-E", "ECTS_E", "E" -> "E"
        "ECTS-F", "ECTS_F", "ECTS-FX", "ECTS_FX", "F", "FX" -> if (upper.endsWith("FX")) "FX" else "F"
        "CREDIT", "PASSED", "PASS", "CREDIT_PASSED", "ЗАЧЁТ", "ЗАЧЕТ", "ЗАЧТЕНО" -> "Зачёт"
        "NOTCREDIT", "NOCREDIT", "NOT_CREDIT", "NO_CREDIT", "NOT_PASSED", "FAILED", "FAIL", "НЕЗАЧЁТ", "НЕЗАЧЕТ", "НЕ ЗАЧТЕНО" -> "Незачёт"
        "EXCELLENT", "ОТЛИЧНО", "ОТЛ", "5" -> "Отл"
        "GOOD", "ХОРОШО", "ХОР", "4" -> "Хор"
        "SATISFACTORY", "УДОВЛЕТВОРИТЕЛЬНО", "УДОВЛ", "3" -> "Удовл"
        "UNSATISFACTORY", "НЕУДОВЛЕТВОРИТЕЛЬНО", "НЕУД", "2" -> "Неуд"
        "ABSENT", "НЕЯВКА" -> "Неявка"
        "NOTADMITTED", "NOT_ADMITTED", "НЕДОПУСК" -> "Недопуск"
        else -> null
    }
}

private fun getSfeduScoreColor(rawMark: String?, rate: Int): Color = when (rawMark?.trim()?.uppercase()) {
    "ECTS-A", "ECTS_A", "A", "EXCELLENT", "5" -> Color(0xFF22C55E)
    "ECTS-B", "ECTS_B", "B", "GOOD", "4" -> Color(0xFF3B82F6)
    "ECTS-C", "ECTS_C", "C" -> Color(0xFF0EA5E9)
    "ECTS-D", "ECTS_D", "D", "ECTS-E", "ECTS_E", "E", "SATISFACTORY", "3" -> Color(0xFFF59E0B)
    "CREDIT", "PASSED", "PASS", "CREDIT_PASSED", "ЗАЧЁТ", "ЗАЧЕТ", "ЗАЧТЕНО" -> Color(0xFF14B8A6)
    "ECTS-F", "ECTS_F", "ECTS-FX", "ECTS_FX", "F", "FX",
    "NOTCREDIT", "NOCREDIT", "NOT_CREDIT", "NO_CREDIT", "NOT_PASSED", "FAILED", "FAIL",
    "UNSATISFACTORY", "2", "ABSENT", "NOTADMITTED", "NOT_ADMITTED", "НЕЗАЧЁТ", "НЕЗАЧЕТ", "НЕ ЗАЧТЕНО" -> Color(0xFFEF4444)
    else -> when {
        rate >= 85 -> Color(0xFF22C55E)
        rate >= 71 -> Color(0xFF3B82F6)
        rate >= 60 -> Color(0xFFF59E0B)
        rate > 0 -> Color(0xFF64748B)
        else -> Color(0xFF8E8E93)
    }
}

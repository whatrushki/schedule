package app.what.schedule.features.settings.presentation.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.shapes
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.what.domain.constants.AppConstants
import app.what.domain.services.ReleaseNotes
import app.what.features.onboarding.presentation.loadBundledReleaseNotes
import app.what.foundation.services.AppNotification
import app.what.foundation.services.Event
import app.what.foundation.services.LocalNotificationService
import app.what.foundation.ui.Gap
import app.what.foundation.ui.Show
import app.what.foundation.ui.animations.AnimatedEnter
import app.what.foundation.ui.animations.LiquidBackground
import app.what.foundation.ui.animations.wiggle
import app.what.foundation.ui.bclick
import app.what.foundation.ui.icons.WHATIcons
import app.what.foundation.ui.icons.filled.Code
import app.what.foundation.ui.icons.filled.Telegram
import app.what.foundation.ui.useState
import app.what.foundation.utils.Analytics
import app.what.schedule.core.cache.FileCache
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.features.settings.generated.GeneratedLibraryEntry
import app.what.schedule.features.settings.generated.GeneratedTechStack
import app.what.schedule.features.settings.presentation.utils.rememberGithubStars
import app.what.schedule.ui.components.AsyncImageWithFallback
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import kotlin.math.cos
import kotlin.math.sin

private enum class AboutSection(val title: String) {
    PROFILE("Профиль"),
    HISTORY("История"),
    STACK("Стек")
}

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    val body: String? = null,
    val draft: Boolean = false
)

private sealed interface ChangelogBlock {
    data class Heading(val text: String) : ChangelogBlock
    data class Bullet(val text: String, val nested: Boolean = false) : ChangelogBlock
    data class Paragraph(val text: String) : ChangelogBlock
}

private data class TimelineReleaseEntry(
    val version: String,
    val date: String,
    val title: String,
    val blocks: List<ChangelogBlock>,
    val isCurrent: Boolean
)

private data class TechLibraryMeta(
    val matchPrefix: String,
    val displayName: String,
    val group: String,
    val role: String,
    val url: String
)

private data class ResolvedTechLibrary(
    val id: String,
    val name: String,
    val version: String,
    val group: String,
    val role: String,
    val url: String
)

// Справочник только для человекочитаемых описаний/ссылок.
// Список зависимостей и ВСЕ версии автоматически генерируются Gradle из gradle/libs.versions.toml.
private val TECH_META_RULES = listOf(
    TechLibraryMeta("org.jetbrains.kotlin:", "Kotlin", "UI и ядро", "Основной язык приложения и KMP-модулей", "https://kotlinlang.org/"),
    TechLibraryMeta("org.jetbrains.compose:", "Compose Multiplatform", "UI и ядро", "Декларативный UI для Android, Desktop, Web и iOS", "https://github.com/JetBrains/compose-multiplatform"),
    TechLibraryMeta("app.what.foundation:", "WHAT Foundation", "UI и ядро", "Общие KMP-модули: theming, delivery, navigation, auth, scraper", "https://github.com/whatrushki/compose-foundation"),
    TechLibraryMeta("com.materialkolor:", "Material Kolor", "UI и ядро", "Генерация светлых, тёмных и AMOLED-палитр Material 3", "https://github.com/jordond/MaterialKolor"),
    TechLibraryMeta("androidx.compose.material3:", "Material 3", "UI и ядро", "Компоненты и типографика Material You", "https://m3.material.io/"),
    TechLibraryMeta("io.coil-kt.coil3:", "Coil 3", "UI и ядро", "Асинхронная загрузка и дисковое кэширование изображений", "https://coil-kt.github.io/coil/"),
    TechLibraryMeta("io.github.alexzhirkevich:qrose", "QRose", "UI и ядро", "Генерация QR-кодов в личном кабинете", "https://github.com/alexzhirkevich/qrose"),
    TechLibraryMeta("io.ktor:", "Ktor Client", "Сеть и данные", "Мультиплатформенный HTTP-клиент для API вузов, ЛК и облака", "https://ktor.io/"),
    TechLibraryMeta("com.fleeksoft.ksoup:", "Ksoup Lite", "Сеть и данные", "HTML-парсер страниц расписания, новостей и ЛК", "https://github.com/fleeksoft/ksoup"),
    TechLibraryMeta("androidx.room:", "Room", "Сеть и данные", "Локальная БД расписания, избранных групп и преподавателей", "https://developer.android.com/jetpack/androidx/releases/room"),
    TechLibraryMeta("androidx.sqlite:", "SQLite Bundled", "Сеть и данные", "Кроссплатформенный движок SQLite", "https://developer.android.com/jetpack/androidx/releases/sqlite"),
    TechLibraryMeta("org.jetbrains.kotlinx:kotlinx-serialization", "Kotlinx Serialization", "Сеть и данные", "Сериализация JSON, конфигов и сезонных тем", "https://github.com/Kotlin/kotlinx.serialization"),
    TechLibraryMeta("org.jetbrains.kotlinx:kotlinx-datetime", "Kotlinx Datetime", "Сеть и данные", "Работа с датами и расписанием в KMP", "https://github.com/Kotlin/kotlinx-datetime"),
    TechLibraryMeta("org.apache.poi:", "Apache POI", "Сеть и данные", "Чтение таблиц Excel/XLSX расписаний", "https://poi.apache.org/"),
    TechLibraryMeta("com.squareup.okio:", "Okio", "Сеть и данные", "Эффективный ввод-вывод и работа с потоками", "https://square.github.io/okio/"),
    TechLibraryMeta("io.insert-koin:", "Koin", "Платформа и фон", "Внедрение зависимостей во всех модулях", "https://insert-koin.io/"),
    TechLibraryMeta("androidx.glance:", "Jetpack Glance", "Платформа и фон", "Виджеты расписания и ЛК на рабочий стол", "https://developer.android.com/jetpack/compose/glance"),
    TechLibraryMeta("androidx.work:", "WorkManager", "Платформа и фон", "Фоновая проверка замен, уведомлений ЛК и push", "https://developer.android.com/topic/libraries/architecture/workmanager"),
    TechLibraryMeta("androidx.navigation:", "AndroidX Navigation", "Платформа и фон", "Навигация между экранами", "https://developer.android.com/guide/navigation"),
    TechLibraryMeta("org.jetbrains.androidx.navigation:", "Compose Navigation", "Платформа и фон", "Мультиплатформенный роутинг Compose", "https://www.jetbrains.com/compose-multiplatform/"),
    TechLibraryMeta("org.jetbrains.androidx.lifecycle:", "Compose Lifecycle", "Платформа и фон", "Жизненный цикл KMP-экранов и ViewModel", "https://www.jetbrains.com/compose-multiplatform/"),
    TechLibraryMeta("com.jakewharton:process-phoenix", "Process Phoenix", "Платформа и фон", "Безопасный перезапуск процесса приложения", "https://github.com/JakeWharton/ProcessPhoenix"),
    TechLibraryMeta("com.yandex.android:", "Yandex Mobile Ads", "Платформа и фон", "Рекламный SDK (управляется в настройках)", "https://ads.yandex.com/")
)

private fun buildResolvedTechStack(entries: List<GeneratedLibraryEntry>): List<ResolvedTechLibrary> {
    val groupedByRule = linkedMapOf<String, MutableList<Pair<GeneratedLibraryEntry, TechLibraryMeta?>>>()

    for (entry in entries) {
        val rule = TECH_META_RULES.firstOrNull { entry.coordinate.startsWith(it.matchPrefix) }
        val bucketKey = rule?.matchPrefix ?: entry.coordinate
        groupedByRule.getOrPut(bucketKey) { mutableListOf() }.add(entry to rule)
    }

    val groupOrder = listOf("UI и ядро", "Сеть и данные", "Платформа и фон", "Другие зависимости")
    return groupedByRule.entries.map { (key, list) ->
        val sample = list.first().first
        val meta = list.first().second
        ResolvedTechLibrary(
            id = key,
            name = meta?.displayName ?: sample.coordinate.substringAfter(':'),
            version = sample.version,
            group = meta?.group ?: "Другие зависимости",
            role = meta?.role ?: sample.coordinate,
            url = meta?.url ?: "https://search.maven.org/artifact/${sample.coordinate.substringBefore(':')}/${sample.coordinate.substringAfter(':')}/${sample.version}/jar"
        )
    }.sortedWith(compareBy({ groupOrder.indexOf(it.group).let { i -> if (i < 0) 99 else i } }, { it.name.lowercase() }))
}

@Composable
fun AboutAppContent(
    appValues: AppValues,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    onFeedbackClick: (() -> Unit)? = null
) {
    val devSettingsUnlocked by appValues.devSettingsUnlocked.collect()
    val uriHandler = LocalUriHandler.current
    val notificationService = LocalNotificationService.current
    val httpClient: HttpClient = koinInject()
    val scope = rememberCoroutineScope()

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { AboutSection.entries.size })
    var versionClickCount by useState(0)
    var showFireworks by useState(false)

    var changelogEntries by remember { mutableStateOf<List<TimelineReleaseEntry>>(emptyList()) }
    var changelogLoading by remember { mutableStateOf(false) }

    LaunchedEffect(versionClickCount) {
        if (versionClickCount == 10) {
            showFireworks = true
            notificationService?.notify(
                AppNotification(
                    title = "Developer Mode",
                    message = "Developer Mode Unlocked!",
                    urgency = Event.Urgency.MEDIUM
                )
            )
            Analytics.logEasterEggFound("version taps in 'about app'")
            appValues.devSettingsUnlocked.set(true)
            kotlinx.coroutines.delay(4000L)
            showFireworks = false
        }
    }

    // Предзагружаем историю сразу, чтобы свайп на вкладку был мгновенным и без скачков размера
    LaunchedEffect(Unit) {
        if (changelogEntries.isNotEmpty()) return@LaunchedEffect
        changelogLoading = true
        val localEntries = buildLocalReleaseEntries(appValues)
        changelogEntries = localEntries

        val fetched = runCatching {
            val response = httpClient.get("https://api.github.com/repos/whatrushki/schedule/releases?per_page=10")
            if (!response.status.isSuccess()) return@runCatching emptyList<TimelineReleaseEntry>()
            val parser = Json { ignoreUnknownKeys = true; isLenient = true }
            val dtos = parser.decodeFromString<List<GitHubReleaseDto>>(response.bodyAsText())
            dtos.filter { !it.draft }.map { dto ->
                val cleanVer = dto.tagName.trim().removePrefix("v")
                val blocks = parseReleaseMarkdown(dto.body.orEmpty(), cleanVer)
                val rawTitle = dto.name
                    .removePrefix("v$cleanVer")
                    .removePrefix(cleanVer)
                    .trim(' ', '—', '–', '-', ':')
                val bodyHeading = blocks.firstOrNull { it is ChangelogBlock.Heading }
                    ?.let { (it as ChangelogBlock.Heading).text }
                    ?.takeIf { it.length in 4..72 }
                val titleText = rawTitle
                    .ifBlank { bodyHeading.orEmpty() }
                    .ifBlank { "Релиз v$cleanVer" }
                TimelineReleaseEntry(
                    version = cleanVer,
                    date = dto.publishedAt?.substringBefore('T').orEmpty(),
                    title = titleText,
                    blocks = blocks,
                    isCurrent = cleanVer == AppConstants.VERSION_NAME
                )
            }
        }.getOrDefault(emptyList())

        if (fetched.isNotEmpty()) {
            val byVer = LinkedHashMap<String, TimelineReleaseEntry>()
            localEntries.forEach { byVer[it.version] = it }
            fetched.forEach { remote ->
                val existing = byVer[remote.version]
                if (existing == null || (!existing.isCurrent && remote.blocks.size >= existing.blocks.size)) {
                    byVer[remote.version] = remote
                }
            }
            changelogEntries = byVer.values.toList()
        }
        changelogLoading = false
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(500.dp)
            .background(colorScheme.surface)
    ) {
        val layer1 = colorScheme.primary.copy(alpha = 0.14f) to colorScheme.tertiary.copy(alpha = 0.14f)
        val layer2 = colorScheme.tertiary.copy(alpha = 0.10f) to colorScheme.primaryContainer.copy(alpha = 0.16f)

        LiquidBackground(
            layers = listOf(layer1, layer2),
            modifier = Modifier.matchParentSize()
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AboutSectionSwitcher(
                selectedIndex = pagerState.currentPage,
                onSelect = { section ->
                    scope.launch { pagerState.animateScrollToPage(section.ordinal) }
                },
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            Gap(12)

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) { page ->
                when (AboutSection.entries[page]) {
                    AboutSection.PROFILE -> AboutProfileScene(
                        devSettingsUnlocked = devSettingsUnlocked,
                        uriHandler = uriHandler,
                        onFeedbackClick = { onFeedbackClick?.invoke() },
                        onVersionClick = {
                            versionClickCount++
                            if (versionClickCount in 3..9 step 3) {
                                notificationService?.notify(
                                    AppNotification(
                                        title = "",
                                        message = "${10 - versionClickCount}...",
                                        urgency = Event.Urgency.LOW
                                    )
                                )
                            }
                        }
                    )
                    AboutSection.HISTORY -> AboutHistoryScene(
                        entries = changelogEntries,
                        isLoading = changelogLoading && changelogEntries.isEmpty()
                    )
                    AboutSection.STACK -> AboutStackScene(
                        uriHandler = uriHandler
                    )
                }
            }
        }

        if (showFireworks) {
            SimpleFireworks(modifier = Modifier.matchParentSize())
        }
    }
}

private suspend fun buildLocalReleaseEntries(appValues: AppValues): List<TimelineReleaseEntry> {
    val bundled = runCatching { loadBundledReleaseNotes() }.getOrNull()
    val cached = appValues.cachedReleaseNotes.get()?.let { ReleaseNotes.fromJson(it) }
    return listOfNotNull(bundled, cached)
        .distinctBy { it.version }
        .sortedByDescending { it.versionCode }
        .map { notes ->
            val blocks = buildList {
                if (notes.highlights.isNotEmpty()) {
                    add(ChangelogBlock.Heading("Ключевые изменения"))
                    notes.highlights.forEach { hl ->
                        val text = buildString {
                            append("**${hl.title}**")
                            if (hl.description.isNotBlank()) append(" — ${hl.description}")
                        }
                        add(ChangelogBlock.Bullet(text))
                    }
                }
                if (notes.categories.isNotEmpty()) {
                    notes.categories.forEach { cat ->
                        add(ChangelogBlock.Heading(cat.categoryTitle))
                        cat.items.forEach { item ->
                            add(ChangelogBlock.Bullet(item))
                        }
                    }
                } else {
                    notes.changelog.forEach { item ->
                        add(ChangelogBlock.Bullet(item))
                    }
                }
            }
            TimelineReleaseEntry(
                version = notes.version,
                date = notes.releaseDate.orEmpty(),
                title = notes.title ?: "Релиз v${notes.version}",
                blocks = blocks,
                isCurrent = notes.version == AppConstants.VERSION_NAME
            )
        }
}

/**
 * Структурированный парсер Markdown релизов GitHub:
 * - различает секционные заголовки (`##`, `###`, `- **Раздел**:`), верхнеуровневые и вложенные списки;
 * - убирает дублирующий заголовок версии, горизонтальные разделители и HTML-комментарии;
 * - не режет строки по случайным двоеточиям (например в `whatschedule://...` или `https://...`).
 */
private fun parseReleaseMarkdown(markdown: String, version: String): List<ChangelogBlock> {
    if (markdown.isBlank()) return emptyList()
    val cleanInput = markdown.replace(Regex("<!--[\\s\\S]*?-->"), "")
    val result = mutableListOf<ChangelogBlock>()

    for (rawLine in cleanInput.lines()) {
        val leadingSpaces = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
        val trimmed = rawLine.trim()
        if (trimmed.isBlank()) continue
        if (trimmed.matches(Regex("^[-*_]{3,}$"))) continue

        val headingMatch = Regex("^#{1,6}\\s+(.+)$").find(trimmed)
        if (headingMatch != null) {
            val headingText = stripInlineMarkersForHeading(headingMatch.groupValues[1])
            val isVersionRepeat = headingText.contains(version, ignoreCase = true) ||
                headingText.startsWith("Что нового", ignoreCase = true)
            if (!isVersionRepeat && headingText.isNotBlank()) {
                result += ChangelogBlock.Heading(headingText)
            }
            continue
        }

        val bulletMatch = Regex("^(?:[-*+•]|\\d+[.)])\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            val content = bulletMatch.groupValues[1].trim()
            val nested = leadingSpaces >= 2
            val isSectionBullet = !nested && (
                (content.startsWith("**") && (content.endsWith("**:") || content.endsWith("**:**"))) ||
                    (content.startsWith("**") && content.endsWith(":") && !content.removePrefix("**").contains("**"))
                )
            if (isSectionBullet) {
                val sectionName = content
                    .removeSuffix(":")
                    .removeSurrounding("**")
                    .removeSuffix(":")
                    .trim()
                if (sectionName.isNotBlank()) {
                    result += ChangelogBlock.Heading(sectionName)
                }
            } else if (content.isNotBlank()) {
                result += ChangelogBlock.Bullet(content, nested = nested)
            }
            continue
        }

        val isPlainSection = trimmed.startsWith("**") &&
            (trimmed.endsWith("**:") || trimmed.endsWith(":**")) &&
            trimmed.length <= 64
        if (isPlainSection) {
            val sectionName = trimmed
                .removeSurrounding("**")
                .removeSuffix(":")
                .trim()
            if (sectionName.isNotBlank() && !sectionName.startsWith("Что нового", ignoreCase = true)) {
                result += ChangelogBlock.Heading(sectionName)
            }
            continue
        }

        result += ChangelogBlock.Paragraph(trimmed)
    }

    return result
}

private fun stripInlineMarkersForHeading(raw: String): String {
    return raw
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .trim(' ', ':')
}

private fun renderInlineMarkdown(
    text: String,
    primaryColor: Color,
    boldColor: Color,
    codeBgColor: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val len = text.length
    while (i < len) {
        when {
            // Markdown link: [label](url)
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < len && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        withStyle(
                            SpanStyle(
                                color = primaryColor,
                                textDecoration = TextDecoration.Underline,
                                fontWeight = FontWeight.Medium
                            )
                        ) {
                            append(label)
                        }
                        i = closeParen + 1
                        continue
                    }
                }
                append(text[i])
                i++
            }
            // Bold: **text** or __text__
            (text.startsWith("**", i) || text.startsWith("__", i)) -> {
                val delim = text.substring(i, i + 2)
                val end = text.indexOf(delim, i + 2)
                if (end > i + 2) {
                    val inner = text.substring(i + 2, end)
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = boldColor)) {
                        append(inner)
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            // Inline code: `code`
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    val code = text.substring(i + 1, end)
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = primaryColor,
                            background = codeBgColor
                        )
                    ) {
                        append(" $code ")
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            // Strikethrough: ~~text~~
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

@Composable
private fun AboutSectionSwitcher(
    selectedIndex: Int,
    onSelect: (AboutSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.72f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        AboutSection.entries.forEachIndexed { index, section ->
            val isSelected = index == selectedIndex
            val bg by animateColorAsState(
                if (isSelected) colorScheme.primary else Color.Transparent,
                label = "tabBg"
            )
            val fg by animateColorAsState(
                if (isSelected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                label = "tabFg"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(bg)
                    .bclick { onSelect(section) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = section.title,
                    style = typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun AboutProfileScene(
    devSettingsUnlocked: Boolean?,
    uriHandler: UriHandler,
    onFeedbackClick: () -> Unit,
    onVersionClick: () -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
        ) {
            DevProfile(
                avatarUrl = AppConstants.APP_OWNER_GITHUB_AVATAR_URL,
                name = AppConstants.APP_OWNER_GITHUB_NICKNAME,
                role = AppConstants.APP_OWNER_ROLE
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SocialChip(
                    icon = WHATIcons.Code,
                    text = "GitHub",
                    iconSize = 18.dp,
                    onClick = { uriHandler.openUri(AppConstants.APP_OWNER_GITHUB_URL) }
                )
                SocialChip(
                    icon = WHATIcons.Telegram,
                    text = "Telegram",
                    iconSize = 22.dp,
                    color = Color(0xFF2AABEE),
                    onClick = { uriHandler.openUri(AppConstants.APP_OWNER_TELEGRAM_URL) }
                )
            }

            Spacer(Modifier.height(2.dp))

            RepoStatsCard(
                owner = AppConstants.APP_GITHUB_URL.split("/").dropLast(1).last(),
                repo = AppConstants.APP_GITHUB_URL.split("/").last(),
                repoUrl = AppConstants.APP_GITHUB_URL,
                uriHandler = uriHandler
            )

            FeedbackCard(onClick = onFeedbackClick)

            Text(
                text = "schedule v${AppConstants.VERSION_NAME}",
                style = typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.secondary,
                modifier = Modifier
                    .clip(CircleShape)
                    .bclick(devSettingsUnlocked != true, block = onVersionClick)
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun AboutHistoryScene(
    entries: List<TimelineReleaseEntry>,
    isLoading: Boolean
) {
    when {
        isLoading -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
            }
        }
        entries.isEmpty() -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "История версий пока недоступна",
                    style = typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
        else -> {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(entries, key = { idx, item -> "${item.version}_$idx" }) { index, entry ->
                    TimelineReleaseCard(
                        entry = entry,
                        initiallyExpanded = index == 0,
                        isLast = index == entries.lastIndex
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineReleaseCard(
    entry: TimelineReleaseEntry,
    initiallyExpanded: Boolean,
    isLast: Boolean
) {
    var expanded by remember(entry.version) { mutableStateOf(initiallyExpanded) }
    val primaryColor = colorScheme.primary
    val onSurfaceColor = colorScheme.onSurface
    val codeBg = colorScheme.primary.copy(alpha = 0.11f)
    val lineColor = colorScheme.outlineVariant.copy(alpha = 0.6f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        Canvas(
            modifier = Modifier
                .width(22.dp)
                .fillMaxHeight()
        ) {
            val cx = size.width * 0.5f
            val nodeY = 18.dp.toPx()
            if (!isLast) {
                drawLine(
                    color = lineColor,
                    start = Offset(cx, nodeY + 6.dp.toPx()),
                    end = Offset(cx, size.height + 8.dp.toPx()),
                    strokeWidth = 2.dp.toPx()
                )
            }
            if (entry.isCurrent) {
                drawCircle(
                    color = primaryColor.copy(alpha = 0.22f),
                    radius = 8.5.dp.toPx(),
                    center = Offset(cx, nodeY)
                )
                drawCircle(
                    color = primaryColor,
                    radius = 4.5.dp.toPx(),
                    center = Offset(cx, nodeY)
                )
            } else {
                drawCircle(
                    color = lineColor,
                    radius = 4.dp.toPx(),
                    center = Offset(cx, nodeY)
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .clip(shapes.medium)
                .background(
                    if (entry.isCurrent) colorScheme.primaryContainer.copy(alpha = 0.42f)
                    else colorScheme.surfaceContainerLow.copy(alpha = 0.84f)
                )
                .animateContentSize()
                .bclick(entry.blocks.isNotEmpty()) { expanded = !expanded }
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (entry.isCurrent) colorScheme.primary
                                else colorScheme.surfaceContainerHighest
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "v${entry.version}",
                            style = typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = if (entry.isCurrent) colorScheme.onPrimary else colorScheme.onSurfaceVariant
                        )
                    }

                    if (entry.date.isNotBlank()) {
                        Text(
                            text = entry.date,
                            style = typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (entry.blocks.isNotEmpty()) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (entry.title.isNotBlank()) {
                Gap(4)
                Text(
                    text = entry.title,
                    style = typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface
                )
            }

            if (expanded && entry.blocks.isNotEmpty()) {
                Gap(8)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    entry.blocks.forEach { block ->
                        when (block) {
                            is ChangelogBlock.Heading -> {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = block.text,
                                    style = typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryColor
                                )
                            }
                            is ChangelogBlock.Bullet -> {
                                val annotated = remember(block.text, primaryColor, onSurfaceColor) {
                                    renderInlineMarkdown(
                                        text = block.text,
                                        primaryColor = primaryColor,
                                        boldColor = onSurfaceColor,
                                        codeBgColor = codeBg
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = if (block.nested) 12.dp else 0.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = if (block.nested) "◦" else "•",
                                        style = typography.bodySmall,
                                        color = if (block.nested) colorScheme.onSurfaceVariant else primaryColor,
                                        modifier = Modifier.padding(end = 6.dp)
                                    )
                                    Text(
                                        text = annotated,
                                        style = typography.bodySmall,
                                        lineHeight = 17.sp,
                                        color = colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            is ChangelogBlock.Paragraph -> {
                                val annotated = remember(block.text, primaryColor, onSurfaceColor) {
                                    renderInlineMarkdown(
                                        text = block.text,
                                        primaryColor = primaryColor,
                                        boldColor = onSurfaceColor,
                                        codeBgColor = codeBg
                                    )
                                }
                                Text(
                                    text = annotated,
                                    style = typography.bodySmall,
                                    lineHeight = 17.sp,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutStackScene(
    uriHandler: UriHandler
) {
    val grouped = remember {
        buildResolvedTechStack(GeneratedTechStack.libraries).groupBy { it.group }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        grouped.forEach { (groupTitle, libs) ->
            item(key = "header_$groupTitle") {
                Text(
                    text = groupTitle.uppercase(),
                    style = typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                )
            }
            items(libs, key = { it.id }) { lib ->
                Surface(
                    onClick = { uriHandler.openUri(lib.url) },
                    shape = shapes.medium,
                    color = colorScheme.surfaceContainerLow.copy(alpha = 0.86f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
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
                                Text(
                                    text = lib.name,
                                    style = typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colorScheme.primary.copy(alpha = 0.12f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "v${lib.version}",
                                        style = typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = colorScheme.primary
                                    )
                                }
                            }

                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(14.dp)
                            )
                        }

                        Text(
                            text = lib.role,
                            style = typography.bodySmall,
                            lineHeight = 16.sp,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

private const val OWNER_AVATAR_CACHE_TTL_MS = 21L * 24 * 60 * 60 * 1000L // 3 недели

@Composable
private fun DevProfile(avatarUrl: String, name: String, role: String) {
    val koin = getKoin()
    val fileCache = remember { koin.getOrNull<FileCache>() }
    val httpClient = remember { koin.getOrNull<HttpClient>() }
    val context = LocalPlatformContext.current
    val cacheKey = remember(avatarUrl) { "about_owner_avatar_${avatarUrl.hashCode()}.bin" }
    var avatarBytes by remember(avatarUrl) { mutableStateOf<ByteArray?>(null) }
    var cacheChecked by remember(avatarUrl) { mutableStateOf(fileCache == null) }

    LaunchedEffect(avatarUrl, fileCache) {
        val cache = fileCache ?: return@LaunchedEffect
        val cached = runCatching { cache.get(cacheKey) }.getOrNull()
        if (cached != null && cached.isNotEmpty()) {
            avatarBytes = cached
            cacheChecked = true
            return@LaunchedEffect
        }
        cacheChecked = true
        val client = httpClient ?: return@LaunchedEffect
        val downloaded = runCatching {
            val response = client.get(avatarUrl)
            if (response.status.isSuccess()) response.readRawBytes() else null
        }.getOrNull()
        if (downloaded != null && downloaded.isNotEmpty()) {
            runCatching { cache.put(cacheKey, downloaded, OWNER_AVATAR_CACHE_TTL_MS) }
            avatarBytes = downloaded
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .border(
                    2.dp,
                    Brush.linearGradient(listOf(colorScheme.primary, colorScheme.tertiary)),
                    CircleShape
                )
                .padding(4.dp)
                .clip(CircleShape)
                .background(colorScheme.surfaceContainerHigh)
        ) {
            when {
                avatarBytes != null -> {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(avatarBytes)
                            .crossfade(true)
                            .build(),
                        contentDescription = name,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                cacheChecked -> {
                    AsyncImageWithFallback(
                        avatarUrl,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        Gap(10)

        Text(
            text = name,
            style = typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
        )
        Text(
            text = role,
            style = typography.bodyMedium,
            color = colorScheme.secondary
        )
    }
}

@Composable
private fun SocialChip(
    icon: ImageVector,
    text: String,
    iconSize: Dp = 18.dp,
    color: Color = colorScheme.primary,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = shapes.medium,
        color = colorScheme.surfaceContainerHigh.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.1f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(iconSize)
            )
            Gap(8)
            Text(
                text = text,
                style = typography.labelLarge,
                color = colorScheme.onSurface,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun RepoStatsCard(
    owner: String,
    repo: String,
    repoUrl: String,
    uriHandler: UriHandler
) {
    val stars = rememberGithubStars(owner, repo)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.medium)
            .background(
                Brush.horizontalGradient(
                    listOf(colorScheme.primary.copy(0.1f), colorScheme.tertiary.copy(0.1f))
                )
            )
            .bclick { uriHandler.openUri(repoUrl) }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text("Source Code", style = typography.labelSmall, color = colorScheme.secondary)
            Text(
                "GitHub Repository",
                style = typography.titleSmall,
                color = colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
        }

        AnimatedEnter(stars != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icons.Default.Star.Show(
                    Color(0xFFFFB300),
                    16,
                    Modifier.wiggle(15f)
                )
                Gap(4)
                Text(stars ?: "~", style = typography.titleSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun FeedbackCard(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.medium)
            .background(colorScheme.primary)
            .bclick(block = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Обратная связь",
                style = typography.titleSmall,
                color = colorScheme.onPrimary,
                fontWeight = FontWeight.Bold
            )
            Gap(2)
            Text(
                "Сообщить об ошибке или идее",
                style = typography.bodySmall,
                color = colorScheme.onPrimary.copy(alpha = 0.8f)
            )
        }
        Gap(12)
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onPrimary
        )
    }
}

@Composable
private fun SimpleFireworks(modifier: Modifier = Modifier) {
    val particles = remember { List(50) { FireworkParticle() } }
    val transition = rememberInfiniteTransition(label = "Fireworks")
    val time by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2000, easing = LinearEasing)),
        label = "Time"
    )

    Canvas(modifier = modifier) {
        val centerX = size.width / 2
        val centerY = size.height / 2

        particles.forEachIndexed { index, particle ->
            val progress = (time + index * 0.02f) % 1f
            val radius = progress * size.width * 0.6f
            val alpha = 1f - progress

            val x = centerX + cos(particle.angle) * radius
            val y = centerY + sin(particle.angle) * radius

            drawCircle(
                color = particle.color.copy(alpha = alpha.coerceIn(0f, 1f)),
                radius = particle.size * (1f - progress * 0.5f),
                center = Offset(x, y)
            )
        }
    }
}

private data class FireworkParticle(
    val angle: Float = (kotlin.random.Random.nextDouble() * 2 * kotlin.math.PI).toFloat(),
    val color: Color = listOf(
        Color(0xFFFF5252), Color(0xFF448AFF), Color(0xFF69F0AE), Color(0xFFFFD740)
    ).random(),
    val size: Float = (kotlin.random.Random.nextDouble() * 10 + 5).toFloat()
)

package app.what.schedule.features.dev.presentation


import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.clip
import app.what.foundation.ui.components.AsyncImageWithFallback
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.shapes
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import app.what.foundation.ui.Gap
import app.what.foundation.ui.SegmentTab
import app.what.foundation.ui.controllers.rememberDialogController
import app.what.foundation.network.monitor.NetworkMonitor
import app.what.foundation.network.monitor.NetworkRequest
import app.what.foundation.network.monitor.StatusCategory
import app.what.foundation.utils.ShareData
import app.what.foundation.utils.ShareManager
import app.what.foundation.utils.currentTimeMillis
import app.what.foundation.utils.rememberShareManager
import app.what.schedule.features.dev.presentation.components.Filter
import app.what.schedule.features.dev.presentation.components.FilteredList
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.log10
import kotlin.math.pow


@Composable
fun NetworksPane(
    modifier: Modifier = Modifier
) {
    val dialog = rememberDialogController()
    val shareManager = rememberShareManager()
    FilteredList(
        "Сетевые запросы",
        values = NetworkMonitor.requests,
        vKey = { it.id },
        vContent = {
            NetworkRequestItem(it) {
                dialog.open(true) {
                    NetworkRequestDialog(it, onBack = { dialog.close() })
                }
            }
        },
        exportValues = {
            shareManager.share(
                ShareData.Text(
                    text = NetworkMonitor.exportRequests(),
                    title = "Сетевые логи"
                )
            )
        },
        clearValues = NetworkMonitor::clearRequests,
        setIsMonitoringPaused = NetworkMonitor::setMonitoringPause,
        isMonitoringPaused = NetworkMonitor.isMonitoringPaused,
        modifier = modifier,
        filter = NetworkFilter(),
        filterHelpItems = listOf(
            "method:POST" to "Фильтр по методу (GET, POST, PUT, DELETE)",
            "status:500" to "Фильтр по коду статуса",
            "is:success" to "Только успешные запросы (200-299)",
            "is:error" to "Только ошибки (4xx, 5xx, обрыв сети)",
            "url:google" to "Явный поиск по вхождению в URL",
            "api/v1" to "Быстрый поиск по части URL"
        ),
        quickFilters = listOf(
            "Ошибки" to "is:error",
            "2xx" to "is:success",
            "GET" to "method:GET",
            "POST" to "method:POST"
        )
    )
}

class NetworkFilter : Filter<NetworkRequest> {
    private val methodFilters = mutableListOf<String>()
    private val statusFilters = mutableListOf<Int>()
    private val textFilters =
        mutableListOf<String>()
    
    private var isSuccessFilter: Boolean? = null
    
    override fun clearFilters() {
        methodFilters.clear()
        statusFilters.clear()
        textFilters.clear()
        isSuccessFilter = null
    }
    
    override fun parseQuery(query: String) {
        clearFilters()
        
        // Разбиваем по пробелам, игнорируя пустые части
        val tokens = query.trim().split("\\s+".toRegex())
        
        tokens.forEach { token ->
            when {
                token.startsWith("method:", ignoreCase = true) -> {
                    val value = token.substringAfter(":")
                    if (value.isNotBlank()) methodFilters.add(value.uppercase())
                }
                
                token.startsWith("status:", ignoreCase = true) -> {
                    token.substringAfter(":").toIntOrNull()?.let {
                        statusFilters.add(it)
                    }
                }
                
                token.startsWith("is:", ignoreCase = true) -> {
                    val value = token.substringAfter(":").lowercase()
                    when (value) {
                        "success" -> isSuccessFilter = true
                        "error" -> isSuccessFilter = false
                    }
                }
                
                // Обработка url: отдельно, если пользователь явно написал url:google
                token.startsWith("url:", ignoreCase = true) -> {
                    val value = token.substringAfter(":")
                    if (value.isNotBlank()) textFilters.add(value)
                }
                
                // Все остальное считаем простым поиском по URL/Host
                else -> {
                    if (token.isNotBlank()) textFilters.add(token)
                }
            }
        }
    }
    
    override fun matches(value: NetworkRequest): Boolean {
        // 1. Фильтр по методу (строгое совпадение)
        if (methodFilters.isNotEmpty()) {
            if (value.method.uppercase() !in methodFilters) return false
        }
        
        // 2. Фильтр по статусу (строгое совпадение)
        if (statusFilters.isNotEmpty()) {
            if (value.statusCode !in statusFilters) return false
        }
        
        // 3. Фильтр is:success / is:error
        if (isSuccessFilter != null) {
            val isSuccessCode = value.statusCode in 200..299
            
            if (isSuccessFilter == true) {
                // Если ищем успех, то должен быть 2xx
                if (!isSuccessCode) return false
            } else {
                // Если ищем ошибку (is:error):
                // Это либо код >= 400, либо нет кода (ошибка сети), либо поле error не пустое, либо таймаут
                val hasErrorCode = (value.statusCode ?: 0) >= 400
                val hasNetworkError = value.error != null
                val isStalled = value.isPending && (currentTimeMillis() - value.requestTime > 60_000)
                
                if (!hasErrorCode && !hasNetworkError && !isStalled) return false
            }
        }
        
        // 4. Текстовый поиск (URL или Хост содержит ХОТЯ БЫ ОДИН из фильтров)
        if (textFilters.isNotEmpty()) {
            val matchesAny = textFilters.any { filter ->
                value.url.contains(filter, ignoreCase = true)
            }
            if (!matchesAny) return false
        }
        
        return true
    }
}

@Composable
fun NetworkRequestItem(request: NetworkRequest, onClick: () -> Unit) {
    val isPending = request.isPending
    val isStalled = isPending && (currentTimeMillis() - request.requestTime > 60_000)
    
    val isError = isStalled || request.error != null || (request.statusCode != null && request.statusCode!! >= 400)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(shapes.medium)
            .background(
                if (isError) colorScheme.errorContainer.copy(alpha = 0.25f)
                else colorScheme.surfaceContainerLow
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1. Метод (Badge)
        MethodBadge(request.method)
        
        Gap(8)
        
        // 2. Основная инфа (URL) - Weight 1f, чтобы занимать все доступное место
        Column(
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = request.path,
                color = colorScheme.onSurface,
                style = typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Gap(2)
            Text(
                text = request.host,
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        
        Gap(8)
        
        // 3. Правая часть (Статус и время) - Фиксируется по контенту с align End
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.widthIn(min = 60.dp) // Минимальная ширина чтобы не скакало
        ) {
            if (isPending && !isStalled) {
                // Аккуратный лоадер
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colorScheme.primary
                )
            } else {
                // Статус код
                if (isStalled) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Timeout",
                        tint = Color(0xFFF57C00),
                        modifier = Modifier.size(16.dp)
                    )
                } else if (request.error != null) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Error",
                        tint = colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                } else {
                    Text(
                        text = request.statusCode.toString(),
                        style = typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = getStatusTextColor(request.statusCategory)
                    )
                }
                
                Gap(4)
                
                // Время
                Text(
                    text = formatTime(request.requestTime),
                    style = typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun MethodBadge(method: String) {
    val isDark = colorScheme.background.luminance() < 0.5f
    val (bgColor, textColor) = when (method.uppercase()) {
        "GET" -> if (isDark) Color(0xFF15324A) to Color(0xFF64B5F6) else Color(0xFFE3F2FD) to Color(0xFF1565C0)
        "POST" -> if (isDark) Color(0xFF341E47) to Color(0xFFCE93D8) else Color(0xFFF3E5F5) to Color(0xFF7B1FA2)
        "PUT" -> if (isDark) Color(0xFF422814) to Color(0xFFFFB74D) else Color(0xFFFFF3E0) to Color(0xFFEF6C00)
        "DELETE" -> if (isDark) Color(0xFF441A1E) to Color(0xFFEF9A9A) else Color(0xFFFFEBEE) to Color(0xFFC62828)
        "PATCH" -> if (isDark) Color(0xFF123633) to Color(0xFF80CBC4) else Color(0xFFE0F2F1) to Color(0xFF00695C)
        else -> colorScheme.surfaceContainerHighest to colorScheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .width(48.dp)
            .clip(shapes.small)
            .background(bgColor)
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = method.take(4),
            style = typography.labelSmall,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            color = textColor
        )
    }
}

@Composable
fun getStatusTextColor(category: StatusCategory): Color {
    val isDark = colorScheme.background.luminance() < 0.5f
    return when (category) {
        StatusCategory.Success -> if (isDark) Color(0xFF66BB6A) else Color(0xFF2E7D32)
        StatusCategory.Redirect -> if (isDark) Color(0xFFFFB74D) else Color(0xFFF57C00)
        StatusCategory.Error -> colorScheme.error
        else -> colorScheme.onSurfaceVariant
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkRequestDialog(
    request: NetworkRequest,
    onBack: (() -> Unit)? = null,
) = Surface(
    modifier = Modifier.fillMaxSize(),
    color = colorScheme.surface
) {
    
    val shareManager = rememberShareManager()
    Column(modifier = Modifier.fillMaxSize()) {
        CenterAlignedTopAppBar(
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад",
                            tint = colorScheme.onSurface
                        )
                    }
                }
            },
            title = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = request.host,
                        style = typography.titleSmall
                    )
                    // Компактный статус под заголовком
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val statusText = when (val code = request.statusCode) {
                            null -> when {
                                request.error != null -> "Failed (${request.error})"
                                request.isPending && (currentTimeMillis() - request.requestTime > 60_000) -> "Timed out"
                                else -> "Loading..."
                            }
                            else -> "$code ${getStatusText(code)}"
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    getStatusTextColor(request.statusCategory),
                                    CircleShape
                                )
                        )
                        Gap(6)
                        Text(
                            text = statusText,
                            style = typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            actions = {
                // Кнопка Share
                IconButton(onClick = { shareCurl(shareManager, request) }) {
                    Icon(Icons.Default.Share, "Share")
                }
            }
        )
        
        HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.3f))
        
        // --- Tabs ---
        val tabs = listOf("Overview", "Request", "Response")
        val pagerState = rememberPagerState(initialPage = 0) { tabs.size }
        val coroutineScope = rememberCoroutineScope()
        
        SingleChoiceSegmentedButtonRow(
            space = (-4).dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            tabs.forEachIndexed { index, title ->
                SegmentTab(
                    index,
                    selected = pagerState.currentPage == index,
                    onClick = {
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(index)
                        }
                    },
                    label = title,
                    count = tabs.size,
                    icon = null
                )
            }
        }
        
        HorizontalPager(
            state = pagerState,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.weight(1f)
        ) { page ->
            when (page) {
                0 -> OverviewTabContent(request)
                1 -> RequestTabContent(request)
                2 -> ResponseTabContent(request)
            }
        }
    }
}


@Composable
fun OverviewTabContent(request: NetworkRequest) {
    val clipboardManager = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Статус "плашкой" как в начале, но аккуратнее (если есть ошибка)
        if (request.error != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = colorScheme.errorContainer)) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            null,
                            tint = colorScheme.onErrorContainer
                        )
                        Gap(8)
                        Text(
                            request.error!!,
                            color = colorScheme.onErrorContainer,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
        
        item {
            SectionHeader("General Info")
            // URL блок: Label сверху, Value снизу
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    "URL",
                    style = typography.labelMedium,
                    color = colorScheme.onSurfaceVariant
                )
                SelectionContainer {
                    Text(
                        text = request.url,
                        style = typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Color.LightGray.copy(0.3f)
            )
            
            InfoRow("Method", request.method)
            InfoRow(
                "Status",
                when {
                    request.statusCode != null -> "${request.statusCode} ${getStatusText(request.statusCode!!)}"
                    request.error != null -> "Failed (${request.error})"
                    request.isPending && (currentTimeMillis() - request.requestTime > 60_000) -> "Timed out / Stalled"
                    else -> "Pending"
                }
            )
            InfoRow("Timestamp", formatFullDate(request.requestTime))
        }
        
        item {
            SectionHeader("Performance")
            // Вертикальный список атрибутов
            InfoRow("Total Duration", "${request.duration} ms")
            InfoRow("Latency (TTFB)", "${request.latency} ms")
            InfoRow("Request Size", formatBytes(request.requestSize))
            InfoRow("Response Size", formatBytes(request.responseSize))
        }
        
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { runCatching { uriHandler.openUri(request.url) } },
                    modifier = Modifier.weight(1f)
                ) { Text("Open Browser") }
                
                OutlinedButton(
                    onClick = { copyToClipboard(clipboardManager, request.url) },
                    modifier = Modifier.weight(1f)
                ) { Text("Copy URL") }
            }
        }
    }
}

@Composable
fun RequestTabContent(request: NetworkRequest) {
    val clipboardManager = LocalClipboardManager.current
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        // Query Params с декодированием
        if (request.queryParams.isNotEmpty()) {
            item {
                CleanExpandableSection(
                    title = "Query Params",
                    count = request.queryParams.size,
                    initExpanded = true,
                    onCopy = {
                        copyToClipboard(
                            clipboardManager,
                            request.queryParams.joinToString("\n") { "${it.first}: ${it.second}" })
                    }
                ) {
                    KeyValueList(request.queryParams, decodeValues = true)
                }
            }
        }
        
        item {
            CleanExpandableSection(
                title = "Headers",
                count = request.requestHeaders.size,
                onCopy = {
                    copyToClipboard(
                        clipboardManager,
                        request.requestHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" })
                }
            ) {
                KeyValueList(request.requestHeaders.toList())
            }
        }
        
        if (request.requestCookies.isNotEmpty()) {
            item {
                CleanExpandableSection(
                    title = "Cookies",
                    count = request.requestCookies.size,
                    onCopy = {
                        copyToClipboard(
                            clipboardManager,
                            request.requestCookies.entries.joinToString("\n") { "${it.key}: ${it.value}" })
                    }
                ) {
                    KeyValueList(request.requestCookies.toList())
                }
            }
        }
        
        item {
            CleanExpandableSection(
                title = "Body",
                initExpanded = true,
                onCopy = request.requestBody?.takeIf { it.isNotEmpty() }?.let { body ->
                    { copyToClipboard(clipboardManager, body) }
                }
            ) {
                BodyContent(request.requestBody, request.requestHeaders["Content-Type"], allowImage = false)
            }
        }
    }
}

@Composable
fun ResponseTabContent(request: NetworkRequest) {
    val clipboardManager = LocalClipboardManager.current
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            CleanExpandableSection(
                title = "Headers",
                count = request.responseHeaders.size,
                onCopy = {
                    copyToClipboard(
                        clipboardManager,
                        request.responseHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" })
                }
            ) {
                KeyValueList(request.responseHeaders.toList())
            }
        }
        
        if (request.requestCookies.isNotEmpty()) {
            item {
                CleanExpandableSection(
                    title = "Cookies",
                    count = request.responseCookies.size,
                    onCopy = {
                        copyToClipboard(
                            clipboardManager,
                            request.responseCookies.entries.joinToString("\n") { "${it.key}: ${it.value}" })
                    }
                ) {
                    KeyValueList(request.responseCookies.toList())
                }
            }
        }
        
        item {
            CleanExpandableSection(
                title = "Body",
                initExpanded = true,
                onCopy = if (!request.responseBody.isNullOrEmpty()) {
                    {
                        copyToClipboard(
                            clipboardManager,
                            request.responseBody!!
                        )
                    }
                } else null
            ) {
                BodyContent(request.responseBody, request.responseHeaders["Content-Type"], request.url, allowImage = true)
            }
        }
    }
}

@Composable
fun CleanExpandableSection(
    title: String,
    count: Int? = null,
    initExpanded: Boolean = false,
    onCopy: (() -> Unit)? = null, // Кнопка копирования теперь тут
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initExpanded) }
    val rotation by animateFloatAsState(targetValue = if (expanded) 180f else 0f, label = "rot")
    
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Левая часть: Текст + Счетчик
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = title,
                    style = typography.titleSmall,
                    color = colorScheme.onSurface
                )
                if (count != null) {
                    Gap(8)
                    Text(
                        text = "($count)",
                        style = typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }
            
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (expanded && onCopy != null) {
                    IconButton(onClick = onCopy, modifier = Modifier.size(24.dp)) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "Copy",
                            tint = colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Gap(12)
                }
                
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.rotate(rotation),
                    tint = colorScheme.onSurfaceVariant
                )
            }
        }
        
        AnimatedVisibility(visible = expanded) {
            Column {
                content()
                Gap(8)
            }
        }
    }
}

@Composable
fun BodyContent(body: String?, contentType: String?, url: String? = null, allowImage: Boolean = false) {
    val isImage = allowImage && (contentType?.contains("image", ignoreCase = true) == true ||
            url?.let {
                val clean = it.substringBefore("?").lowercase()
                clean.endsWith(".png") || clean.endsWith(".jpg") || clean.endsWith(".jpeg") ||
                clean.endsWith(".webp") || clean.endsWith(".svg") || clean.endsWith(".gif")
            } == true)

    if (isImage && !url.isNullOrBlank()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            AsyncImageWithFallback(
                url = url,
                enableDetailView = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
            )
            if (!body.isNullOrEmpty()) {
                Gap(8)
                Text(
                    text = body,
                    style = typography.bodySmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    if (body.isNullOrEmpty()) {
        Text(
            "No content",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = Color.Gray,
            fontSize = 12.sp
        )
        return
    }
    
    val isJson = contentType?.contains("json") == true
    val displayText = remember(body) { if (isJson) formatJson(body) else body }
    
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = colorScheme.surfaceContainerLow, // Светло-серый/адаптивный фон
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.3f))
    ) {
        SelectionContainer {
            Text(
                text = displayText,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colorScheme.onSurface
            )
        }
    }
}

@Composable
fun KeyValueList(items: List<Pair<String, String>>, decodeValues: Boolean = false) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        items.forEach { (key, value) ->
            val displayValue = if (decodeValues) {
                try {
                    value.decodeURLQueryComponent()
                } catch (e: Exception) {
                    value
                }
            } else value
            
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = key,
                    style = typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(110.dp), // Фиксированная ширина для ключа
                    color = colorScheme.primary
                )
                SelectionContainer {
                    Text(
                        text = displayValue,
                        style = typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f),
                        color = colorScheme.onSurface
                    )
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(start = 16.dp),
                thickness = 0.5.dp,
                color = Color.LightGray.copy(alpha = 0.3f)
            )
        }
    }
}

@Composable
fun SectionHeader(title: String, color: Color = colorScheme.primary) {
    Text(
        text = title,
        style = typography.labelLarge,
        color = color,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
fun InfoRow(label: String, value: String, canCopy: Boolean = false) {
    val clipboardManager = LocalClipboardManager.current
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$label: ",
            style = typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.width(120.dp)
        )
        Text(
            text = value,
            style = typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 10
        )
        if (canCopy) {
            IconButton(onClick = { copyToClipboard(clipboardManager, value) }, modifier = Modifier.size(20.dp)) {
                Icon(
                    Icons.Default.Share,
                    contentDescription = "Copy",
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

fun copyToClipboard(clipboardManager: ClipboardManager, text: String) {
    clipboardManager.setText(AnnotatedString(text))
}

fun shareCurl(shareManager: ShareManager, request: NetworkRequest) {
    val builder = StringBuilder("curl -X ${request.method} '${request.url}'")

    request.requestHeaders.forEach { (key, value) ->
        builder.append(" -H '$key: $value'")
    }

    val body = request.requestBody
    if (!body.isNullOrEmpty()) {
        builder.append(" -d '${body.replace("'", "'\\''")}'")
    }

    shareManager.share(ShareData.Text(builder.toString(), "Share cURL"))
}

fun formatJson(json: String): String {
    return try {
        val jsonElement = Json.parseToJsonElement(json)
        val json = Json { prettyPrint = true }
        json.encodeToString(JsonElement.serializer(), jsonElement)
    } catch (e: Exception) {
        json
    }
}

fun formatTime(timestamp: Long): String {
    val dt = Instant.fromEpochMilliseconds(timestamp).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}:${dt.second.toString().padStart(2, '0')}"
}

fun formatFullDate(timestamp: Long): String {
    val dt = Instant.fromEpochMilliseconds(timestamp).toLocalDateTime(TimeZone.currentSystemDefault())
    val ms = (timestamp % 1000).toString().padStart(3, '0')
    return "${dt.year}-${dt.monthNumber.toString().padStart(2, '0')}-${dt.dayOfMonth.toString().padStart(2, '0')} ${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}:${dt.second.toString().padStart(2, '0')}.$ms"
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt()
    
    if (digitGroups >= units.size) return "${bytes / 1024 / 1024} MB"
    
    val value = bytes / 1024.0.pow(digitGroups.toDouble())
    val formatted = ((value * 10).toInt() / 10.0).toString()
    return "$formatted ${units[digitGroups]}"
}

fun getStatusText(statusCode: Int): String {
    return when (statusCode) {
        // 1xx Information
        100 -> "Continue"
        101 -> "Switching Protocols"
        
        // 2xx Success
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        204 -> "No Content"
        205 -> "Reset Content"
        206 -> "Partial Content"
        
        // 3xx Redirection
        301 -> "Moved Permanently"
        302 -> "Found"
        303 -> "See Other"
        304 -> "Not Modified"
        307 -> "Temporary Redirect"
        308 -> "Permanent Redirect"
        
        // 4xx Client Error
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        406 -> "Not Acceptable"
        408 -> "Request Timeout"
        409 -> "Conflict"
        410 -> "Gone"
        415 -> "Unsupported Media Type"
        422 -> "Unprocessable Entity"
        429 -> "Too Many Requests"
        
        // 5xx Server Error
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        
        else -> when (statusCode) {
            in 200..299 -> "Success"
            in 300..399 -> "Redirect"
            in 400..499 -> "Client Error"
            in 500..599 -> "Server Error"
            else -> "Unknown"
        }
    }
}
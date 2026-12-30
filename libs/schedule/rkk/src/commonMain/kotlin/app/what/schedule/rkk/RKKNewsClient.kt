package app.what.schedule.rkk

import app.what.schedule.core.clients.NewsClient
import app.what.schedule.core.models.NewContentBlockDto
import app.what.schedule.core.models.NewDetailDto
import app.what.schedule.core.models.NewListItemDto
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

class RKKNewsClient(
    private val client: HttpClient,
    private val baseUrl: String = "https://rk-culture.ru",
    private val log: ((String) -> Unit)? = null
) : NewsClient {

    private data class CachedNewsItem(
        val id: String,
        val title: String,
        val description: String,
        val date: LocalDate,
        val bannerUrl: String?,
        val sourceUrl: String
    )

    private val itemsCache = mutableMapOf<String, CachedNewsItem>()

    private fun formatUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> ""
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$baseUrl$trimmed"
            else -> "$baseUrl/$trimmed"
        }
    }

    private fun toFullImageUrl(raw: String): String {
        val abs = formatUrl(raw)
        if (abs.isBlank()) return ""
        return abs
            .replace("/sites/default/files/styles/news_150x150/public/", "/sites/default/files/")
            .replace("/sites/default/files/styles/media_library/public/", "/sites/default/files/")
            .substringBefore("?itok=")
    }

    private suspend fun fetchTextWithRetry(url: String, attempts: Int = 3): String {
        var lastError: Throwable? = null
        for (attempt in 1..attempts) {
            try {
                return client.get(url).bodyAsText()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
                if (attempt < attempts) delay(400L * attempt)
            }
        }
        throw lastError ?: IllegalStateException("Failed to fetch $url")
    }

    override suspend fun getNews(page: Int): List<NewListItemDto> {
        return try {
            val safePage = (page - 1).coerceAtLeast(0)
            val url = if (safePage == 0) "$baseUrl/front" else "$baseUrl/front?page=$safePage"
            val html = fetchTextWithRetry(url)
            parseNewsList(html)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log?.invoke("Error fetching RKK news: ${e.message}")
            emptyList()
        }
    }

    internal fun parseNewsList(html: String): List<NewListItemDto> {
        val doc = Ksoup.parse(html)
        val rows = doc.select(".news-row")
        return rows.mapNotNull { row ->
            val linkEl = row.selectFirst("h5 a, h4 a, h3 a, a[href]") ?: return@mapNotNull null
            val title = linkEl.text().trim()
            val href = linkEl.attr("href").trim()
            if (title.isBlank() || href.isBlank()) return@mapNotNull null

            val detailUrl = formatUrl(href)
            val id = href.removePrefix("/").ifBlank { detailUrl }
            val imgSrc = row.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }
            val bannerUrl = imgSrc?.let { toFullImageUrl(it) }?.takeIf { it.isNotBlank() }

            val dateText = DATE_REGEX.find(row.text())?.value
            val date = parseDate(dateText)

            val desc = row.selectFirst("p")?.text()?.trim().orEmpty()
            itemsCache[id] = CachedNewsItem(
                id = id,
                title = title,
                description = desc,
                date = date,
                bannerUrl = bannerUrl,
                sourceUrl = detailUrl
            )

            NewListItemDto(
                id = id,
                title = title,
                description = desc,
                date = date,
                imageUrl = bannerUrl,
                sourceUrl = detailUrl
            )
        }
    }

    override suspend fun getNewDetail(id: String): NewDetailDto {
        val cached = itemsCache[id]
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val targetUrl = cached?.sourceUrl ?: formatUrl(id)

        return try {
            val html = fetchTextWithRetry(targetUrl)
            parseNewsDetail(html, id, targetUrl, cached, today)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log?.invoke("Error fetching RKK news detail ($id): ${e.message}")
            if (cached != null) {
                NewDetailDto(
                    id = cached.id,
                    title = cached.title,
                    fullText = cached.description,
                    date = cached.date,
                    bannerUrl = cached.bannerUrl,
                    images = listOfNotNull(cached.bannerUrl),
                    sourceUrl = cached.sourceUrl,
                    contentBlocks = if (cached.description.isNotBlank()) listOf(NewContentBlockDto.Text(cached.description)) else emptyList()
                )
            } else {
                NewDetailDto(
                    id = id,
                    title = "Ошибка загрузки",
                    fullText = "",
                    date = today,
                    sourceUrl = targetUrl
                )
            }
        }
    }

    private fun parseNewsDetail(
        html: String,
        id: String,
        targetUrl: String,
        cached: CachedNewsItem?,
        today: LocalDate
    ): NewDetailDto {
        val doc = Ksoup.parse(html)
        val title = doc.selectFirst("#block-rk-culture-theme-page-title h1, h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: cached?.title
            ?: "Новость"

        val article = doc.selectFirst("article [property=schema:text], article, #block-rk-culture-theme-content")
            ?: doc.body()

        val images = doc.select("article img")
            .mapNotNull { it.attr("src").trim().takeIf { src -> src.isNotBlank() }?.let(::toFullImageUrl) }
            .filter { it.isNotBlank() }
            .distinct()

        val bannerUrl = images.firstOrNull() ?: cached?.bannerUrl
        val blocks = extractContentBlocks(article, bannerUrl)
        val fullText = article.text().trim().ifBlank { cached?.description.orEmpty() }
        val date = cached?.date ?: DATE_REGEX.find(doc.selectFirst("article")?.text().orEmpty())?.value?.let(::parseDate) ?: today

        return NewDetailDto(
            id = id,
            title = title,
            fullText = fullText,
            date = date,
            bannerUrl = bannerUrl,
            images = if (images.isNotEmpty()) images else listOfNotNull(bannerUrl),
            sourceUrl = targetUrl,
            contentBlocks = blocks.ifEmpty {
                cached?.description?.takeIf { it.isNotBlank() }?.let { listOf(NewContentBlockDto.Text(it)) }.orEmpty()
            }
        )
    }

    private fun extractContentBlocks(container: Element, bannerUrl: String?): List<NewContentBlockDto> {
        val blocks = mutableListOf<NewContentBlockDto>()
        val seenImages = mutableSetOf<String>()
        if (!bannerUrl.isNullOrBlank()) seenImages.add(bannerUrl)

        val elements = container.select("p, h2, h3, h4, ul, ol, img")
        val topLevel = elements.filter { el -> el.parents().none { it in elements } }

        for (el in topLevel) {
            when (el.tagName()) {
                "img" -> {
                    val url = toFullImageUrl(el.attr("src"))
                    if (url.isNotBlank() && seenImages.add(url)) {
                        blocks.add(NewContentBlockDto.Image(url))
                    }
                }
                "h2", "h3", "h4" -> {
                    val text = el.text().trim()
                    if (text.isNotBlank()) blocks.add(NewContentBlockDto.Subtitle(text))
                }
                "ul" -> {
                    val items = el.select("li").map { it.text().trim() }.filter { it.isNotBlank() }
                    if (items.isNotEmpty()) blocks.add(NewContentBlockDto.UnsortedList(items))
                }
                "ol" -> {
                    val items = el.select("li").map { it.text().trim() }.filter { it.isNotBlank() }
                    if (items.isNotEmpty()) blocks.add(NewContentBlockDto.SortedList(items))
                }
                else -> {
                    el.select("img").forEach { img ->
                        val url = toFullImageUrl(img.attr("src"))
                        if (url.isNotBlank() && seenImages.add(url)) {
                            blocks.add(NewContentBlockDto.Image(url))
                        }
                        img.remove()
                    }
                    el.select("a").forEach { a ->
                        val href = a.attr("href").trim()
                        if (href.isNotBlank()) a.attr("href", formatUrl(href))
                    }
                    val text = el.text().trim()
                    if (text.isNotBlank()) {
                        blocks.add(NewContentBlockDto.Text(el.html().trim()))
                    }
                }
            }
        }
        return collapseConsecutiveImages(blocks)
    }

    private fun collapseConsecutiveImages(blocks: List<NewContentBlockDto>): List<NewContentBlockDto> {
        val result = mutableListOf<NewContentBlockDto>()
        val imageRun = mutableListOf<String>()
        fun flush() {
            when (imageRun.size) {
                0 -> Unit
                1 -> result.add(NewContentBlockDto.Image(imageRun.first()))
                else -> result.add(NewContentBlockDto.ImageCarousel(imageRun.toList()))
            }
            imageRun.clear()
        }
        for (block in blocks) {
            if (block is NewContentBlockDto.Image) {
                imageRun.add(block.url)
            } else {
                flush()
                result.add(block)
            }
        }
        flush()
        return result
    }

    private fun parseDate(raw: String?): LocalDate {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        if (raw.isNullOrBlank()) return today
        val m = DATE_REGEX.find(raw) ?: return today
        val day = m.groupValues[1].toIntOrNull() ?: return today
        val month = m.groupValues[2].toIntOrNull() ?: return today
        val year = m.groupValues[3].toIntOrNull() ?: return today
        return runCatching { LocalDate(year, month, day) }.getOrDefault(today)
    }

    companion object {
        private val DATE_REGEX = Regex("""(\d{2})[-.](\d{2})[-.](\d{4})""")
    }
}

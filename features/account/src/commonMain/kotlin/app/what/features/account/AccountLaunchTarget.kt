package app.what.features.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AccountDeepLink(
    val institutionId: String? = null,
    val section: String? = null,
    val itemId: String? = null,
    val secondaryId: String? = null,
    val requestId: Long = 0L
)

object AccountLaunchTarget {
    private val _pendingMain = MutableStateFlow<AccountDeepLink?>(null)
    val pendingMain = _pendingMain.asStateFlow()

    private val _pendingSection = MutableStateFlow<AccountDeepLink?>(null)
    val pendingSection = _pendingSection.asStateFlow()

    private var counter = 1L

    fun request(
        institutionId: String? = null,
        section: String? = null,
        itemId: String? = null,
        secondaryId: String? = null
    ): AccountDeepLink {
        val id = counter++
        val link = AccountDeepLink(
            institutionId = institutionId?.lowercase()?.takeIf { it.isNotBlank() },
            section = section?.lowercase()?.takeIf { it.isNotBlank() },
            itemId = itemId?.takeIf { it.isNotBlank() },
            secondaryId = secondaryId?.takeIf { it.isNotBlank() },
            requestId = id
        )
        _pendingMain.value = link
        _pendingSection.value = if (link.section != null) link else null
        return link
    }

    fun consumeMain(requestId: Long) {
        if (_pendingMain.value?.requestId == requestId) {
            _pendingMain.value = null
        }
    }

    fun consumeSection(requestId: Long) {
        if (_pendingSection.value?.requestId == requestId) {
            _pendingSection.value = null
        }
    }

    fun buildUri(
        institutionId: String,
        section: String? = null,
        itemId: String? = null,
        secondaryId: String? = null
    ): String = buildString {
        append("whatschedule://account/")
        append(institutionId.lowercase())
        if (!section.isNullOrBlank()) {
            append('/')
            append(section.lowercase())
            if (!itemId.isNullOrBlank()) {
                append('/')
                append(itemId)
                if (!secondaryId.isNullOrBlank()) {
                    append('/')
                    append(secondaryId)
                }
            }
        }
    }

    fun parseUri(uriString: String?): AccountDeepLink? {
        if (uriString.isNullOrBlank()) return null
        val normalized = uriString.trim()
        val prefix = "whatschedule://"
        if (!normalized.startsWith(prefix, ignoreCase = true)) return null
        val withoutScheme = normalized.substring(prefix.length)
        val pathPart = withoutScheme.substringBefore('?').substringBefore('#')
        val segments = pathPart.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty() || !segments[0].equals("account", ignoreCase = true)) return null

        return AccountDeepLink(
            institutionId = segments.getOrNull(1)?.lowercase()?.takeIf { it.isNotBlank() },
            section = segments.getOrNull(2)?.lowercase()?.takeIf { it.isNotBlank() },
            itemId = segments.getOrNull(3)?.takeIf { it.isNotBlank() },
            secondaryId = segments.getOrNull(4)?.takeIf { it.isNotBlank() }
        )
    }
}

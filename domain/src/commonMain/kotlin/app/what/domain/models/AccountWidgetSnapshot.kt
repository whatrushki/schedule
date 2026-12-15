package app.what.domain.models

import kotlinx.serialization.Serializable

@Serializable
data class AccountWidgetSnapshot(
    val institutionId: String,
    val institutionName: String,
    val studentName: String? = null,
    val groupName: String? = null,
    val primaryLabel: String? = null,
    val primaryValue: String? = null,
    val secondaryBadge: String? = null,
    val primaryDeepLink: String? = null,
    val items: List<AccountWidgetItem> = emptyList(),
    val updatedAtMillis: Long = 0L
)

@Serializable
data class AccountWidgetItem(
    val title: String,
    val subtitle: String? = null,
    val value: String? = null,
    val deepLink: String? = null
)

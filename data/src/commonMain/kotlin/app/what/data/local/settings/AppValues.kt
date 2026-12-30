package app.what.schedule.data.local.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import app.what.foundation.data.settings.KeyValueStorage
import app.what.foundation.data.settings.Named
import app.what.foundation.data.settings.PreferenceEncryptor
import app.what.foundation.data.settings.PreferenceStorage
import app.what.foundation.utils.currentLocalDate
import app.what.domain.models.AccountWidgetSnapshot
import app.what.domain.models.ScheduleSearch
import app.what.foundation.utils.currentTimeMillis
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Сезонное новогоднее оформление активно с 1 декабря по 10 января включительно.
 */
fun isHolidaySeason(date: LocalDate = currentLocalDate()): Boolean =
    date.monthNumber == 12 || (date.monthNumber == 1 && date.dayOfMonth <= 10)

@Serializable
enum class ThemeType(override val displayName: String) : Named {
    Light("Светлая"),
    Dark("Тёмная"),
    System("Системная")
}

@Serializable
enum class ThemeStyle(override val displayName: String) : Named {
    Default("По умолчанию"),
    Material("Material"),
    CustomColor("Свой цвет"),
    Monochrome("Чёрно-белая")
}

@Serializable
enum class NotificationPeriod(val hours: Int, override val displayName: String) : Named {
    H1(1, "1 час"),
    H2(2, "2 часа"),
    H3(3, "3 часа"),
    H4(4, "4 часа"),
    H6(6, "6 часов"),
    H12(12, "12 часов")
}

@Serializable
enum class SupportAdsLevel(override val displayName: String, val description: String) : Named {
    OFF("Выключена", "Реклама полностью отключена"),
    NORMAL("Обычная", "Стандартная поддержка автора"),
    MAX("Максимальная", "Максимальная помощь проекту")
}

@Serializable
enum class SubgroupPreference(val value: Int?, override val displayName: String) : Named {
    All(null, "Все"),
    First(1, "1 подгруппа"),
    Second(2, "2 подгруппа")
}


@Composable
fun ProvideGLobalAppValues(appValues: AppValues, content: @Composable () -> Unit) =
    CompositionLocalProvider(
        LocalAppValues provides appValues,
        content = content
    )


private val LocalAppValues = staticCompositionLocalOf<AppValues> {
    error("AppValues не предоставлен")
}

@Composable
fun rememberAppValues() = LocalAppValues.current

class AppValues(
    storage: KeyValueStorage,
    encryptor: PreferenceEncryptor? = null
) : PreferenceStorage(storage, encryptor) {
    val userId = createValue(
        "user_id", null, String.serializer(),
        "Идентификатор пользоваетля", "Уникальный ID установки"
    )
    
    val isFirstLaunch = createValue(
        "is_first_launch", true, Boolean.serializer(),
        "Первый запуск", "Отслеживание первого запуска приложения"
    )
    
    val lastSearch = createValue(
        "last_search", null, ScheduleSearch.serializer(),
        "Последний поиск", "Сохраненные параметры последнего поиска расписания"
    )
    
    val institution = createValue(
        "institution", null, String.serializer(),
        "Учебное заведение", "Выбранное учебное заведение для отображения расписания"
    )
    
    val themeType = createValue(
        "theme_type", ThemeType.Light, ThemeType.serializer(),
        "Тип темы", "Режим темы: светлая, темная или системная"
    )
    
    val themeStyle = createValue(
        "theme_style", ThemeStyle.Default, ThemeStyle.serializer(),
        "Стиль темы", "Визуальный стиль интерфейса"
    )
    
    val themeColor = createValue(
        "theme_color", Color(0xFF1F2137).value, ULong.serializer(),
        "Цвет темы", "Основной цвет оформления приложения"
    )
    
    val useAnimation = createValue(
        "use_animation", true, Boolean.serializer(),
        "Анимации", "Включение анимаций интерфейса"
    )
    
    val isAnalyticsEnabled = createValue(
        "is_analytics_enabled", true, Boolean.serializer(),
        "Анализ пользования", "Разрешите собирать анонимную статистику пользования"
    )

    val showCancelledLessons = createValue(
        "show_cancelled_lessons", true, Boolean.serializer(),
        "Отображать отмененные", "Показывать отмененные занятия в расписании"
    )

    val enableReplacementNotifications = createValue(
        "enable_replacement_notifications", false, Boolean.serializer(),
        "Уведомления о заменах", "Проверять изменения в расписании в фоне"
    )

    val notifyFavoritesReplacements = createValue(
        "notify_favorites_replacements", false, Boolean.serializer(),
        "Отслеживать избранное", "Проверять замены для групп и преподавателей из избранного"
    )

    val replacementNotificationsPeriod = createValue(
        "replacement_notifications_period", NotificationPeriod.H3, NotificationPeriod.serializer(),
        "Интервал проверки", "Периодичность проверки расписания"
    )

    val defaultSubgroup = createValue(
        "default_subgroup", SubgroupPreference.All, SubgroupPreference.serializer(),
        "Подгруппа по умолчанию", "Автоматический выбор вашей подгруппы в расписании"
    )

    val showNextDayInEvening = createValue(
        "show_next_day_in_evening", true, Boolean.serializer(),
        "Расписание на завтра вечером", "После 18:00 открывать следующий учебный день"
    )

    val showBreaks = createValue(
        "show_breaks", false, Boolean.serializer(),
        "Показывать перерывы", "Отображать время перемен между занятиями"
    )

    val enableProfileTab = createValue(
        "enable_profile_tab", true, Boolean.serializer(),
        "Вкладка профиля", "Отображать вкладку профиля в панели навигации"
    )

    val holidayDecoration = createValue(
        "holiday_decoration", true, Boolean.serializer(),
        "Тематическое оформление", "Сезонные и праздничные эффекты в приложении"
    )

    val enableUniversityNotifications = createValue(
        "enable_university_notifications", false, Boolean.serializer(),
        "Уведомления из ЛК", "Периодически проверять сообщения и уведомления в личном кабинете"
    )

    val enableFirstLessonNotification = createValue(
        "enable_first_lesson_notification", false, Boolean.serializer(),
        "Первая пара", "Уведомление о месте проведения первой пары за 40 минут до начала"
    )

    val lastNotifiedUniversityNotificationId = createValue(
        "last_notified_univ_notif_id", "", String.serializer()
    )

    val lastNotifiedReplacementsHash = createValue(
        "last_notified_replacements_hash", "", String.serializer()
    )
    
    val supportAdsLevel = createValue(
        "support_ads_level", SupportAdsLevel.NORMAL, SupportAdsLevel.serializer(),
        "Поддержка автора", "Уровень показа рекламы для поддержки проекта"
    )

    val thePolicy = createValue(
        "the_policy", null, String.serializer(),
        "Политика конфиденциальности", "Ознакомлены с политикой и условиями пользования"
    )
    
    val devSettingsUnlocked = createValue(
        "dev_settings_unlocked", false, Boolean.serializer(),
        "Настройки разработчика", "Доступ к настройкам разработчика"
    )
    
    val devPanelEnabled = createValue(
        "dev_panel_enabled", false, Boolean.serializer(),
        "Дебаг панель", "Панель для отслеживания действий в приложении"
    )
    
    val debugMode = createValue(
        "debug_mode", false, Boolean.serializer(),
        "Режим отладки", "Включение дополнительной информации для разработки"
    )

    val devSeasonalThemeOverride = createValue(
        "dev_seasonal_theme_override", "", String.serializer(),
        "Тематическое оформление", "Принудительный выбор сезонной сцены"
    )
    
    // DGTU ---------------
    val dgtuToken = createValue(
        "dgtu_token",
        null,
        String.serializer(),
        isEncrypted = true,
    )
    
    val dgtuStudentId = createValue(
        "dgtu_userId",
        null,
        Int.serializer(),
        isEncrypted = true,
    )

    val dgtuLastKnownUnreadMailIds = createValue(
        "dgtu_last_known_unread_mail_ids",
        "",
        String.serializer(),
    )

    // RKSI ---------------
    val rksiCookies = createValue(
        "rksi_cookies",
        null,
        String.serializer(),
        isEncrypted = true,
    )

    val rksiLogin = createValue(
        "rksi_login",
        null,
        String.serializer(),
        isEncrypted = true,
    )

    val rksiPassword = createValue(
        "rksi_password",
        null,
        String.serializer(),
        isEncrypted = true,
    )

    val rksiLastKnownEnquiries = createValue(
        "rksi_last_known_enquiries",
        "",
        String.serializer(),
    )

    val rksiLastKnownReAttestations = createValue(
        "rksi_last_known_re_attestations",
        "",
        String.serializer(),
    )

    // SFEDU Grade (per-institution isolation) ---------------
    class SfeduAccountPrefs(
        val gradeToken: PreferenceStorage.Value<String>,
        val studentName: PreferenceStorage.Value<String>,
        val studentGroup: PreferenceStorage.Value<String>,
        val studentDirection: PreferenceStorage.Value<String>,
        val studentEmail: PreferenceStorage.Value<String>,
        val lastKnownGrades: PreferenceStorage.Value<String>
    )

    private val sfeduAccountPrefsCache = mutableMapOf<String, SfeduAccountPrefs>()

    fun sfeduAccountPrefs(institutionId: String): SfeduAccountPrefs {
        val normalized = institutionId.lowercase().ifBlank { "sfedu" }
        val prefix = if (normalized == "sfedu") "sfedu" else normalized
        return sfeduAccountPrefsCache.getOrPut(prefix) {
            SfeduAccountPrefs(
                gradeToken = createValue(
                    "${prefix}_grade_token",
                    null,
                    String.serializer(),
                    isEncrypted = true,
                ),
                studentName = createValue(
                    "${prefix}_student_name",
                    null,
                    String.serializer(),
                ),
                studentGroup = createValue(
                    "${prefix}_student_group",
                    null,
                    String.serializer(),
                ),
                studentDirection = createValue(
                    "${prefix}_student_direction",
                    null,
                    String.serializer(),
                ),
                studentEmail = createValue(
                    "${prefix}_student_email",
                    null,
                    String.serializer(),
                ),
                lastKnownGrades = createValue(
                    "${prefix}_last_known_grades",
                    "",
                    String.serializer(),
                )
            )
        }
    }

    val sfeduGradeToken get() = sfeduAccountPrefs("sfedu").gradeToken
    val sfeduStudentName get() = sfeduAccountPrefs("sfedu").studentName
    val sfeduStudentGroup get() = sfeduAccountPrefs("sfedu").studentGroup
    val sfeduStudentDirection get() = sfeduAccountPrefs("sfedu").studentDirection
    val sfeduStudentEmail get() = sfeduAccountPrefs("sfedu").studentEmail
    val sfeduLastKnownGrades get() = sfeduAccountPrefs("sfedu").lastKnownGrades

    val lastSeenVersion = createValue(
        "last_seen_version",
        "",
        String.serializer(),
        "Последняя просмотренная версия", "Используется для показа списка изменений после обновления"
    )

    val cachedReleaseNotes = createValue(
        "cached_release_notes",
        "",
        String.serializer(),
        "Кэш списка изменений", "Содержимое последнего release-notes.json"
    )

    val accountWidgetSnapshots = createValue(
        "account_widget_snapshots",
        emptyMap(),
        MapSerializer(String.serializer(), AccountWidgetSnapshot.serializer()),
        "Кэш виджета ЛК",
        "Снимки данных личных кабинетов для виджетов"
    )

    fun getAccountWidgetSnapshot(institutionId: String): AccountWidgetSnapshot? =
        accountWidgetSnapshots.get()?.get(institutionId.lowercase())

    fun saveAccountWidgetSnapshot(snapshot: AccountWidgetSnapshot) {
        val key = snapshot.institutionId.lowercase()
        val current = accountWidgetSnapshots.get()?.toMutableMap() ?: mutableMapOf()
        val existingNormalized = current[key]?.copy(updatedAtMillis = 0L)
        val incomingNormalized = snapshot.copy(updatedAtMillis = 0L)
        if (existingNormalized == incomingNormalized) return
        current[key] = snapshot.copy(updatedAtMillis = currentTimeMillis())
        accountWidgetSnapshots.set(current)
    }

    fun clearAccountWidgetSnapshot(institutionId: String) {
        val current = accountWidgetSnapshots.get()?.toMutableMap() ?: return
        if (current.remove(institutionId.lowercase()) != null) {
            accountWidgetSnapshots.set(current)
        }
    }
}



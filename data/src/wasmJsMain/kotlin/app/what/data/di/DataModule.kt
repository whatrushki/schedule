package app.what.data.di

import app.what.data.adapters.AdaptedScheduleService
import app.what.data.feedback.WebFeedbackSharer
import app.what.data.libs.GoogleDriveParser
import app.what.data.managers.CacheStorageManager
import app.what.data.managers.CacheStorageManagerImpl
import app.what.data.managers.NoOpPlatformFileStorageCleaner
import app.what.data.managers.PlatformFileStorageCleaner
import app.what.data.network.traffic.DefaultNetworkTypeProvider
import app.what.data.network.traffic.NetworkTrafficManager
import app.what.data.network.traffic.NetworkTrafficManagerImpl
import app.what.data.network.traffic.NetworkTypeProvider
import app.what.data.network.traffic.TrafficTrackerPlugin
import app.what.data.remote.CloudScheduleClient
import app.what.data.repositories.NewsRepositoryImpl
import app.what.data.repositories.ScheduleRepositoryImpl
import app.what.domain.constants.AppConstants
import app.what.domain.models.MetaInfo
import app.what.domain.repositories.NewsRepository
import app.what.domain.repositories.ScheduleRepository
import app.what.domain.services.AppCloser
import app.what.domain.services.FeedbackSharer
import app.what.domain.services.NoOpFeedbackSharer
import app.what.domain.services.NetworkConnectivity
import app.what.foundation.data.settings.KeyValueStorage
import app.what.foundation.data.settings.PreferenceStorage
import app.what.foundation.data.settings.WasmKeyValueStorage
import app.what.foundation.network.monitor.NetworkMonitorPlugin
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.services.auto_update.AppUpdateManager
import app.what.foundation.services.auto_update.GitHubUpdateService
import app.what.foundation.services.auto_update.UpdateConfig
import app.what.foundation.services.auto_update.WebUpdateManager
import app.what.foundation.utils.AppUtils
import app.what.foundation.utils.LogCat
import app.what.foundation.utils.LogScope
import app.what.foundation.utils.buildTag
import app.what.schedule.core.cache.FileCache
import app.what.schedule.core.cache.InMemoryFileCache
import app.what.schedule.data.local.database.AppDatabaseSource
import app.what.schedule.data.local.database.InMemoryAppDatabaseSource
import app.what.schedule.data.local.settings.AppValues
import app.what.schedule.data.remote.api.Institution
import app.what.schedule.data.remote.api.InstitutionManager
import app.what.schedule.data.remote.api.ScheduleService
import app.what.schedule.data.remote.api.insts
import app.what.schedule.dgtu.DGTUAccountClient
import app.what.schedule.rksi.RKSIAccountClient
import app.what.schedule.sfedu.grade.SfeduGradeClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.http.Url
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

class WebInstitutionFactory(
    private val base: Institution.Factory,
    private val httpClient: HttpClient
) : Institution.Factory {
    override val metadata: MetaInfo get() = base.metadata

    override fun create(): Institution {
        val baseInst = base.create()
        // GitHub Pages serves only the Wasm app artifact (actions/deploy-pages@v4), while synced
        // schedule JSON files live in the gh-pages branch (raw.githubusercontent.com + jsDelivr).
        val cloudClient = CloudScheduleClient(
            institutionId = metadata.id,
            httpClient = httpClient,
            customBaseUrls = emptyList()
        )
        val liveClient = (baseInst.scheduleService as? AdaptedScheduleService)?.client
        return object : Institution by baseInst {
            override val scheduleService: ScheduleService = if (liveClient != null) {
                AdaptedScheduleService(
                    client = liveClient,
                    cloudClient = cloudClient
                )
            } else {
                AdaptedScheduleService(
                    client = cloudClient,
                    cloudClient = cloudClient
                )
            }
        }
    }
}

val dataModule = module {
    single<CoroutineScope> {
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Auditor.warn(
                buildTag(LogScope.CORE, LogCat.NET),
                "[WebScope] Uncaught coroutine error: ${throwable::class.simpleName}: ${throwable.message}"
            )
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    }

    single<KeyValueStorage> { WasmKeyValueStorage() }
    single { AppValues(get<KeyValueStorage>()) } bind PreferenceStorage::class
    single<NetworkTypeProvider> {
        DefaultNetworkTypeProvider()
    }
    single<NetworkTrafficManager> {
        NetworkTrafficManagerImpl(get(), get())
    }

    singleOf(::GoogleDriveParser)
    single<FileCache> { InMemoryFileCache() }
    single { DGTUAccountClient(get()) }
    single { RKSIAccountClient(get()) }
    single { SfeduGradeClient(get()) }
    
    single {
        val httpClient: HttpClient = get()
        val webFactories = insts.map { WebInstitutionFactory(it, httpClient) }
        InstitutionManager(get(), get(), webFactories)
    }
    
    singleOf(::AppUtils)
    single<AppCloser> { AppCloser { } }

    single<AppUpdateManager> {
        WebUpdateManager(
            gitHubService = GitHubUpdateService(get()),
            config = UpdateConfig(
                githubOwner = "whatrushki",
                githubRepo = "schedule",
                currentVersion = AppConstants.VERSION_NAME
            ),
            onReload = {
                window.location.reload()
            },
            scope = get()
        )
    }

    single<AppDatabaseSource> { InMemoryAppDatabaseSource() }

    single<NetworkConnectivity> {
        object : NetworkConnectivity {
            override fun isConnected(): Boolean {
                return try {
                    window.navigator.onLine
                } catch (_: Throwable) {
                    true
                }
            }
        }
    }

    single<ScheduleRepository> {
        ScheduleRepositoryImpl(get(), get(), get(), getOrNull())
    }

    single<NewsRepository> {
        NewsRepositoryImpl(get(), getOrNull())
    }

    single {
        HttpClient {
            install(Logging) {
                logger = object : Logger {
                    override fun log(message: String) {
                        Auditor.debug(buildTag(LogScope.NETWORK, LogCat.NET), message)
                    }
                }
            }

            install(NetworkMonitorPlugin)

            val trafficManager = get<NetworkTrafficManager>()
            val networkTypeProvider = get<NetworkTypeProvider>()
            install(TrafficTrackerPlugin) {
                this.trafficManager = trafficManager
                this.networkTypeProvider = networkTypeProvider
            }

            install(ContentNegotiation) {
                json(Json {
                    classDiscriminator = "type"
                    ignoreUnknownKeys = true
                    prettyPrint = false
                    isLenient = true
                    explicitNulls = false
                    coerceInputValues = true
                })
            }

            install(HttpTimeout) {
                this@HttpClient.expectSuccess = false
                requestTimeoutMillis = 15 * 1000
                connectTimeoutMillis = 10 * 1000
                socketTimeoutMillis = 15 * 1000
            }
        }.apply {
            requestPipeline.intercept(HttpRequestPipeline.State) {
                val cookie = context.headers["Cookie"]
                if (cookie != null) {
                    context.headers.remove("Cookie")
                    if (!context.headers.contains("X-Cookie")) {
                        context.headers.append("X-Cookie", cookie)
                    }
                }

                val currentUrl = context.url.buildString()
                if (currentUrl.contains("raw.githubusercontent.com", ignoreCase = true)) {
                    // Strip headers that force a CORS OPTIONS preflight (GitHub raw replies 403).
                    context.headers.remove("If-None-Match")
                    context.headers.remove("If-Modified-Since")
                    context.headers.remove("Cache-Control")
                    context.headers.remove("Pragma")
                }
                if (shouldBypassProxy(currentUrl)) {
                    return@intercept
                }

                if (currentUrl.startsWith("http://") || currentUrl.startsWith("https://")) {
                    if (!currentUrl.startsWith("https://schedule.whatrushki-tech.workers.dev")) {
                        context.url.takeFrom("https://schedule.whatrushki-tech.workers.dev/")
                        context.url.parameters.clear()
                        context.url.parameters.append("url", currentUrl)
                    }
                }
            }
        }
    }

    single<PlatformFileStorageCleaner> { NoOpPlatformFileStorageCleaner() }
    single<FeedbackSharer> { WebFeedbackSharer(httpClient = get()) }
    single<CacheStorageManager> {
        CacheStorageManagerImpl(
            scheduleRepository = get(),
            appValues = get(),
            platformCleaner = get(),
            storage = getOrNull<KeyValueStorage>()
        )
    }
}

private fun shouldBypassProxy(url: String): Boolean {
    val host = try {
        Url(url).host.lowercase()
    } catch (_: Throwable) {
        return false
    }
    val originHost = try {
        window.location.hostname.lowercase()
    } catch (_: Throwable) {
        ""
    }
    return (originHost.isNotEmpty() && host == originHost) ||
            host.endsWith("github.com") ||
            host.endsWith("githubusercontent.com") ||
            host.endsWith("jsdelivr.net") ||
            host.endsWith("github.io") ||
            host.endsWith("workers.dev") ||
            host == "localhost" ||
            host == "127.0.0.1"
}

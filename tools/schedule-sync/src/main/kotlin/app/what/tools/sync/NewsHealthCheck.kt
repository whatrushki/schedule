package app.what.tools.sync

import app.what.schedule.core.clients.NewsClient
import app.what.schedule.dgtu.DGTUAccountClient
import app.what.schedule.dgtu.DGTUNewsClient
import app.what.schedule.iubip.IUBIPNewsClient
import app.what.schedule.rgups.RGUPSNewsClient
import app.what.schedule.rgups_tuapse.RGUPSTuapseNewsClient
import app.what.schedule.rinh.RINHNewsClient
import app.what.schedule.rkk.RKKNewsClient
import app.what.schedule.rksi.RKSINewsClient
import app.what.schedule.sfedu.SFEDUNewsClient
import app.what.schedule.tvgu.TvGUNewsClient
import io.ktor.client.HttpClient

suspend fun checkNewsHealth(
    client: HttpClient,
    target: String,
    failOnError: Boolean
) {
    val clients: Map<String, NewsClient> = mapOf(
        "rksi" to RKSINewsClient(client),
        "dgtu" to DGTUNewsClient(client),
        "iubip" to IUBIPNewsClient(client),
        "rinh" to RINHNewsClient(client),
        "rkk" to RKKNewsClient(client),
        "sfedu" to SFEDUNewsClient(client),
        "sfedu_ifispn" to SFEDUNewsClient(client),
        "rgups" to RGUPSNewsClient(client),
        "rgups_tuapse" to RGUPSTuapseNewsClient(client),
        "tvgu" to TvGUNewsClient(client)
    )

    val targets = when (target.lowercase()) {
        "all" -> clients.keys.toList()
        "others" -> clients.keys.filter { it != "rksi" }
        else -> listOf(target.lowercase())
    }

    val failures = mutableListOf<String>()

    for (id in targets) {
        val newsClient = clients[id]
        if (newsClient == null) {
            println("  [$id] No NewsClient configured, skipping")
            continue
        }

        println("\n--- Checking News ($id) ---")
        runCatching {
            val list = newsClient.getNews(1)
            require(list.isNotEmpty()) { "getNews(1) returned 0 items" }
            val first = list.first()
            println("  [$id] Loaded ${list.size} news items; first='${first.title.take(60)}', img=${first.imageUrl}")

            val detail = newsClient.getNewDetail(first.id)
            require(detail.title.isNotBlank()) { "getNewDetail(${first.id}) returned blank title" }
            println("  [$id] Loaded detail: title='${detail.title.take(60)}', blocks=${detail.contentBlocks.size}, images=${detail.images.size}")

            if (id == "dgtu") {
                val accountClient = DGTUAccountClient(client)
                val events = accountClient.getEvents("").data
                require(events.isNotEmpty()) { "DGTU EventListForCalendar returned 0 events" }
                val firstEvent = events.first()
                val detailEvent = accountClient.getDetailEvent("", firstEvent.eventId.toString()).data
                require(detailEvent.eventId > 0) { "DGTU Event detail returned invalid eventId" }
                println("  [dgtu] Events OK: count=${events.size}, first='${firstEvent.name.take(50)}'")
            }
        }.onFailure { err ->
            val msg = "[$id] News/Events check failed: ${err.message}"
            println("  $msg")
            failures.add(msg)
        }
    }

    if (failures.isNotEmpty() && failOnError) {
        error(failures.joinToString("; "))
    }
}

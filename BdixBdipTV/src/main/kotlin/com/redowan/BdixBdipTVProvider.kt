package com.redowan

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LiveSearchResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addSeasonNames
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class LiveChannelData(
    val poster: String,
    val name: String,
    val stream: String
)

open class BdixBdipTVProvider : MainAPI() {
    override var mainUrl = "http://tv.bdiptv.net"
    override var name = "(BDIX) BD IP TV"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Live, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "lsports" to "Live Sports",
        "sports" to "Sports",
        "news" to "News",
        "bangla" to "Bangla",
        "hindi" to "Hindi",
        "movies" to "Movies",
        "documentary" to "Documentary",
        "kids" to "Kids",
        "music" to "Music"
    )

    private val listingLock = Mutex()
    private var listings: Map<String, List<LiveChannelData>>? = null
    private val categoryLocks = mainPage.associate { it.data to Mutex() }
    private val checked = ConcurrentHashMap<String, List<LiveChannelData>>()

    private val probeDispatcher = Dispatchers.IO.limitedParallelism(32)
    private val client = OkHttpClient.Builder()
        .connectTimeout(250, TimeUnit.MILLISECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()
    private val embedRegex = Regex("""<iframe\b[^>]*\bsrc=["']([^"']+/embed\.html[^"']*)["']""", RegexOption.IGNORE_CASE)
    private val verified = ConcurrentHashMap<String, Pair<Long, String>>()

    private fun request(url: String) = Request.Builder().url(url).header("Referer", "$mainUrl/").build()

    // play.php rotates hosts. Keep the exact signed URL that passed the playlist check.
    private fun workingPlaylist(stream: String, budgetMs: Long): String? {
        verified[stream]?.let { (time, url) ->
            if (System.currentTimeMillis() - time < 5 * 60_000L) return url
        }
        val player = request("$mainUrl/play.php?stream=$stream")
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        fun fetch(request: Request) = client.newCall(request).apply {
            timeout().deadlineNanoTime(deadline)
        }.execute()

        repeat(2) {
            if (System.nanoTime() >= deadline) return null
            try {
                val src = fetch(player).use { response ->
                    if (!response.isSuccessful) return null
                    embedRegex.find(response.body.string())?.groupValues?.get(1) ?: return null
                }
                val url = src.replace("/embed.html", "/index.fmp4.m3u8").replace("&amp;", "&")
                val playlist = player.url.resolve(url)?.toString() ?: return null
                fetch(request(playlist)).use { response ->
                    if (response.isSuccessful && response.body.source().readUtf8(7) == "#EXTM3U") {
                        verified[stream] = System.currentTimeMillis() to playlist
                        return playlist
                    }
                }
            } catch (_: IOException) {
                // A fresh player request can give us another host.
            }
        }
        return null
    }

    private suspend fun channelListings() = listingLock.withLock {
        listings ?: run {
            val doc = app.get(mainUrl).document
            val groups = mainPage.associate { category ->
                category.data to doc.select("div.item.${category.data} a[onclick]")
                    .mapNotNull(::parseChannel).distinctBy { it.stream }
            }
            if (groups.values.any { it.isNotEmpty() }) listings = groups
            groups
        }
    }

    // Concurrent homepage and player requests share one scan per category, including offline rows.
    private suspend fun workingChannels(category: String): List<LiveChannelData> {
        val lock = categoryLocks[category] ?: return emptyList()
        val channels = lock.withLock {
            checked[category] ?: coroutineScope {
                val candidates = channelListings()[category].orEmpty()
                if (candidates.isEmpty()) return@coroutineScope emptyList()
                candidates.map { channel ->
                    async(probeDispatcher) {
                        channel.takeIf { workingPlaylist(it.stream, budgetMs = 1150) != null }
                    }
                }.awaitAll().filterNotNull().also { checked[category] = it }
            }
        }
        return channels.filter { verified.containsKey(it.stream) }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val homeList = HomePageList(
            name = request.name,
            list = workingChannels(request.data).map(::getResult),
            isHorizontalImages = false
        )
        return newHomePageResponse(homeList, hasNext = false)
    }

    private val hrefRegex = Regex("""play\.php\?stream=([^']+)""")
    private fun parseChannel(anchor: Element): LiveChannelData? {
        val stream = hrefRegex.find(anchor.attr("onclick"))?.groupValues?.get(1) ?: return null
        val poster = anchor.selectFirst("img[src]")?.attr("src") ?: return null
        return LiveChannelData(fixUrl(poster), stream.replace('-', ' ').replace('_', ' '), stream)
    }

    private fun getResult(channel: LiveChannelData): LiveSearchResponse {
        return newLiveSearchResponse(channel.name, channel.toJson(), TvType.Live, false) {
            posterUrl = channel.poster
        }
    }

    private suspend fun allChannels(): List<Pair<String, LiveChannelData>> = coroutineScope {
        mainPage.map { category ->
            async { workingChannels(category.data).map { category.name to it } }
        }.awaitAll().flatten().distinctBy { it.second.stream }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return allChannels()
            .map { it.second }
            .filter { it.name.contains(query, ignoreCase = true) }
            .map(::getResult)
    }

    override suspend fun load(url: String): LoadResponse? {
        val channelData = try {
            AppUtils.parseJson<LiveChannelData>(url)
        } catch (_: Exception) {
            val parts = url.split(" ; ")
            LiveChannelData(
                poster = parts.getOrNull(0) ?: "",
                name = parts.getOrElse(1) { name },
                stream = parts.getOrNull(2) ?: ""
            )
        }

        if (channelData.stream.isBlank()) return null
        val channels = allChannels()
        val start = channels.indexOfFirst { it.second.stream == channelData.stream }
        if (start < 0) return null
        val ordered = channels.drop(start) + channels.take(start)
        // groupBy preserves the selected category and channel as the first season and episode.
        val seasons = ordered.groupBy({ it.first }, { it.second })
        val episodes = seasons.values.flatMapIndexed { seasonIndex, members ->
            members.mapIndexed { index, channel ->
                newEpisode(channel.stream, {
                    name = channel.name
                    season = seasonIndex + 1
                    episode = index + 1
                }, false)
            }
        }
        return newTvSeriesLoadResponse(channelData.name.ifBlank { name }, url, TvType.TvSeries, episodes) {
            addSeasonNames(seasons.keys.toList())
            this.posterUrl = channelData.poster
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (data.isBlank()) return false
        val playlist = if (data.startsWith("http://") || data.startsWith("https://")) {
            data // Previously saved direct playlist.
        } else {
            withContext(Dispatchers.IO) { workingPlaylist(data, budgetMs = 3000) } ?: run {
                verified.remove(data)
                return false
            }
        }
        callback.invoke(
            newExtractorLink(
                source = this.name,
                name = this.name,
                url = playlist,
                type = ExtractorLinkType.M3U8
            ) { referer = "$mainUrl/" }
        )
        return true
    }
}

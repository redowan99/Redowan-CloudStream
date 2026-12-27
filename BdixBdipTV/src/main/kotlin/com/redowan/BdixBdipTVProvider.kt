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
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    override val supportedTypes = setOf(TvType.Live)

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

    private val rowCache = ConcurrentHashMap<String, Pair<Long, HomePageList>>()
    private val cacheTtlMs: Long = 30 * 60 * 1000L // 30 minutes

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

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse = coroutineScope {
        val now = System.currentTimeMillis()
        val cached = rowCache[request.data]
        if (cached != null && (now - cached.first) < cacheTtlMs) {
            return@coroutineScope newHomePageResponse(cached.second, hasNext = false)
        }

        val doc = app.get(mainUrl, cacheTime = 30).document
        val channels = doc.select("div.item.${request.data} a[onclick]").mapNotNull(::parseChannel)
        val workingItems = channels.distinctBy { it.stream }.map { channel ->
            async(probeDispatcher) {
                if (workingPlaylist(channel.stream, budgetMs = 1150) != null) getResult(channel) else null
            }
        }.awaitAll().filterNotNull()

        val homeList = HomePageList(
            name = request.name,
            list = workingItems,
            isHorizontalImages = false
        )
        if (workingItems.isNotEmpty()) rowCache[request.data] = Pair(now, homeList)

        newHomePageResponse(homeList, hasNext = false)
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

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get(mainUrl, cacheTime = 60).document
        return doc.select("div.item a[onclick]").mapNotNull(::parseChannel)
            .filter { it.name.contains(query, ignoreCase = true) }
            .distinctBy { it.stream }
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
        val m3uLink = withContext(Dispatchers.IO) {
            workingPlaylist(channelData.stream, budgetMs = 3000)
        } ?: return null

        return newLiveStreamLoadResponse(
            name = channelData.name.ifBlank { name },
            url = url,
            dataUrl = m3uLink
        ) {
            this.posterUrl = channelData.poster
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        callback.invoke(
            newExtractorLink(
                source = this.name,
                name = this.name,
                url = data,
                type = ExtractorLinkType.M3U8
            ) { referer = "$mainUrl/" }
        )
        return true
    }
}

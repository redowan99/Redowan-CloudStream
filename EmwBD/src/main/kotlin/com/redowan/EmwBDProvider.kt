package com.redowan

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDubStatus
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class EmwBDProvider : MainAPI() {
    override var mainUrl = "https://www.emwbd.site"
    override var name = "EmwBD"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false

    override val mainPage = mainPageOf(
        "" to "Latest Movies",
        "54" to "Bangla Movies",
        "2" to "Bangla Dubbed",
        "51" to "Natok & TeleFilm",
        "807" to "Kolkata Movies",
        "47" to "Hollywood Movies",
        "55" to "Animation + Anime",
        "42" to "Bollywood Movies",
        "37" to "Hindi Dubbed",
        "758" to "South Movies",
        "90" to "C-J-K Drama",
        "60" to "Marvel + DC",
        "46" to "Web Series",
        "929" to "TV Shows",
        "82" to "Indonesian",
        "72" to "18+ Adult"
    )

    private val categorySlugs = mapOf(
        "" to "/",
        "54" to "/category/bangla-movie/",
        "2" to "/category/bangla-dubbed/",
        "51" to "/category/bangla-series/",
        "807" to "/category/kolkata-movie/",
        "47" to "/category/hollywood/",
        "55" to "/category/animation/",
        "42" to "/category/bollywood/",
        "37" to "/category/hindi-dubbed/",
        "758" to "/category/south-movie/",
        "90" to "/category/china-korean-japan/",
        "60" to "/category/marvel-movie-series/",
        "46" to "/category/web-series/",
        "929" to "/category/tv-shows/",
        "82" to "/category/indonesian/",
        "72" to "/category/18-adult-%f0%9f%94%9e/"
    )

    private val cacheLock = Any()
    @Volatile
    private var cachedHomePosts: List<WpPost> = emptyList()
    @Volatile
    private var cachedHomeAtMs: Long = 0L
    private var inFlightHomeFetch: CompletableDeferred<List<WpPost>>? = null
    private val cachedCategoryPages = ConcurrentHashMap<Int, Pair<Long, List<SearchResponse>>>()
    private val cacheTtlMs = 120_000L
    private val wpFields = "_fields=link,title.rendered,categories,meta.fifu_image_url,class_list"

    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.AsianDrama,
        TvType.AnimeMovie,
        TvType.NSFW
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    )

    private val mediaDataRegex = """const\s+mediaData\s*=\s*(\[[\s\S]*?\]);""".toRegex()
    private val episodeNumRegex = """(?i)\b(?:Episode|Epi|Ep)[-\s_.]*0?(\d{1,4})\b""".toRegex()
    private val seasonNumRegex = """(?i)\bS(?:eason)?[-\s]*0?(\d{1,2})\b""".toRegex()
    private val imdbRegex = """([0-9]+(?:\.[0-9]+)?)\s*/\s*10""".toRegex()
    private val redirectRegex = "location.href='(.*)'".toRegex()
    private val parenthesesYear = "(?<=\\()\\d{4}(?=\\))".toRegex()
    private val withoutParenthesesYear = "(19|20)\\d{2}(?!\\w)".toRegex()

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val catId = request.data.toIntOrNull()
        val wpResults = runCatching {
            if (page <= 1) {
                getHomeCategoryPosts(catId)
            } else {
                val catParam = if (catId != null) "&categories=$catId" else ""
                val json = app.get(
                    "$mainUrl/wp-json/wp/v2/posts?per_page=24&page=$page$catParam&$wpFields",
                    cacheTime = 60,
                    headers = headers,
                    timeout = 20
                ).text
                if (!json.trimStart().startsWith("[")) {
                    emptyList()
                } else {
                    AppUtils.parseJson<Array<WpPost>>(json).mapNotNull { wpPostToSearchResponse(it) }
                }
            }
        }.getOrNull()

        if (!wpResults.isNullOrEmpty()) {
            return newHomePageResponse(
                HomePageList(request.name, wpResults),
                hasNext = page <= 1 || wpResults.size >= 20
            )
        }

        // Fallback to HTML scraping if WP REST API is unavailable or empty
        val basePath = (categorySlugs[request.data] ?: request.data).trimEnd('/')
        val path = if (page <= 1) "$basePath/" else "$basePath/page/$page/"
        val doc = app.get("$mainUrl$path", cacheTime = 60, headers = headers, timeout = 30).document
        val home = doc.select("div.movie-card").mapNotNull { toResult(it) }
        val hasNext = doc.selectFirst("a.next.page-numbers, link[rel=next], .nav-links a.next") != null || home.size >= 16
        return newHomePageResponse(request.name, home, hasNext)
    }

    private suspend fun getHomeCategoryPosts(catId: Int?): List<SearchResponse> {
        val allPosts = getOrFetchHomePosts()
        if (catId == null) {
            return allPosts.take(24).mapNotNull { wpPostToSearchResponse(it) }
        }

        val fromHome = allPosts.filter { catId in it.categories }
        if (fromHome.size >= 12) {
            return fromHome.take(24).mapNotNull { wpPostToSearchResponse(it) }
        }

        val now = System.currentTimeMillis()
        cachedCategoryPages[catId]?.let { (ts, cached) ->
            if (cached.isNotEmpty() && now - ts < cacheTtlMs) {
                return cached
            }
        }

        val json = app.get(
            "$mainUrl/wp-json/wp/v2/posts?per_page=20&categories=$catId&$wpFields",
            cacheTime = 60,
            headers = headers,
            timeout = 20
        ).text
        if (json.trimStart().startsWith("[")) {
            val parsed = AppUtils.parseJson<Array<WpPost>>(json).mapNotNull { wpPostToSearchResponse(it) }
            if (parsed.isNotEmpty()) {
                cachedCategoryPages[catId] = System.currentTimeMillis() to parsed
                return parsed
            }
        }
        return fromHome.mapNotNull { wpPostToSearchResponse(it) }
    }

    private suspend fun getOrFetchHomePosts(): List<WpPost> {
        val now = System.currentTimeMillis()
        if (cachedHomePosts.isNotEmpty() && now - cachedHomeAtMs < cacheTtlMs) {
            return cachedHomePosts
        }

        var existingWaiter: CompletableDeferred<List<WpPost>>? = null
        var ownerDeferred: CompletableDeferred<List<WpPost>>? = null
        synchronized(cacheLock) {
            val freshNow = System.currentTimeMillis()
            if (cachedHomePosts.isNotEmpty() && freshNow - cachedHomeAtMs < cacheTtlMs) {
                return cachedHomePosts
            }
            if (inFlightHomeFetch != null) {
                existingWaiter = inFlightHomeFetch
            } else {
                ownerDeferred = CompletableDeferred()
                inFlightHomeFetch = ownerDeferred
            }
        }

        existingWaiter?.let { deferred ->
            return withTimeoutOrNull(20_000L) { deferred.await() } ?: cachedHomePosts
        }

        val deferred = ownerDeferred ?: return cachedHomePosts
        return try {
            val json = app.get(
                "$mainUrl/wp-json/wp/v2/posts?per_page=100&$wpFields",
                cacheTime = 60,
                headers = headers,
                timeout = 20
            ).text
            val posts = if (json.trimStart().startsWith("[")) {
                AppUtils.parseJson<Array<WpPost>>(json).toList()
            } else {
                emptyList()
            }
            if (posts.isNotEmpty()) {
                synchronized(cacheLock) {
                    cachedHomePosts = posts
                    cachedHomeAtMs = System.currentTimeMillis()
                }
            }
            deferred.complete(posts)
            posts
        } catch (t: Throwable) {
            deferred.complete(emptyList())
            throw t
        } finally {
            synchronized(cacheLock) {
                if (inFlightHomeFetch === deferred) {
                    inFlightHomeFetch = null
                }
            }
        }
    }

    private fun wpPostToSearchResponse(post: WpPost): SearchResponse? {
        val url = post.link.trim().takeIf { it.startsWith("http") } ?: return null
        val title = Parser.unescapeEntities(post.title.rendered, false).trim().ifEmpty { return null }
        val posterUrl = post.meta.fifu_image_url?.trim()?.takeIf { it.startsWith("http") && !it.contains("loader/") }
        val check = title.lowercase()
        val classJoined = post.class_list.joinToString(" ").lowercase()
        val isSeries = classJoined.contains("movie-type-series") ||
            classJoined.contains("movie-type-tv-show") ||
            classJoined.contains("movie-type-tv-series") ||
            51 in post.categories || 46 in post.categories || 929 in post.categories ||
            "season" in check || "ep " in check

        return buildSearchResponse(title, url, posterUrl, classJoined, isSeries)
    }

    private fun buildSearchResponse(
        title: String,
        url: String,
        posterUrl: String?,
        qualityHint: String,
        isSeries: Boolean
    ): SearchResponse {
        val check = title.lowercase()
        return if (isSeries) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = posterUrl
                this.quality = getSearchQuality(qualityHint)
            }
        } else {
            newAnimeSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = posterUrl
                this.quality = getSearchQuality(qualityHint)
                addDubStatus(
                    dubExist = "dubbed" in check || "dual audio" in check || "multi audio" in check ||
                        qualityHint.contains("language-bangla-dubbed") || qualityHint.contains("language-hindi"),
                    subExist = "esub" in check || "subtitle" in check
                )
            }
        }
    }

    private fun toResult(post: Element): SearchResponse? {
        val titleAnchor = post.selectFirst("a.title") ?: return null
        val url = titleAnchor.attr("href").trim().takeIf { it.startsWith("http") } ?: return null
        val title = titleAnchor.attr("title").trim()
            .ifEmpty { post.selectFirst(".content h3, .title")?.text()?.trim().orEmpty() }
            .ifEmpty { return null }

        val check = title.lowercase()
        val quality = post.selectFirst(".quality")?.text()?.lowercase().orEmpty()
        val typeText = post.selectFirst(".type")?.text()?.lowercase().orEmpty()
        val typeSlug = post.attr("data-emwbd-type-slugs").lowercase()
        val posterUrl = extractPosterUrl(post.selectFirst("a.title img, img"))

        val isSeries = typeText.contains("series") || typeText.contains("tv show") ||
            typeSlug.contains("series") || "season" in check || "ep " in check

        return buildSearchResponse(title, url, posterUrl, quality, isSeries)
    }

    private fun extractPosterUrl(img: Element?): String? {
        if (img == null) return null
        return listOf("data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr ->
                img.attr(attr).trim().takeIf { it.startsWith("http") && !it.contains("loader/") }
            }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val wpSearch = runCatching {
            val json = app.get(
                "$mainUrl/wp-json/wp/v2/posts?search=$encoded&per_page=25&$wpFields",
                cacheTime = 60,
                headers = headers,
                timeout = 20
            ).text
            if (json.trimStart().startsWith("[")) {
                AppUtils.parseJson<Array<WpPost>>(json).mapNotNull { wpPostToSearchResponse(it) }
            } else {
                emptyList()
            }
        }.getOrNull()
        if (!wpSearch.isNullOrEmpty()) return wpSearch

        val doc = app.get("$mainUrl/?s=$encoded", headers = headers, timeout = 30).document
        return doc.select("div.movie-card").mapNotNull { toResult(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val res = app.get(url, headers = headers, timeout = 30)
        val doc = res.document
        val html = res.text

        val title = doc.selectFirst("h2.mb-2, .movie-card-view h2, h2, h1")?.text()?.trim().orEmpty().ifEmpty { "Unknown" }
        val year = getYearFromString(title)
        val image = extractPosterUrl(doc.selectFirst(".wp-post-image, .movie-card-view img"))
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.takeIf { it.startsWith("http") }

        val infoLines = doc.select(".movie-extra-info p.info-line").map { it.text().trim() }.filter { it.isNotEmpty() }
        val genres = infoLines.firstOrNull { it.contains("Genres:", ignoreCase = true) }
            ?.substringAfter(":", "")
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: doc.selectFirst("div.movie-card-view:nth-child(2) > p:nth-child(4) > b:nth-child(1)")
                ?.text()?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }

        val imdbScore = infoLines.firstOrNull { it.contains("IMDb:", ignoreCase = true) }
            ?.let { imdbRegex.find(it)?.groupValues?.getOrNull(1)?.toDoubleOrNull() }
            ?.takeIf { it > 0.0 }

        val plotParagraphs = doc.select(".movie-extra-info p:not(.info-line), .storyline, .synopsis")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
        val plot = buildList {
            addAll(infoLines)
            addAll(plotParagraphs)
        }.distinct().joinToString("<br><br>").ifEmpty { null }

        val seasonNumber = seasonNumRegex.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val mediaItems = mediaDataRegex.find(html)?.groupValues?.getOrNull(1)?.let { jsonStr ->
            runCatching { AppUtils.parseJson<Array<MediaItem>>(jsonStr).toList() }.getOrNull()
        }.orEmpty()

        val typeValue = doc.selectFirst(".type-value")?.text()?.trim()?.lowercase().orEmpty()
        val isSeries = typeValue.contains("series") || typeValue.contains("show") ||
            mediaItems.any { it.type.equals("episode", ignoreCase = true) } ||
            mediaItems.size > 1

        if (mediaItems.isNotEmpty()) {
            if (!isSeries && mediaItems.size == 1) {
                val links = collectMediaItemLinks(mediaItems.first())
                return newMovieLoadResponse(title, url, TvType.Movie, links.joinToString(" ; ")) {
                    this.posterUrl = image
                    this.year = year
                    this.tags = genres
                    this.plot = plot
                    this.score = imdbScore?.let { Score.from10(it) }
                }
            }

            // Build episodes ordered cleanly without episode thumbnails
            val episodeItems = mediaItems.filter { it.type.equals("episode", ignoreCase = true) }
            val orderedItems = if (episodeItems.isNotEmpty()) {
                episodeItems.reversed() + mediaItems.filter { !it.type.equals("episode", ignoreCase = true) }
            } else {
                mediaItems
            }

            val episodes = orderedItems.mapIndexedNotNull { idx, item ->
                val links = collectMediaItemLinks(item)
                if (links.isEmpty()) return@mapIndexedNotNull null
                val epNum = if (item.type.equals("episode", ignoreCase = true)) {
                    episodeNumRegex.find(item.title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: (idx + 1)
                } else {
                    0
                }
                val epLabel = item.title.trim().ifEmpty { "Episode ${idx + 1}" }
                val qualitiesDesc = item.qualities.mapNotNull { it.quality.takeIf { q -> q.isNotBlank() } }
                    .distinct().joinToString(" / ")

                newEpisode(links.joinToString(" ; ")) {
                    this.name = if (epNum == 0) "Full Season Pack" else epLabel
                    this.season = seasonNumber
                    this.episode = if (epNum > 0) epNum else (idx + 1)
                    this.description = qualitiesDesc.takeIf { it.isNotEmpty() }
                }
            }

            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = image
                this.year = year
                this.tags = genres
                this.plot = plot
                this.score = imdbScore?.let { Score.from10(it) }
            }
        }

        // Fallback to direct buttons/iframe if mediaData script is absent
        val fallbackEpisodes = mutableListOf<Episode>()
        doc.select("a.btn[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            if (href.startsWith("http")) {
                fallbackEpisodes.add(
                    newEpisode(href) {
                        this.name = anchor.text().trim().ifEmpty { "Watch Online" }
                    }
                )
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, fallbackEpisodes) {
            this.posterUrl = image
            this.year = year
            this.tags = genres
            this.plot = plot
            this.score = imdbScore?.let { Score.from10(it) }
        }
    }

    private fun collectMediaItemLinks(item: MediaItem): List<String> {
        return buildList {
            item.qualities.forEach { q ->
                if (q.link.startsWith("http")) add(q.link.trim())
            }
            if (isEmpty() && item.link.startsWith("http")) {
                add(item.link.trim())
            }
        }.distinct()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val rawLinks = data.split(";")
            .map { it.trim() }
            .filter { it.startsWith("http") }
            .distinct()
        if (rawLinks.isEmpty()) return false

        var foundAny = false
        val safeCallback: (ExtractorLink) -> Unit = { link ->
            foundAny = true
            callback.invoke(link)
        }

        rawLinks.amap { rawUrl ->
            runCatching {
                when {
                    rawUrl.contains("ecloud.my.id", ignoreCase = true) -> {
                        ECloud().getUrl(rawUrl, mainUrl, subtitleCallback, safeCallback)
                    }

                    else -> {
                        val doc = app.get(rawUrl, headers = headers, timeout = 20).document
                        val buttons = doc.select("button.download-button")
                        if (buttons.isNotEmpty()) {
                            buttons.forEach { button ->
                                if (button.text().contains("Stream", ignoreCase = true)) {
                                    val redirectUrl = redirectRegex.find(button.attr("onclick"))?.groupValues?.getOrNull(1)
                                    if (!redirectUrl.isNullOrBlank()) {
                                        loadExtractor(redirectUrl, rawUrl, subtitleCallback, safeCallback)
                                    }
                                }
                            }
                        } else {
                            loadExtractor(rawUrl, mainUrl, subtitleCallback, safeCallback)
                        }
                    }
                }
            }
        }
        return foundAny
    }

    private fun getSearchQuality(check: String?): SearchQuality? {
        val lowercaseCheck = check?.lowercase() ?: return null
        return when {
            lowercaseCheck.contains("webrip") || lowercaseCheck.contains("web-dl") -> SearchQuality.WebRip
            lowercaseCheck.contains("bluray") -> SearchQuality.BlueRay
            lowercaseCheck.contains("hdts") || lowercaseCheck.contains("hdcam") || lowercaseCheck.contains("hdtc") -> SearchQuality.HdCam
            lowercaseCheck.contains("dvd") -> SearchQuality.DVD
            lowercaseCheck.contains("cam") -> SearchQuality.Cam
            lowercaseCheck.contains("camrip") || lowercaseCheck.contains("rip") -> SearchQuality.CamRip
            lowercaseCheck.contains("hdrip") || lowercaseCheck.contains("hd") || lowercaseCheck.contains("hdtv") -> SearchQuality.HD
            lowercaseCheck.contains("telesync") -> SearchQuality.Telesync
            lowercaseCheck.contains("telecine") -> SearchQuality.Telecine
            else -> null
        }
    }

    private fun getYearFromString(check: String?): Int? {
        return check?.let {
            parenthesesYear.find(it)?.value?.toIntOrNull()
                ?: withoutParenthesesYear.find(it)?.value?.toIntOrNull()
        }
    }

    data class MediaItem(
        val link: String = "",
        val title: String = "",
        val type: String = "",
        val qualities: List<MediaQuality> = emptyList()
    )

    data class MediaQuality(
        val quality: String = "",
        val link: String = "",
        val text: String = ""
    )

    data class WpPost(
        val link: String = "",
        val title: WpTitle = WpTitle(),
        val categories: List<Int> = emptyList(),
        val meta: WpMeta = WpMeta(),
        val class_list: List<String> = emptyList()
    )

    data class WpTitle(
        val rendered: String = ""
    )

    data class WpMeta(
        val fifu_image_url: String? = null
    )
}

package com.redowan

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import okhttp3.FormBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

open class NineKMoviesProvider : MainAPI() {
    override var mainUrl = "https://9kmovies.info"
    override var name = "9kMovies Info"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val hasChromecastSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "" to "Latest",
        "/category/bollywood-movies/" to "Bollywood",
        "/category/dual-audio/" to "Dual Audio",
        "/category/hindi-dubbed-movies/" to "Hindi Dubbed",
        "/category/hollywood-movies/" to "Hollywood",
        "/category/south-indian-movies/" to "South Indian",
        "/category/tamil-movies/" to "Tamil",
        "/category/telugu-movies/" to "Telugu",
        "/category/malayalam-movies/" to "Malayalam",
        "/category/kannada-movies/" to "Kannada",
        "/category/punjabi-movies/" to "Punjabi",
        "/category/marathi-movies/" to "Marathi",
        "/category/gujarati-movies/" to "Gujarati",
        "/category/urdu-movies/" to "Urdu",
        "/category/300mb-movies/" to "300MB Movies",
        "/category/web-series/" to "Web Series",
        "/category/tv-shows/" to "TV Shows"
    )

    protected val requestHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    private val yearRegex = Regex("""\b((?:19|20)\d{2})\b""")
    private val imdbRegex = Regex("""(?i)IMDb(?:\s*Ratings?)?\s*:\s*([0-9]+(?:\.[0-9]+)?)\s*/\s*10""")
    private val genresLineRegex = Regex("""(?im)^Genres?\s*:\s*(.+)$""")
    private val starsLineRegex = Regex("""(?im)^Stars?\s*:\s*(.+)$""")
    private val seriesTitleRegex = Regex("""(?i)\b(?:s\d{1,2}\s*e(?:p)?\d+|s\d{1,2}ep\(?|season\s*\d+|web\s*series|tv\s*show)\b""")
    private val seasonRegex = Regex("""(?i)s(?:eason)?\s*0?(\d+)""")
    private val episodeRegex = Regex("""(?i)e(?:pisode|p)?\s*0?(\d+)""")
    private val ignoredAssetRegex = Regex("""(?i)\.(?:css|js|png|jpe?g|gif|svg|webp|ico|woff2?)(?:$|\?)""")

    private suspend fun fetchDoc(urlOrPath: String): Document {
        val targetUrl = if (urlOrPath.startsWith("http")) urlOrPath else "$mainUrl$urlOrPath"
        return app.get(
            targetUrl,
            referer = "$mainUrl/",
            headers = requestHeaders,
            timeout = 20L
        ).document
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val path = when {
            request.data.isBlank() && page <= 1 -> "/"
            request.data.isBlank() -> "/page/$page/"
            page <= 1 -> request.data
            else -> "${request.data}page/$page/"
        }
        val doc = fetchDoc(path)
        val defaultTvType = if (
            request.data.contains("web-series", ignoreCase = true) ||
            request.data.contains("tv-shows", ignoreCase = true)
        ) {
            TvType.TvSeries
        } else {
            TvType.Movie
        }

        val items = doc.select("article.loop-entry, article.kt-blocks-post-grid-item, article.type-post")
            .mapNotNull { toResult(it, defaultTvType) }
            .distinctBy { it.url }

        val hasNext = doc.selectFirst("a.next.page-numbers, nav.pagination a[href*='/page/${page + 1}/']") != null ||
            items.size >= 10
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    private fun toResult(post: Element, defaultTvType: TvType = TvType.Movie): SearchResponse? {
        val aTag = post.selectFirst("h2.entry-title a, .entry-title a, a[aria-label]") ?: return null
        val url = fixUrl(aTag.attr("href").trim())
        val title = aTag.text().trim()
            .ifBlank { aTag.attr("aria-label").trim() }
            .ifBlank { post.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
        if (title.isBlank() || url.isBlank()) return null

        val poster = extractImageUrl(post.selectFirst("img"))
        val quality = inferSearchQuality(title)
        val year = yearRegex.findAll(title).lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull()
        val isSeries = defaultTvType == TvType.TvSeries || seriesTitleRegex.containsMatchIn(title)

        return if (isSeries) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = poster
                this.quality = quality
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
                this.quality = quality
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val doc = fetchDoc("/?s=$encoded")
        return doc.select("article.loop-entry, article.kt-blocks-post-grid-item, article.type-post")
            .mapNotNull { toResult(it) }
            .distinctBy { it.url }
    }

    private data class DownloadEntry(
        val label: String,
        val url: String
    )

    override suspend fun load(url: String): LoadResponse {
        val doc = fetchDoc(url)
        val title = doc.selectFirst("h1.entry-title, h1.page-title, h1")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() } ?: name

        val poster = extractImageUrl(doc.selectFirst("div.post-thumbnail img, .entry-content img"))
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }

        val detailBlocks = doc.select(".entry-content p")
            .mapNotNull { p ->
                val textWithNewlines = p.html()
                    .replace(Regex("(?i)<br\\s*/?>"), "\n")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&amp;", "&")
                    .replace("&nbsp;", " ")
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                textWithNewlines.takeIf {
                    it.length > 20 &&
                        !it.startsWith("The post ", ignoreCase = true)
                }
            }
        val combinedMeta = detailBlocks.joinToString("\n")
        val plot = detailBlocks.map { it.replace("\n", "<br>") }.joinToString("<br><br>").ifEmpty { null }

        val year = yearRegex.findAll(title).lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull()
        val score = imdbRegex.find(combinedMeta)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            ?.takeIf { it > 0.0 }?.let { Score.from10(it) }

        val tags = genresLineRegex.find(combinedMeta)?.groupValues?.getOrNull(1)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.select(".entry-taxonomies a[rel=tag]")
                .map { it.text().trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .takeIf { it.isNotEmpty() }

        val actors = starsLineRegex.find(combinedMeta)?.groupValues?.getOrNull(1)
            ?.split(",")
            ?.map { it.trim().removePrefix("and ").trim() }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            .orEmpty()

        val downloadEntries = extractDownloadEntries(doc)
        val categoryText = doc.select(".entry-taxonomies a").text()
        val isSeries = seriesTitleRegex.containsMatchIn("$title $categoryText") ||
            downloadEntries.any { episodeRegex.containsMatchIn(it.label) }

        if (isSeries && downloadEntries.isNotEmpty()) {
            val hasPerEpisode = downloadEntries.any { episodeRegex.containsMatchIn(it.label) }
            val episodes = if (hasPerEpisode) {
                downloadEntries.mapIndexed { idx, entry ->
                    val sNum = seasonRegex.find(entry.label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                    val eNum = episodeRegex.find(entry.label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: (idx + 1)
                    newEpisode(entry.url) {
                        this.name = entry.label
                        this.season = sNum
                        this.episode = eNum
                    }
                }
            } else {
                val sNum = seasonRegex.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                val joinedData = downloadEntries.joinToString("+") { it.url }
                listOf(
                    newEpisode(joinedData) {
                        this.name = "Season $sNum (${downloadEntries.joinToString(" / ") { it.label }})"
                        this.season = sNum
                        this.episode = 1
                    }
                )
            }

            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.year = year
                this.plot = plot
                this.tags = tags
                this.score = score
                if (actors.isNotEmpty()) addActors(actors)
            }
        }

        val dataUrl = downloadEntries.joinToString("+") { it.url }
        return newMovieLoadResponse(title, url, TvType.Movie, dataUrl) {
            this.posterUrl = poster
            this.year = year
            this.plot = plot
            this.tags = tags
            this.score = score
            if (actors.isNotEmpty()) addActors(actors)
        }
    }

    private fun extractDownloadEntries(doc: Document): List<DownloadEntry> {
        val contentRoot = doc.selectFirst(".entry-content") ?: doc
        return contentRoot.select("a[href]")
            .mapNotNull { a ->
                val text = a.text().trim()
                val href = a.attr("href").trim()
                if (text.isBlank() || !href.startsWith("http")) return@mapNotNull null
                if (
                    "9kmovies." in href ||
                    "t.me/" in href ||
                    "desilinks." in href ||
                    "/category/" in href ||
                    "/author/" in href ||
                    ignoredAssetRegex.containsMatchIn(href)
                ) {
                    return@mapNotNull null
                }
                DownloadEntry(label = text, url = href)
            }
            .distinctBy { it.url }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val rawLinks = data.split("+")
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
                    "linkszilla." in rawUrl -> {
                        val unlocked = extractLinkszillaLinks(rawUrl)
                        unlocked.amap { mirror ->
                            runCatching { dispatchLink(mirror, rawUrl, subtitleCallback, safeCallback) }
                        }
                    }

                    "mobilejsr." in rawUrl -> {
                        val unlocked = extractMobileJsrLinks(rawUrl)
                        unlocked.amap { mirror ->
                            runCatching { dispatchLink(mirror, rawUrl, subtitleCallback, safeCallback) }
                        }
                    }

                    else -> dispatchLink(rawUrl, "$mainUrl/", subtitleCallback, safeCallback)
                }
            }
        }

        return foundAny
    }

    private suspend fun extractLinkszillaLinks(url: String): List<String> {
        val resp = app.get(url, allowRedirects = true, headers = requestHeaders, timeout = 20L)
        return resp.document.select("a[href]")
            .mapNotNull { a ->
                val href = a.attr("href").trim()
                if (!href.startsWith("http")) return@mapNotNull null
                if ("linkszilla." in href || ignoredAssetRegex.containsMatchIn(href)) return@mapNotNull null
                href
            }
            .distinct()
    }

    private suspend fun extractMobileJsrLinks(url: String): List<String> {
        val initialResp = app.get(url, allowRedirects = true, headers = requestHeaders, timeout = 20L)
        val preUnlocked = extractExternalHrefs(initialResp.document)
        if (preUnlocked.isNotEmpty()) return preUnlocked

        val csrf = initialResp.document.selectFirst("form input[name=_csrf]")?.attr("value")?.trim()
            ?: return emptyList()
        val postResp = app.post(
            initialResp.url,
            requestBody = FormBody.Builder().add("_csrf", csrf).build(),
            cookies = initialResp.cookies,
            headers = requestHeaders + mapOf("Referer" to initialResp.url),
            allowRedirects = true,
            timeout = 20L
        )
        return extractExternalHrefs(postResp.document)
    }

    private fun extractExternalHrefs(doc: Document): List<String> {
        return doc.select("a[href]")
            .mapNotNull { a ->
                val href = a.attr("href").trim()
                if (!href.startsWith("http")) return@mapNotNull null
                if (
                    "mobilejsr." in href ||
                    "is.gd/" in href ||
                    "google.com" in href ||
                    "favicon.cc" in href ||
                    ignoredAssetRegex.containsMatchIn(href)
                ) {
                    return@mapNotNull null
                }
                href
            }
            .distinct()
    }

    private suspend fun dispatchLink(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        when {
            "uploadflix." in url -> UploadFlix().getUrl(url, referer, subtitleCallback, callback)
            "watch-online.mom" in url -> WatchOnlineMom().getUrl(url, referer, subtitleCallback, callback)
            "hubcloud." in url -> HubCloud().getUrl(url, referer, subtitleCallback, callback)
            "gdflix." in url -> GDFlix().getUrl(url, referer, subtitleCallback, callback)
            "streamtape." in url || "dood." in url || "voe.sx" in url || "luluvdo." in url ->
                loadExtractor(url, referer, subtitleCallback, callback)
        }
    }

    private fun extractImageUrl(img: Element?): String? {
        if (img == null) return null
        val candidates = listOf(
            img.attr("data-src").trim(),
            img.attr("data-lazy-src").trim(),
            img.attr("src").trim()
        )
        val raw = candidates.firstOrNull { it.isNotBlank() && !it.startsWith("data:image") } ?: return null
        return fixUrl(raw)
    }

    private fun inferSearchQuality(title: String): SearchQuality? {
        val lower = title.lowercase()
        return when {
            "4k" in lower || "2160p" in lower -> SearchQuality.FourK
            "web-dl" in lower || "webrip" in lower -> SearchQuality.WebRip
            "bluray" in lower || "bdrip" in lower -> SearchQuality.BlueRay
            "hdcam" in lower || "hdts" in lower -> SearchQuality.HdCam
            "hdrip" in lower || "1080p" in lower || "720p" in lower -> SearchQuality.HD
            else -> null
        }
    }
}
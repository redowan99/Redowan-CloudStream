package com.redowan

import android.util.Log
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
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
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

open class BanglaPlexProvider : MainAPI() {
    override var mainUrl = "https://banglaplex.one"
    override var name = "BanglaPlex"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val hasChromecastSupport = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.AsianDrama
    )

    private val tag = "BanglaPlexProvider"

    private val bgUrlRegex = Regex("""url\(['"]?(.*?)['"]?\)""")
    private val durationRegex = Regex("""(\d+)\s*Min""", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("""\b((?:19|20)\d{2})\b""")
    private val numberRegex = Regex("""(\d+(?:\.\d+)?)""")
    private val seasonRegex = Regex("""S(?:eason)?\s*0?(\d+)""", RegexOption.IGNORE_CASE)
    private val episodeRegex = Regex("""E(?:pisode|p)?\s*0?(\d+)""", RegexOption.IGNORE_CASE)
    private val partRegex = Regex("""P(?:art)?\s*0?(\d+)""", RegexOption.IGNORE_CASE)
    private val seriesIndicatorRegex = Regex("""\b(?:season\s*\d+|web\s*series|s\d{1,2})\b""", RegexOption.IGNORE_CASE)

    override val mainPage = mainPageOf(
        "" to "Latest Releases",
        "/genre/bengali-movies.html" to "Bengali Movies",
        "/genre/bengali-web-series.html" to "Bengali Web Series",
        "/genre/bollywood-movies.html" to "Bollywood Movies",
        "/genre/south-indian-movies.html" to "South Indian Movies",
        "/genre/hollywood-movies.html" to "Hollywood Movies",
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        if (request.data.isBlank() && page > 1) {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
        val path = when {
            request.data.isBlank() -> "/"
            page > 1 -> "${request.data.removeSuffix(".html")}/${(page - 1) * 24}.html"
            else -> request.data
        }
        val url = fixUrl(path)

        Log.d(tag, "getMainPage request: name='${request.name}', url='$url'")
        val doc = try {
            app.get(url, referer = "$mainUrl/", timeout = 15L, cacheTime = 60).document
        } catch (e: Exception) {
            Log.e(tag, "Error in getMainPage for url '$url': ${e.message}")
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }

        val defaultTvType = if (request.data.contains("series", ignoreCase = true)) {
            TvType.TvSeries
        } else {
            TvType.Movie
        }

        val items = doc.select(".latest-movie-img-container, .movie-img, div.movie")
            .mapNotNull { toResult(it, defaultTvType) }
            .distinctBy { it.url }

        val hasNext = request.data.isNotBlank() && items.isNotEmpty()
        Log.d(tag, "getMainPage success: name='${request.name}', found ${items.size} items")
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    private fun toResult(post: Element, defaultTvType: TvType = TvType.Movie): SearchResponse? {
        val aTag = post.selectFirst("a[href*='/watch/']") ?: return null
        val url = fixUrl(aTag.attr("href"))

        val title = post.selectFirst(".movie-title, h3, h2, h1")?.text()?.trim()
            ?.ifBlank { aTag.attr("title").trim() }
            ?.ifBlank { aTag.text().trim() }
            ?.ifBlank { post.selectFirst("img")?.attr("alt")?.trim() }
            ?.takeIf { it.isNotBlank() } ?: return null

        val style = post.attr("style").ifBlank { post.selectFirst("div[style]")?.attr("style") ?: "" }
        val posterUrl = bgUrlRegex.find(style)?.groupValues?.get(1)
            ?: post.selectFirst("img")?.attr("src")?.takeIf { !it.contains("logo") && !it.contains("preloader") }
        val fixedPoster = posterUrl?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }

        val qualityText = post.selectFirst(".video_quality_movie .label")?.text()?.trim()
        val searchQuality = parseSearchQuality(qualityText)
        val year = post.selectFirst(".video_year_movie .label")?.text()?.trim()?.toIntOrNull()
        val isSeries = defaultTvType == TvType.TvSeries || seriesIndicatorRegex.containsMatchIn(title)

        return if (isSeries) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = fixedPoster
                this.quality = searchQuality
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = fixedPoster
                this.year = year
                this.quality = searchQuality
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val url = "$mainUrl/search?q=$encoded"
        Log.d(tag, "search request: query='$trimmed', url='$url'")
        val doc = try {
            app.get(url, referer = "$mainUrl/", timeout = 15L).document
        } catch (e: Exception) {
            Log.e(tag, "Error in search for query '$trimmed': ${e.message}")
            return emptyList()
        }

        val items = doc.select(".latest-movie-img-container, .movie-img, div.movie, article, div.latest-movie, div[class*='col']")
            .mapNotNull { toResult(it) }
            .distinctBy { it.url }

        Log.d(tag, "search success: query='$trimmed', found ${items.size} items")
        return items
    }

    private data class PasteEntry(
        val url: String,
        val title: String,
        val resolution: String?,
        val size: String?
    )

    override suspend fun load(url: String): LoadResponse {
        Log.d(tag, "load request: url='$url'")
        val doc = try {
            app.get(url, referer = "$mainUrl/", timeout = 15L, cacheTime = 60).document
        } catch (e: Exception) {
            Log.e(tag, "Error in load for url '$url': ${e.message}")
            throw e
        }

        val infoRoot = doc.selectFirst("#info") ?: doc
        val title = infoRoot.selectFirst("h1, h2.title, .movie-details h1, .single-title")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: name

        val rawPoster = infoRoot.selectFirst("img.img-responsive")?.attr("src")?.trim()
            ?.ifBlank { doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim() }
        val posterUrl = rawPoster?.takeIf { it.isNotEmpty() }?.let { fixUrl(it) }

        val trailerUrl = extractTrailerUrl(doc)
        val tags = extractInfoLinks(infoRoot, "Genre")
        val actors = extractInfoLinks(infoRoot, "Actor")
        val directors = extractInfoLinks(infoRoot, "Director")
        val countries = extractInfoLinks(infoRoot, "Country")
        val release = extractInfoField(infoRoot, "Release")
        val qualityLabel = infoRoot.selectFirst("p:has(strong:matchesOwn((?i)^\\s*Quality)) span.label")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val plot = buildPlot(infoRoot, qualityLabel, release, countries, directors)

        val year = infoRoot.select("a[href*='/year/']")
            .firstNotNullOfOrNull { it.text().trim().toIntOrNull() }
            ?: release?.let { yearRegex.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            ?: doc.selectFirst(".label-year, .year")?.text()?.trim()?.toIntOrNull()

        val durationText = extractInfoField(infoRoot, "Duration")
        val duration = durationText?.let { durationRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?.takeIf { it > 0 }

        val imdbScore = infoRoot.selectFirst("p:has(img[src*=imdb])")?.text()
            ?.let { numberRegex.find(it)?.groupValues?.getOrNull(1)?.toDoubleOrNull() }
            ?.takeIf { it > 0.0 }
            ?.let { Score.from10(it) }

        val pasteEntries = extractPasteEntries(doc)
        val isSeries = isSeriesPage(url, doc, tags, pasteEntries)

        if (isSeries && pasteEntries.isNotEmpty()) {
            val episodesData = buildEpisodes(pasteEntries)
            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodesData) {
                this.posterUrl = posterUrl
                this.year = year
                this.plot = plot
                this.duration = duration
                this.tags = tags.takeIf { it.isNotEmpty() }
                this.score = imdbScore
                if (actors.isNotEmpty()) addActors(actors)
                if (trailerUrl != null) addTrailer(trailerUrl)
            }
        }

        val movieData = pasteEntries.map { it.url }.distinct().joinToString(",")
            .ifBlank { url }
        return newMovieLoadResponse(title, url, TvType.Movie, movieData) {
            this.posterUrl = posterUrl
            this.year = year
            this.plot = plot
            this.duration = duration
            this.tags = tags.takeIf { it.isNotEmpty() }
            this.score = imdbScore
            if (actors.isNotEmpty()) addActors(actors)
            if (trailerUrl != null) addTrailer(trailerUrl)
        }
    }

    private fun extractTrailerUrl(doc: Document): String? {
        val rawTrailer = doc.selectFirst("a[href*='youtube.com'], a[href*='youtu.be']")
            ?.attr("href")?.trim() ?: return null
        val isValid = when {
            rawTrailer.contains("v=") -> rawTrailer.substringAfter("v=").substringBefore("&").length >= 5
            rawTrailer.contains("youtu.be/") -> rawTrailer.substringAfter("youtu.be/").substringBefore("?").length >= 5
            else -> false
        }
        return rawTrailer.takeIf { isValid }
    }

    private fun extractInfoLinks(root: Element, fieldPrefix: String): List<String> {
        return root.select("p:has(strong:matchesOwn((?i)^\\s*$fieldPrefix)) a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun extractInfoField(root: Element, fieldPrefix: String): String? {
        val p = root.selectFirst("p:has(strong:matchesOwn((?i)^\\s*$fieldPrefix))") ?: return null
        val label = p.selectFirst("strong")?.text().orEmpty()
        return p.text().removePrefix(label).trim().takeIf { it.isNotEmpty() }
    }

    private fun buildPlot(
        infoRoot: Element,
        quality: String?,
        release: String?,
        countries: List<String>,
        directors: List<String>
    ): String? {
        val metaLines = buildList {
            quality?.let { add("Quality: $it") }
            release?.let { add("Release: $it") }
            if (countries.isNotEmpty()) add("Country: ${countries.joinToString(", ")}")
            if (directors.isNotEmpty()) add("Director: ${directors.joinToString(", ")}")
        }
        val synopsis = infoRoot.select("p")
            .firstOrNull { p ->
                p.selectFirst("strong") == null &&
                    p.text().trim().let { t ->
                        t.length > 20 &&
                            !t.startsWith("Watch", ignoreCase = true) &&
                            !t.startsWith("Subscribe", ignoreCase = true) &&
                            !t.startsWith("Copyright", ignoreCase = true)
                    }
            }?.text()?.trim()

        val sections = buildList {
            if (metaLines.isNotEmpty()) add(metaLines.joinToString("<br>"))
            if (!synopsis.isNullOrBlank()) add(synopsis)
        }
        return sections.joinToString("<br><br>").ifEmpty { null }
    }

    private fun extractPasteEntries(doc: Document): List<PasteEntry> {
        val downloadSection = doc.selectFirst("#download, .download, div[id*='download']") ?: doc
        return downloadSection.select("a[href]")
            .mapNotNull { a ->
                val href = fixUrl(a.attr("href").trim())
                if (!href.contains("pasteurl") && !href.contains("pastetot") && !href.contains("/view/")) {
                    return@mapNotNull null
                }
                val dwTitle = a.selectFirst(".dw-title")?.text()?.trim()
                    ?: a.text().trim()
                val res = a.selectFirst(".dw-res")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                val size = a.selectFirst(".dw-size")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                PasteEntry(url = href, title = dwTitle, resolution = res, size = size)
            }
            .distinctBy { it.url }
    }

    private fun isSeriesPage(
        url: String,
        doc: Document,
        tags: List<String>,
        entries: List<PasteEntry>
    ): Boolean {
        if (tags.any { it.contains("series", ignoreCase = true) }) return true
        if (url.contains("series", ignoreCase = true) || url.contains("season", ignoreCase = true)) return true
        val serverText = doc.select(".player-server-btn").text()
        if (seriesIndicatorRegex.containsMatchIn(serverText)) return true
        if (entries.size > 1 && entries.any { entry ->
                seasonRegex.containsMatchIn(entry.title) || episodeRegex.containsMatchIn(entry.title)
            }
        ) {
            return true
        }
        return false
    }

    private fun buildEpisodes(entries: List<PasteEntry>): List<Episode> {
        return entries.mapIndexed { index, entry ->
            val seasonNum = seasonRegex.find(entry.title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
            val epNum = episodeRegex.find(entry.title)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: partRegex.find(entry.title)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: (index + 1)

            val labelParts = buildList {
                add(entry.title.ifBlank { "Episode $epNum" })
                entry.resolution?.let { add(it) }
                entry.size?.let { add(it) }
            }

            newEpisode(entry.url) {
                this.name = labelParts.joinToString(" · ")
                this.season = seasonNum
                this.episode = epNum
            }
        }
    }

    private fun parseSearchQuality(raw: String?): SearchQuality? {
        val text = raw?.lowercase()?.trim() ?: return null
        return when {
            "4k" in text || "2160" in text -> SearchQuality.FourK
            "web-dl" in text || "webrip" in text -> SearchQuality.WebRip
            "bluray" in text || "bdrip" in text -> SearchQuality.BlueRay
            "hdcam" in text || "hdts" in text -> SearchQuality.HdCam
            "cam" in text -> SearchQuality.Cam
            "dvd" in text -> SearchQuality.DVD
            "hd" in text || "1080" in text || "720" in text -> SearchQuality.HD
            else -> null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.d(tag, "loadLinks request: data='$data'")

        data.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .amap { cleanUrl ->
                loadExtractor(cleanUrl, mainUrl, subtitleCallback, callback)
            }

        return true
    }
}

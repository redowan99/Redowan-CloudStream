package com.redowan

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.StreamTape
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.FormBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class TheMoviesFlixProvider : MainAPI() {
    override var mainUrl = "https://themoviesflix.wine"
    override var name = "TheMoviesFlix"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.NSFW)

    override val mainPage = mainPageOf(
        "" to "Latest Updates",
        "/category/hindi-movies" to "Bollywood Movies",
        "/category/hindi-dubbed-movies" to "Hindi Dubbed Movies",
        "/category/english-movies" to "Hollywood Movies",
        "/category/dual-audio-movies" to "Dual Audio Movies",
        "/category/south-movies" to "South Movies",
        "/category/web-series" to "Web Series",
        "/category/tv-shows" to "TV Shows",
        "/category/bengali-movies" to "Bengali Movies",
        "/category/tamil-movies" to "Tamil Movies",
        "/category/telegu-movies" to "Telugu Movies",
        "/category/malayalam-movies" to "Malayalam Movies",
        "/category/kannada-movies" to "Kannada Movies",
        "/category/18-adult" to "18+ Adult",
        "/category/hot-web-series" to "Hot Web Series",
        "/category/hot-short-film" to "Hot Short Film"
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    )

    private val mobileJsr = Regex("""^https?://(?:www\.)?mobilejsr\.(?:com|me)/""", RegexOption.IGNORE_CASE)
    private val seriesRegex = """\b(?:Season|Series|Web[\s-]*Series|S\d{1,2}(?:E\[?\d+)?)\b""".toRegex(RegexOption.IGNORE_CASE)
    private val episodeHeadingRegex = """(?i)\b(?:Epi|Episode|Ep)[-\s_.]*0?(\d{1,3})\b|\bS\d{1,2}E0?(\d{1,3})\b""".toRegex()
    private val seasonRegex = """(?i)\bS(?:eason)?[-\s]*0?(\d{1,2})\b""".toRegex()
    private val yearRegex = """\b(19|20)\d{2}\b""".toRegex()
    private val imdbRatingRegex = """(?i)IMDB\s*Ratings?\s*:\s*([0-9]+(?:\.[0-9]+)?)\s*/\s*10""".toRegex()

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val basePath = request.data.trimEnd('/')
        val pageUrl = if (page <= 1) "$mainUrl$basePath/" else "$mainUrl$basePath/page/$page/"
        val doc = app.get(pageUrl, allowRedirects = true, timeout = 30, headers = headers).document
        val home = doc.select(".latestPost.excerpt").mapNotNull { toResult(it) }
        val hasNext = doc.selectFirst("a.next.page-numbers, link[rel=next], .nav-previous a") != null || home.size >= 15
        return newHomePageResponse(request.name, home, hasNext = hasNext)
    }

    private fun toResult(post: Element): SearchResponse? {
        val titleAnchor = post.selectFirst(".title.front-view-title a, a") ?: return null
        val url = titleAnchor.attr("href").trim().takeIf { it.startsWith("http") } ?: return null
        val rawTitle = titleAnchor.text().trim().ifEmpty { titleAnchor.attr("title").trim() }
        val title = cleanTitle(rawTitle).ifEmpty { return null }
        val img = post.selectFirst(".featured-thumbnail img, img")
        val posterUrl = extractPosterUrl(img)

        return if (seriesRegex.containsMatchIn(title)) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = posterUrl
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = posterUrl
            }
        }
    }

    private fun extractPosterUrl(img: Element?): String? {
        if (img == null) return null
        return listOf("data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr -> img.attr(attr).trim().takeIf { it.startsWith("http") } }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", allowRedirects = true, timeout = 30, headers = headers).document
        return doc.select(".latestPost.excerpt").mapNotNull { toResult(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val parts = url.split(" + ")
        val targetUrl = parts[0].trim().replaceFirst("https://themoviesflix.talk/", "$mainUrl/")
        val fallbackPoster = parts.getOrNull(1)?.trim()?.takeIf { it.startsWith("http") }

        val doc = app.get(targetUrl, allowRedirects = true, timeout = 30, headers = headers).document
        val rawTitle = doc.selectFirst(".title.single-title.entry-title, h1")?.text().orEmpty()
        val title = cleanTitle(rawTitle.replace("Download", "", ignoreCase = true)).ifEmpty { "Unknown" }

        val content = doc.selectFirst(".thecontent.clearfix")
        val contentPoster = content?.selectFirst("p img")?.attr("src")?.trim()?.takeIf { it.startsWith("http") }
        val ogPoster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.takeIf { it.startsWith("http") }
        val posterUrl = contentPoster ?: ogPoster ?: fallbackPoster

        val contentText = content?.text().orEmpty()
        val year = yearRegex.find(title)?.value?.toIntOrNull()
        val ratingVal = imdbRatingRegex.find(contentText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val tags = extractGenres(content)
        val plot = buildPlot(content)

        val seasonNumber = seasonRegex.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val isSeries = seriesRegex.containsMatchIn(title)

        // Parse per-episode headings and download buttons inside .thecontent.clearfix
        val episodeMap = linkedMapOf<Int, MutableList<Pair<String, String>>>()
        val looseDownloadLinks = mutableListOf<String>()
        var currentEpisode: Int? = null

        content?.children()?.forEach { child ->
            val anchors = child.select("a[href]").mapNotNull { a ->
                val sanitized = sanitizeDownloadHref(a.attr("href")) ?: return@mapNotNull null
                val label = a.text().trim()
                if (isContentDownloadLink(sanitized, a)) sanitized to label else null
            }

            if (anchors.isEmpty()) {
                val epMatch = episodeHeadingRegex.find(child.text())
                val epNum = epMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()
                if (epNum != null) {
                    currentEpisode = epNum
                }
            } else {
                val ep = currentEpisode
                anchors.forEach { (href, label) ->
                    if (ep != null) {
                        episodeMap.getOrPut(ep) { mutableListOf() }.add(href to label)
                    } else {
                        looseDownloadLinks.add(href)
                    }
                }
            }
        }

        // Legacy fallback (.maxbutton-6 -> secondary page with .maxbutton links)
        if (episodeMap.isEmpty() && looseDownloadLinks.isEmpty()) {
            doc.select(".maxbutton-6.maxbutton.maxbutton-post-button-1").forEach { item ->
                val intermediateUrl = item.attr("href").trim()
                if (intermediateUrl.startsWith("http")) {
                    val subDoc = runCatching {
                        app.get(intermediateUrl, timeout = 30, allowRedirects = true, headers = headers).document
                    }.getOrNull()
                    subDoc?.select(".maxbutton")?.forEach { btn ->
                        sanitizeDownloadHref(btn.attr("href"))?.let { looseDownloadLinks.add(it) }
                    }
                }
            }
        }

        if (episodeMap.isNotEmpty()) {
            val episodes = episodeMap.entries.map { (epNum, pairs) ->
                val dataStr = pairs.map { it.first }.distinct().joinToString("+")
                val qualities = pairs.map { it.second }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
                newEpisode(dataStr) {
                    this.name = "Episode $epNum"
                    this.season = seasonNumber
                    this.episode = epNum
                    this.description = qualities.takeIf { it.isNotEmpty() }
                }
            }
            return newTvSeriesLoadResponse(title, targetUrl, TvType.TvSeries, episodes) {
                this.posterUrl = posterUrl
                this.year = year
                this.tags = tags
                this.plot = plot
                this.score = ratingVal?.let { Score.from10(it) }
            }
        }

        val distinctLoose = looseDownloadLinks.distinct()
        if (isSeries && distinctLoose.isNotEmpty()) {
            val episodes = listOf(
                newEpisode(distinctLoose.joinToString("+")) {
                    this.name = "Season $seasonNumber Pack"
                    this.season = seasonNumber
                    this.episode = 1
                }
            )
            return newTvSeriesLoadResponse(title, targetUrl, TvType.TvSeries, episodes) {
                this.posterUrl = posterUrl
                this.year = year
                this.tags = tags
                this.plot = plot
                this.score = ratingVal?.let { Score.from10(it) }
            }
        }

        return newMovieLoadResponse(title, targetUrl, TvType.Movie, distinctLoose.joinToString("+")) {
            this.posterUrl = posterUrl
            this.year = year
            this.tags = tags
            this.plot = plot
            this.score = ratingVal?.let { Score.from10(it) }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val rawLinks = data.split("+", ";")
            .mapNotNull { sanitizeDownloadHref(it) }
            .distinct()
        if (rawLinks.isEmpty()) return false

        var foundAny = false
        val safeCallback: (ExtractorLink) -> Unit = { link ->
            foundAny = true
            callback.invoke(link)
        }

        rawLinks.amap { rawLink ->
            runCatching {
                if (mobileJsr.containsMatchIn(rawLink)) {
                    val unlockedUrls = extractMobileJsrLinks(rawLink)
                    unlockedUrls.amap { unlocked ->
                        runCatching {
                            dispatchProviderUrl(unlocked, rawLink, subtitleCallback, safeCallback)
                        }
                    }
                } else {
                    dispatchProviderUrl(rawLink, mainUrl, subtitleCallback, safeCallback)
                }
            }
        }

        return foundAny
    }

    private suspend fun extractMobileJsrLinks(url: String): List<String> {
        val initialResp = app.get(url, allowRedirects = true, timeout = 30, headers = headers)
        val initialDoc = initialResp.document

        val preUnlocked = extractExternalHrefs(initialDoc)
        if (preUnlocked.isNotEmpty()) return preUnlocked

        val csrf = initialDoc.selectFirst("form input[name=_csrf]")?.attr("value")?.trim() ?: return emptyList()
        val postResp = app.post(
            initialResp.url,
            requestBody = FormBody.Builder().add("_csrf", csrf).build(),
            cookies = initialResp.cookies,
            headers = headers + mapOf("Referer" to initialResp.url),
            allowRedirects = true,
            timeout = 30
        )

        return extractExternalHrefs(postResp.document)
    }

    private fun extractExternalHrefs(doc: Document): List<String> {
        return doc.select("a[href]")
            .mapNotNull { anchor ->
                val href = anchor.attr("href").trim()
                if (!href.startsWith("http")) return@mapNotNull null
                if (
                    mobileJsr.containsMatchIn(href) ||
                    href.contains("is.gd/", ignoreCase = true) ||
                    href.contains("google.com", ignoreCase = true)
                ) return@mapNotNull null
                href
            }
            .distinct()
    }

    private suspend fun dispatchProviderUrl(
        link: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        when {
            link.startsWith("https://streamtape.to/", ignoreCase = true) -> {
                StreamTape().getUrl(link, referer)?.forEach(callback)
            }

            link.contains("veryfastdownload", ignoreCase = true) -> {
                val downloadLink = link.replace("watch2", "download2")
                val html = app.get(downloadLink, timeout = 30, headers = headers).document.html()
                val gLink = """openInNewTab\('([^']+)'\);""".toRegex().find(html)?.groupValues?.getOrNull(1)
                if (!gLink.isNullOrBlank()) {
                    callback.invoke(newExtractorLink("G-Direct", "G-Direct", url = gLink))
                }
            }

            link.contains("hubcloud", ignoreCase = true) -> {
                HubCloud().getUrl(link, referer, subtitleCallback, callback)
            }

            link.contains("gdflix", ignoreCase = true) -> {
                GDFlix().getUrl(link, referer, subtitleCallback, callback)
            }

            link.contains("filepress", ignoreCase = true) -> {
                filePress(link, subtitleCallback, callback)
            }

            else -> {
                loadExtractor(link, referer, subtitleCallback, callback)
            }
        }
    }

    private suspend fun filePress(
        url: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val json = app.get(
            url.replace("/file/", "/api/file/"),
            cacheTime = 60,
            timeout = 30,
            headers = mapOf("Referer" to url)
        ).text
        if (!json.trimStart().startsWith("{")) return
        AppUtils.parseJson<EmbedUrl>(json).data.alternativeSource.forEach {
            if (it.url.contains("embed")) {
                val embedSrc = app.get(it.url, cacheTime = 60, timeout = 30).document.select("iframe").attr("src")
                if (embedSrc.isNotEmpty()) {
                    loadExtractor(embedSrc, subtitleCallback, callback)
                }
            }
        }
    }

    private fun cleanTitle(raw: String): String {
        return raw.replace("""\s*\|\s*Moviesflix\s*$""".toRegex(RegexOption.IGNORE_CASE), "").trim()
    }

    private fun sanitizeDownloadHref(raw: String?): String? {
        val cleaned = raw?.trim()
            ?.substringBefore("%20target=")
            ?.substringBefore(" target=")
            ?.trim()
            ?: return null
        return cleaned.takeIf { it.startsWith("http") }
    }

    private fun isContentDownloadLink(href: String, anchor: Element): Boolean {
        if (anchor.text().contains("screensho", ignoreCase = true)) return false
        if (href.contains("t.me/", ignoreCase = true)) return false
        if (href.contains("themoviesflix.", ignoreCase = true) && !anchor.hasClass("maxbutton")) return false
        return mobileJsr.containsMatchIn(href) ||
            anchor.hasClass("wo") ||
            anchor.hasClass("hsl") ||
            anchor.hasClass("sdl") ||
            anchor.hasClass("maxbutton") ||
            href.contains("hubcloud", ignoreCase = true) ||
            href.contains("gdflix", ignoreCase = true) ||
            href.contains("filepress", ignoreCase = true) ||
            href.contains("veryfastdownload", ignoreCase = true)
    }

    private fun extractGenres(content: Element?): List<String> {
        val line = content?.select("p")
            ?.firstOrNull { it.text().contains("Genres:", ignoreCase = true) }
            ?.html()
            ?.split("<br", ignoreCase = true)
            ?.firstOrNull { it.contains("Genres:", ignoreCase = true) }
            ?: return emptyList()
        return line.substringAfter(":", "")
            .replace("""<[^>]+>""".toRegex(), "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun buildPlot(content: Element?): String? {
        if (content == null) return null
        val blocks = mutableListOf<String>()
        content.select("p").forEach { p ->
            if (p.select("img, a").isNotEmpty()) return@forEach
            val textLines = p.html()
                .split("""<br\s*/?>""".toRegex(RegexOption.IGNORE_CASE))
                .map { it.replace("""<[^>]+>""".toRegex(), "").trim() }
                .filter { it.isNotEmpty() && !it.startsWith("Download Now", ignoreCase = true) }
            if (textLines.isNotEmpty()) {
                blocks.add(textLines.joinToString("<br>"))
            }
        }
        return blocks.joinToString("<br><br>").ifEmpty { null }
    }

    data class EmbedUrl(
        val data: Data = Data()
    )

    data class Data(
        val alternativeSource: List<AlternativeSource> = listOf()
    )

    data class AlternativeSource(
        val url: String = ""
    )
}

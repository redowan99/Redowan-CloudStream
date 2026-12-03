package com.redowan

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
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
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MoviPKProvider : MainAPI() {
    override var mainUrl = "https://www.movi.pk"
    override var name = "MoviPK"
    override var lang = "en"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )
    override val mainPage = mainPageOf(
        "/genre/featured/" to "Featured",
        "/movies/" to "Latest",
        "/genre/indian-movies/" to "Indian",
        "/genre/hollywood-hindi-dubbed-movies/" to "Hollywood Hindi Dubbed",
        "/genre/south-indian-hindi-dubbed-movies/" to "South Indian Hindi",
        "/genre/tv-series/" to "Web Series [Indian]",
        "/genre/web-series-hindi-dubbed/" to "Web Series [Dub]",
        "/genre/hollywood-movies/" to "Hollywood",
        "/genre/anime/" to "Anime"
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    )

    private val episodeRegex = """(?i)\b(?:EP|Epi|Episode)[-\s_.]*0?(\d{1,3})\b|\bS\d{1,2}E0?(\d{1,3})\b""".toRegex()
    private val seasonRegex = """(?i)\bS(?:eason)?[-\s]*0?(\d{1,2})\b""".toRegex()
    private val seriesTitleRegex = """(?i)\b(?:Season|Series|Complete|S\d{1,2})\b""".toRegex()
    private val durationRegex = """(\d+)\s*min""".toRegex(RegexOption.IGNORE_CASE)

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val basePath = request.data.trimEnd('/')
        val pageUrl = if (page <= 1) "$mainUrl$basePath/" else "$mainUrl$basePath/page/$page/"
        val doc = app.get(
            pageUrl,
            cacheTime = 60,
            allowRedirects = true,
            timeout = 30,
            headers = headers
        ).document
        val home = doc.select(".ml-mask.jt").mapNotNull { toResult(it) }
        val hasNext = doc.selectFirst(".pagination a[rel=next], .pagination li.active + li a, link[rel=next]") != null || home.size >= 20
        return newHomePageResponse(request.name, home, hasNext)
    }

    private fun toResult(post: Element): SearchResponse? {
        val anchor = post.selectFirst("a") ?: post
        val href = anchor.attr("href").trim().takeIf { it.startsWith("http") } ?: return null
        val title = anchor.attr("oldtitle").trim()
            .ifEmpty { post.selectFirst(".mli-info h2")?.text()?.trim().orEmpty() }
            .ifEmpty { anchor.attr("title").trim() }
            .ifEmpty { return null }
        val quality = post.selectFirst(".mli-quality, span")?.text().orEmpty()
        val posterUrl = extractImgSrc(post.selectFirst("img.mli-thumb, img.lazy, img"))
        val lower = title.lowercase()
        val isDub = "dubbed" in lower || "dual audio" in lower || "multi audio" in lower

        return if (seriesTitleRegex.containsMatchIn(title)) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = posterUrl
                this.quality = getSearchQuality(quality)
            }
        } else {
            newAnimeSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
                this.quality = getSearchQuality(quality)
                addDubStatus(dubExist = isDub, subExist = false)
            }
        }
    }

    private fun extractImgSrc(img: Element?): String? {
        if (img == null) return null
        return listOf("data-original", "data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr -> img.attr(attr).trim().takeIf { it.startsWith("http") } }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", cacheTime = 60, timeout = 30, headers = headers).document
        return doc.select(".ml-mask.jt").mapNotNull { toResult(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, cacheTime = 60, timeout = 30, headers = headers).document
        val title = doc.selectFirst(".mvic-desc > h3, h1")?.text()?.trim().orEmpty().ifEmpty { "Unknown" }
        val image = extractImgSrc(doc.selectFirst(".mvi-content img[itemprop=image], img.hidden.lazyload, img.hidden[itemprop=image]"))
        val rawDesc = doc.selectFirst("p.f-desc")?.text()?.trim().orEmpty().replace(title, "").trim()

        val year = doc.selectFirst(".mvici-right a[href*=release-year]")?.text()?.trim()?.toIntOrNull()
        val duration = doc.selectFirst(".mvici-right span[itemprop=duration]")?.text()?.let {
            durationRegex.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        val tags = doc.select(".mvici-left p:contains(Genre) a").map { it.text().trim() }.filter { it.isNotEmpty() }
        val actors = doc.select(".mvici-left p:contains(Actors) a").map { Actor(it.text().trim()) }
        val country = doc.select(".mvici-left p:contains(Country) a").joinToString(", ") { it.text().trim() }
        val quality = doc.selectFirst(".mvici-right span.quality")?.text()?.trim().orEmpty()
        val trailer = doc.selectFirst("meta[itemprop=embedUrl]")?.attr("content")?.trim()
            ?: doc.selectFirst("iframe#iframe-trailer")?.attr("data-src")?.trim()

        val metaLine = listOfNotNull(
            quality.takeIf { it.isNotEmpty() }?.let { "Quality: $it" },
            country.takeIf { it.isNotEmpty() }?.let { "Country: $it" },
            duration?.let { "Duration: ${it}m" }
        ).joinToString(" | ")

        val plot = buildList {
            if (metaLine.isNotEmpty()) add(metaLine)
            if (rawDesc.isNotEmpty()) add(rawDesc)
        }.joinToString("<br><br>").ifEmpty { null }

        val seasonNumber = seasonRegex.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val episodeLinks = linkedMapOf<Int, MutableList<String>>()
        val movieLinks = mutableListOf<String>()

        doc.select("div.btn-group.embed-selector a.lnk-lnk").forEach { anchor ->
            val rawHref = anchor.attr("href").trim()
            if (!rawHref.startsWith("http")) return@forEach
            val normalizedHref = normalizeProviderUrl(rawHref)
            val labelText = anchor.select(".lnk-dl").text().ifEmpty { anchor.text() }
            val epNum = episodeRegex.find(labelText)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()
            if (epNum != null) {
                episodeLinks.getOrPut(epNum) { mutableListOf() }.add(normalizedHref)
            } else {
                movieLinks.add(normalizedHref)
            }
        }

        // Legacy fallback for posts with only #player2 iframe embeds
        if (episodeLinks.isEmpty() && movieLinks.isEmpty()) {
            doc.select("#player2 iframe").forEach { iframe ->
                val src = iframe.attr("data-src").ifEmpty { iframe.attr("src") }.trim()
                if (src.startsWith("http")) {
                    movieLinks.add(normalizeProviderUrl(src))
                }
            }
        }

        if (episodeLinks.isNotEmpty()) {
            val episodes = episodeLinks.entries
                .sortedBy { it.key }
                .map { (epNum, urls) ->
                    newEpisode(urls.distinct().joinToString(" ; ")) {
                        this.name = "Episode $epNum"
                        this.season = seasonNumber
                        this.episode = epNum
                    }
                }
            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = image
                this.year = year
                this.duration = duration
                this.tags = tags
                this.plot = plot
                if (actors.isNotEmpty()) addActors(actors)
                if (!trailer.isNullOrBlank()) addTrailer(trailer)
            }
        }

        return newMovieLoadResponse(title, url, TvType.Movie, movieLinks.distinct().joinToString(" ; ")) {
            this.posterUrl = image
            this.year = year
            this.duration = duration
            this.tags = tags
            this.plot = plot
            if (actors.isNotEmpty()) addActors(actors)
            if (!trailer.isNullOrBlank()) addTrailer(trailer)
        }
    }

    private fun normalizeProviderUrl(url: String): String {
        return url
            .replace("https://bembed.net", "https://listeamed.net")
            .let { if (it.contains("listeamed.net/v/")) it.replace("/v/", "/e/") else it }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val links = data.split(";", " + ")
            .map { it.trim() }
            .filter { it.startsWith("http") }
            .distinct()
        if (links.isEmpty()) return false

        var foundAny = false
        val safeCallback: (ExtractorLink) -> Unit = { link ->
            foundAny = true
            callback.invoke(link)
        }

        links.amap { link ->
            runCatching {
                when {
                    link.contains("bbupload", ignoreCase = true) ->
                        BBUpload().getUrl(link, mainUrl, subtitleCallback, safeCallback)

                    else ->
                        loadExtractor(link, mainUrl, subtitleCallback, safeCallback)
                }
            }
        }
        return foundAny
    }

    private fun getSearchQuality(check: String?): SearchQuality? {
        val lowercaseCheck = check?.lowercase()
        if (lowercaseCheck != null) {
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
        return null
    }
}

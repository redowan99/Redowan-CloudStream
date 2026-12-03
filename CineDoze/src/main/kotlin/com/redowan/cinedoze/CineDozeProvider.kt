package com.redowan.cinedoze

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageList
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.nodes.Element
import java.net.URLEncoder

class CineDozeProvider : MainAPI() {
    override var mainUrl = "https://cinedoze.me"
    override var name = "CineDoze"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false

    override val supportedTypes = setOf(
        TvType.NSFW,
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.AsianDrama
    )

    override val mainPage = mainPageOf(
        "/movies/" to "Latest",
        "/genre/bangla-dubbed/" to "Bangla Dubbed",
        "/genre/bengali-movies/" to "Bengali Movies",
        "/genre/dual-multi-audio-movies/" to "Dual/Multi Audio",
        "/genre/tv-series-shows/" to "TV Series & Shows",
        "/genre/bollywood-movies/" to "Bollywood Movies",
        "/genre/hollywood-movies/" to "Hollywood Movies",
        "/genre/hindi-dubbed/" to "Hindi Dubbed",
        "/genre/tamil-movies/" to "Tamil Movies",
        "/genre/telugu-movies/" to "Telugu Movies",
        "/genre/korean-movies-drama/" to "Korean Movies & Drama",
        "/genre/web-series/" to "Web Series",
        "/genre/anime/" to "Anime",
        "/genre/animation/" to "Animation",
        "/genre/horror/" to "Horror",
        "/genre/adult/" to "Adult"
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    )

    private val seasonRegex = """\bS(?:eason)?\s*0?(\d{1,2})\b""".toRegex(RegexOption.IGNORE_CASE)
    private val episodeRegex = """\b(?:Epi|Episode|Ep)[-\s_.]*0?(\d{1,3})\b|\bS\d{1,2}E0?(\d{1,3})\b""".toRegex(RegexOption.IGNORE_CASE)
    private val seriesTitleRegex = """\b(?:S\d{1,2}(?:E\d{1,3})?|Season\s*\d+|Episode\s*\d+|Series|Web[\s-]*Series)\b""".toRegex(RegexOption.IGNORE_CASE)
    private val parenthesesYearRegex = """(?<=\()\d{4}(?=\))""".toRegex()
    private val plainYearRegex = """\b(19|20)\d{2}\b""".toRegex()
    private val durationRegex = """(\d+)\s*(?:Min|m)\b""".toRegex(RegexOption.IGNORE_CASE)

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val basePath = request.data.trimEnd('/')
        val pageUrl = if (page <= 1) "$mainUrl$basePath/" else "$mainUrl$basePath/page/$page/"
        val doc = app.get(pageUrl, cacheTime = 60, timeout = 30, headers = headers).document

        val items = doc.select("article.item").mapNotNull { toCatalogSearchResponse(it) }
        val hasNext = doc.selectFirst("link[rel=next], .pagination a#nextpagination, .pagination a.arrow_pag") != null

        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext = hasNext
        )
    }

    private fun toCatalogSearchResponse(element: Element): SearchResponse? {
        val anchor = element.selectFirst(".data h3 a, .poster a, .image a, a") ?: return null
        val href = anchor.attr("href").trim().takeIf { it.isNotEmpty() } ?: return null
        val img = element.selectFirst(".poster img, .image img, img")
        val title = element.selectFirst(".data h3.title, .data h3 a, h3")?.text()?.trim()?.ifEmpty { null }
            ?: img?.attr("alt")?.trim()?.ifEmpty { null }
            ?: return null
        val posterUrl = extractPosterUrl(img)

        return buildSearchResponse(title, href, posterUrl)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", cacheTime = 60, timeout = 30, headers = headers).document

        return doc.select(".result-item article").mapNotNull { article ->
            val titleAnchor = article.selectFirst(".details .title a") ?: article.selectFirst("a") ?: return@mapNotNull null
            val href = titleAnchor.attr("href").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val img = article.selectFirst(".image img")
            val title = titleAnchor.text().trim().ifEmpty { null }
                ?: img?.attr("alt")?.trim()?.ifEmpty { null }
                ?: return@mapNotNull null
            val posterUrl = extractPosterUrl(img)

            buildSearchResponse(title, href, posterUrl)
        }
    }

    private fun buildSearchResponse(title: String, href: String, posterUrl: String?): SearchResponse {
        return if (seriesTitleRegex.containsMatchIn(title)) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = posterUrl
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
            }
        }
    }

    private fun extractPosterUrl(img: Element?): String? {
        if (img == null) return null
        return listOf("data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr -> img.attr(attr).trim().takeIf { it.startsWith("http") } }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, cacheTime = 60, timeout = 30, headers = headers).document
        val title = doc.selectFirst(".sheader .data h1, h1")?.text()?.trim().orEmpty().ifEmpty { "Unknown" }

        val ogPoster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.takeIf { it.startsWith("http") }
        val headerPoster = extractPosterUrl(doc.selectFirst(".sheader .poster img"))
        val poster = ogPoster ?: headerPoster

        val tagline = doc.selectFirst(".sheader .extra .tagline")?.text()?.trim().orEmpty()
        val releaseDate = doc.selectFirst(".sheader .extra .date")?.text()?.trim().orEmpty()
        val country = doc.selectFirst(".sheader .extra .country")?.text()?.trim().orEmpty()
        val runtime = doc.selectFirst(".sheader .extra .runtime")?.text()?.trim().orEmpty()
        val duration = durationRegex.find(runtime)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val year = extractYear(title) ?: extractYear(releaseDate)

        val ratingVal = doc.selectFirst(".dt_rating_vgs")?.text()?.trim()?.toDoubleOrNull()
        val tags = doc.select(".sgeneros a").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
        val paragraphs = doc.select(".wp-content p")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() && !it.startsWith("Download ", ignoreCase = true) }

        val infoParts = listOfNotNull(
            releaseDate.takeIf { it.isNotEmpty() }?.let { "Release: $it" },
            country.takeIf { it.isNotEmpty() }?.let { "Country: $it" },
            runtime.takeIf { it.isNotEmpty() }?.let { "Runtime: $it" }
        )
        val plot = buildList {
            if (tagline.isNotEmpty()) add(tagline)
            if (infoParts.isNotEmpty()) add(infoParts.joinToString(" | "))
            addAll(paragraphs)
        }.joinToString("<br><br>").ifEmpty { null }

        val seasonNumber = seasonRegex.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1

        data class DownloadRow(
            val url: String,
            val quality: String,
            val language: String,
            val sizeText: String,
            val episodeNumber: Int?
        )

        val rows = doc.select(".links_table tbody tr").mapNotNull { row ->
            val cells = row.select("td")
            val linkEl = row.selectFirst("td a[href]") ?: return@mapNotNull null
            val optionText = linkEl.text().trim()
            if (optionText.contains("Watch", ignoreCase = true) || optionText.contains("Trailer", ignoreCase = true)) {
                return@mapNotNull null
            }
            val href = linkEl.attr("href").trim().takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val quality = cells.getOrNull(1)?.text()?.trim().orEmpty()
            val language = cells.getOrNull(2)?.text()?.trim().orEmpty()
            val sizeText = cells.getOrNull(3)?.text()?.trim().orEmpty()
            val epMatch = episodeRegex.find("$sizeText $optionText $quality $language")
            val epNum = epMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()
            DownloadRow(href, quality, language, sizeText, epNum)
        }

        val episodeRows = rows.filter { it.episodeNumber != null }
        if (episodeRows.isNotEmpty()) {
            val episodes: List<Episode> = episodeRows
                .groupBy { it.episodeNumber!! }
                .toSortedMap()
                .map { (epNum, epRows) ->
                    val dataUrls = epRows.map { it.url }.distinct().joinToString(" ; ")
                    val epMeta = epRows.mapNotNull { r ->
                        listOf(r.quality, r.sizeText.replace(episodeRegex, "").trim())
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                            .takeIf { it.isNotEmpty() }
                    }.distinct().joinToString(" / ")

                    newEpisode(dataUrls) {
                        this.name = "Episode $epNum"
                        this.season = seasonNumber
                        this.episode = epNum
                        this.description = epMeta.takeIf { it.isNotEmpty() }
                    }
                }

            val tvType = when {
                tags.any { it.contains("Anime", ignoreCase = true) } -> TvType.Anime
                tags.any { it.contains("Korean", ignoreCase = true) } -> TvType.AsianDrama
                else -> TvType.TvSeries
            }

            return newTvSeriesLoadResponse(title, url, tvType, episodes) {
                this.posterUrl = poster
                this.year = year
                this.plot = plot
                this.tags = tags
                this.duration = duration
                this.score = ratingVal?.let { Score.from10(it) }
            }
        }

        val movieLinks = rows.map { it.url }.distinct().ifEmpty {
            doc.select(".wp-content a[href*=/links/], .wp-content a[href*=savelinks.me], #download a[href]")
                .map { it.attr("href").trim() }
                .filter { it.startsWith("http") }
                .distinct()
        }

        val movieType = when {
            tags.any { it.contains("Adult", ignoreCase = true) || it.contains("18+", ignoreCase = true) } -> TvType.NSFW
            tags.any { it.contains("Anime", ignoreCase = true) } -> TvType.AnimeMovie
            else -> TvType.Movie
        }

        return newMovieLoadResponse(title, url, movieType, movieLinks.joinToString(" ; ")) {
            this.posterUrl = poster
            this.year = year
            this.plot = plot
            this.tags = tags
            this.duration = duration
            this.score = ratingVal?.let { Score.from10(it) }
        }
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
                val resolvedUrl = resolveRedirectIfNeeded(rawUrl)
                if (resolvedUrl.contains("savelinks.me", ignoreCase = true)) {
                    val providerUrls = extractSaveLinks(resolvedUrl)
                    providerUrls.amap { providerUrl ->
                        runCatching {
                            dispatchProviderUrl(providerUrl, resolvedUrl, subtitleCallback, safeCallback)
                        }
                    }
                } else {
                    dispatchProviderUrl(resolvedUrl, rawUrl, subtitleCallback, safeCallback)
                }
            }
        }

        return foundAny
    }

    private suspend fun resolveRedirectIfNeeded(url: String): String {
        if (!url.contains("/links/")) return url
        val resp = app.get(url, allowRedirects = false, cacheTime = 60, timeout = 30, headers = headers)
        val location = resp.headers["Location"]?.trim()
        if (!location.isNullOrEmpty() && location.startsWith("http")) return location

        val doc = resp.document
        return doc.selectFirst("a#link[href], .boton a[href], a.btn[href]")
            ?.attr("href")
            ?.trim()
            ?.takeIf { it.startsWith("http") && !it.contains("cinedoze.me/links/") }
            ?: url
    }

    private suspend fun extractSaveLinks(link: String): List<String> {
        val html = app.get(link, cacheTime = 60, timeout = 30, headers = headers)
        val doc = html.document
        val directLinks = doc.select("ul li a[href], li.py-2 > a[href]")
            .map { it.attr("href").trim() }
            .filter { it.startsWith("http") && !it.contains("savelinks.me/") }
            .distinct()
        if (directLinks.isNotEmpty()) return directLinks

        val input = doc.selectFirst("form.flex > input:nth-child(2)") ?: return emptyList()
        val body = "${input.attr("name")}=${input.attr("value")}".toRequestBody("text/plain".toMediaType())
        val cookieHeader = html.cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
        val unlockDoc = app.post(
            "${link.replace("/view", "")}unlock",
            requestBody = body,
            allowRedirects = true,
            cacheTime = 60,
            timeout = 30,
            headers = mapOf("Cookie" to cookieHeader, "Host" to "savelinks.me")
        ).document
        return unlockDoc.select("li.py-2 > a[href]")
            .map { it.attr("href").trim() }
            .filter { it.startsWith("http") }
            .distinct()
    }

    private suspend fun dispatchProviderUrl(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        when {
            url.contains("gdflix", ignoreCase = true) ->
                GDFlix().getUrl(url, referer, subtitleCallback, callback)

            url.contains("multicloudlinks", ignoreCase = true) ->
                MultiCloudLinks().getUrl(url, referer, subtitleCallback, callback)

            url.contains("gdxfiles", ignoreCase = true) ->
                GDxFiles().getUrl(url, referer, subtitleCallback, callback)

            url.contains("filepress", ignoreCase = true) ->
                filePress(url, subtitleCallback, callback)

            else ->
                loadExtractor(url, referer, subtitleCallback, callback)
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

    private fun extractYear(input: String?): Int? {
        return input?.let {
            parenthesesYearRegex.find(it)?.value?.toIntOrNull()
                ?: plainYearRegex.find(it)?.value?.toIntOrNull()
        }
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

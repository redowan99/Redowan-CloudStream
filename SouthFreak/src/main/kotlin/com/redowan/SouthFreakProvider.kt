package com.redowan

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder

class SouthFreakProvider : MainAPI() {
    override var name = "SouthFreak"
    override var mainUrl = "https://southfreak.app"
    override var lang = "hi"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val mainPage = mainPageOf(
        "/" to "Latest",
        "/category/hindi-dubbed/" to "Hindi Dubbed",
        "/category/tv-movie/" to "Web & TV Series",
        "/category/bengali/" to "Bengali",
        "/category/bollywood/" to "Bollywood",
        "/category/hollywood/" to "Hollywood",
        "/category/dual-audio/" to "Dual Audio",
        "/category/tamil-movie/" to "Tamil",
        "/category/telugu-movie/" to "Telugu",
        "/category/malayalam-movie/" to "Malayalam",
        "/category/kannda-movie/" to "Kannada"
    )

    private val seasonPattern = Regex("""(?i)\bS(?:eason\s*)?(\d{1,2})(?:\s*Ep?(\d+))?\b""")
    private val episodePattern = Regex("""(?i)\b(?:S(\d+)\s*)?Ep?(?:isode)?\s*[-:]?\s*(\d+)\b""")
    private val yearPattern = Regex("""\b(?:19|20)\d{2}\b""")
    private val qualityPattern = Regex("""(?i)\b(2160|1080|720|576|480|360)p\b|\b4K\b""")

    private fun title(raw: String): String {
        val end = seasonPattern.find(raw) ?: yearPattern.findAll(raw).lastOrNull()
        return if (end != null) raw.take(end.range.last + 1)
        else raw.take(qualityPattern.find(raw)?.range?.first ?: raw.length).trim()
    }

    private fun cards(root: Element): List<SearchResponse> =
        root.select("div.thumb figure").mapNotNull { item ->
            val anchor = item.selectFirst("figcaption a[href]") ?: return@mapNotNull null
            val url = anchor.absUrl("href").ifBlank { return@mapNotNull null }
            val raw = anchor.text().ifBlank { return@mapNotNull null }
            val poster = item.selectFirst("img[src]")?.absUrl("src")
            if (seasonPattern.containsMatchIn(raw)) {
                newTvSeriesSearchResponse(title(raw), url) { posterUrl = poster }
            } else {
                newMovieSearchResponse(title(raw), url) { posterUrl = poster }
            }
        }.distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data + if (page > 1) "page/$page/" else ""
        val doc = app.get("$mainUrl$path").document
        return newHomePageResponse(request.name, cards(doc), hasNext = doc.selectFirst("a.next.page-numbers") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        return cards(app.get("$mainUrl/?s=${URLEncoder.encode(query.trim(), "UTF-8")}").document)
    }

    data class Source(val url: String, val label: String)

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        val main = doc.selectFirst("main.page-body") ?: return null
        val raw = doc.selectFirst("h1.page-title .material-text")?.text() ?: return null
        val season = seasonPattern.find(raw)
        val defaultSeason = season?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val groups = linkedMapOf<Pair<Int, Int>, MutableList<Source>>()
        var current = defaultSeason to (season?.groupValues?.get(2)?.toIntOrNull() ?: 1)
        var numbered = false
        for (node in main.select("h2, h3, h4, h5, h6, a[href]")) {
            if (node.tagName() != "a") {
                val match = episodePattern.find(node.text()) ?: continue
                current = (match.groupValues[1].toIntOrNull() ?: defaultSeason) to match.groupValues[2].toInt()
                numbered = true
                continue
            }
            val href = node.absUrl("href")
            if ("/view/" !in href && !href.contains("hubcloud.", true)) continue
            groups.getOrPut(current) { mutableListOf() }.add(Source(href, node.text()))
        }
        if (groups.isEmpty()) return null
        val response = if (season != null || numbered) {
            val episodes = groups.map { (key, sources) ->
                newEpisode(sources.distinctBy { it.url }.toJson(), {
                    this.season = key.first
                    episode = key.second
                    name = if (!numbered && raw.contains("Complete", true)) "Full Season" else "Episode ${key.second}"
                }, false)
            }
            newTvSeriesLoadResponse(title(raw), url, TvType.TvSeries, episodes)
        } else {
            newMovieLoadResponse(title(raw), url, TvType.Movie, groups.values.flatten().distinctBy { it.url }.toJson())
        }
        val info = main.select("p").firstOrNull { it.text().contains("Genres:", true) }
        val fields = info?.wholeText()?.lines()?.filter { ':' in it }?.associate {
            it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
        }.orEmpty()
        return response.apply {
            posterUrl = main.selectFirst(".poster img, img[src]")?.absUrl("src")
            year = yearPattern.findAll(raw).lastOrNull()?.value?.toIntOrNull()
            score = fields["imdb rating"]?.substringBefore('/')?.toDoubleOrNull()?.let { Score.from10(it) }
            tags = fields["genres"]?.split(',')?.map { it.trim() }
            plot = listOfNotNull(
                fields["storyline"],
                fields["language"]?.let { "Language: $it" },
                fields["quality"]?.let { "Quality: $it" },
                fields["stars"]?.let { "Cast: $it" }
            ).joinToString("<br><br>")
            recommendations = doc.selectFirst(".related-wrapper")?.let(::cards)?.filter { it.url != url }
        }
    }

    private suspend fun hubLinks(hub: String, label: String): List<ExtractorLink> {
        val page = app.get(hub, timeout = 10).document
        val next = page.selectFirst("a[href*=gamerxyt.com], a#download[href]")?.absUrl("href")
        val mirrors = if (next.isNullOrBlank()) page else app.get(next, referer = hub, timeout = 10).document
        val resolution = qualityPattern.find(page.title()) ?: qualityPattern.find(label)
        val height = resolution?.groupValues?.get(1)?.toIntOrNull() ?: if (resolution != null) 2160 else 0
        return mirrors.select("a[href]").mapNotNull { anchor ->
            val href = anchor.absUrl("href")
            val (server, stream) = when {
                anchor.text().contains("FSL", true) && href.startsWith("https://") -> "HubCloud FSL" to href
                "pixeldrain." in href && "/u/" in href -> "PixelDrain" to href.replace("/u/", "/api/file/")
                else -> return@mapNotNull null
            }
            newExtractorLink(name, server, stream) { quality = height }
        }.sortedByDescending { it.name.contains("FSL") }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = coroutineScope {
        val sources = AppUtils.parseJson<List<Source>>(data)
        val links = sources.map { source ->
            async {
                val found = mutableListOf<ExtractorLink>()
                try {
                    val mirrors = if ("hubcloud." in source.url) listOf(source.url) else {
                        app.get(source.url, referer = mainUrl, timeout = 10).document
                            .select("a[href^=https]").map { it.absUrl("href") }.distinct()
                    }
                    val hub = mirrors.firstOrNull { "hubcloud." in it }
                    if (hub != null) found.addAll(hubLinks(hub, source.label))
                    if (found.isEmpty()) {
                        mirrors.filter { "streamtape." in it || "doodstream." in it || "gofile.io/" in it }
                            .forEach { loadExtractor(it, source.url, subtitleCallback) { link -> found.add(link) } }
                    }
                } catch (_: IOException) {
                    // A failed quality should not discard other resolutions.
                }
                found
            }
        }.awaitAll().flatten().distinctBy { it.url }
        links.forEach(callback)
        links.isNotEmpty()
    }
}

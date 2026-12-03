package com.redowan

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDubStatus
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.getDurationFromString
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.NiceResponse
import java.net.URLEncoder

class CircleFtpProvider : MainAPI() {
    override var mainUrl = "http://new.circleftp.net"
    private var mainApiUrl = "http://new.circleftp.net:5000"
    private val apiUrl = "http://15.1.1.50:5000"
    override var name = "(BDIX) Circle FTP"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val hasChromecastSupport = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.Cartoon,
        TvType.AsianDrama,
        TvType.Documentary,
        TvType.OVA,
        TvType.Others
    )
    override val mainPage = mainPageOf(
        "80" to "Featured",
        "6" to "English Movies",
        "9" to "English & Foreign TV Series",
        "22" to "Dubbed TV Series",
        "2" to "Hindi Movies",
        "5" to "Hindi TV Serials",
        "238" to "Indian TV Show",
        "7" to "English & Foreign Hindi Dubbed Movies",
        "8" to "Foreign Language Movies",
        "3" to "South Indian Dubbed Movies",
        "4" to "South Indian Movies",
        "1" to "Animation Movies",
        "20" to "Animation Dubbed Movies",
        "21" to "Anime Series",
        "85" to "Documentary",
        "15" to "WWE",
        "251" to "English & Hindi Awards Shows"
    )

    private val firstIntRegex = Regex("^.*?(?=\\D|$)")
    private val numberRegex = Regex("""(\d+)""")
    private val episodeNumRegex = Regex("""(?i)\bE\s*:?\s*0?(\d{1,4})\b""")

    private suspend fun fetchApiJson(endpoint: String, cacheTimeMinutes: Int = 60): NiceResponse {
        val cleanEndpoint = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
        return try {
            app.get(
                "$mainApiUrl$cleanEndpoint",
                verify = false,
                cacheTime = cacheTimeMinutes
            )
        } catch (_: Exception) {
            app.get(
                "$apiUrl$cleanEndpoint",
                verify = false,
                cacheTime = cacheTimeMinutes
            )
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val json = fetchApiJson("/api/posts?categoryExact=${request.data}&page=$page&order=desc&limit=20")
        val pageData = AppUtils.parseJson<PageData>(json.text)
        val home = pageData.posts.mapNotNull { post -> toSearchResult(post) }
        val hasNext = pageData.pagination?.let { it.active < it.pages } ?: (home.size >= 20)
        return newHomePageResponse(request.name, home, hasNext)
    }

    private fun toSearchResult(post: Post): SearchResponse? {
        if (post.type != "singleVideo" && post.type != "series") return null
        val url = "$mainUrl/content/${post.id}"
        val poster = post.imageSm.trim().takeIf { it.isNotEmpty() }?.let { "$mainApiUrl/uploads/$it" }
        val check = post.title.lowercase()
        val quality = getSearchQuality("${post.quality.orEmpty()} $check")
        val isAnime = post.categories.any { it.id == 21 } || "anime" in check

        return if (post.type == "series") {
            if (isAnime) {
                newAnimeSearchResponse(post.title, url, TvType.Anime) {
                    this.posterUrl = poster
                    this.quality = quality
                }
            } else {
                newTvSeriesSearchResponse(post.title, url, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.quality = quality
                }
            }
        } else {
            newAnimeSearchResponse(post.title, url, TvType.Movie) {
                this.posterUrl = poster
                this.quality = quality
                addDubStatus(
                    dubExist = "dubbed" in check || "dual audio" in check || "multi audio" in check,
                    subExist = false
                )
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val json = fetchApiJson("/api/posts?searchTerm=$encoded&order=desc&limit=30", cacheTimeMinutes = 0)
        return AppUtils.parseJson<PageData>(json.text).posts.mapNotNull { post ->
            toSearchResult(post)
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val contentId = url.substringAfter("$mainUrl/content/").trimEnd('/')
        val json = fetchApiJson("/api/posts/$contentId")
        val loadData = AppUtils.parseJson<Data>(json.text)
        val title = loadData.title
        val imageFile = loadData.image.trim().ifEmpty { loadData.imageSm.trim() }
        val poster = imageFile.takeIf { it.isNotEmpty() }?.let { "$apiUrl/uploads/$it" }
        val plot = buildPlot(loadData)
        val year = selectUntilNonInt(loadData.year)
        val tags = loadData.categories
            .mapNotNull { it.name.trim().takeIf(String::isNotEmpty) }
            .distinct()
            .takeIf { it.isNotEmpty() }

        return if (loadData.type == "singleVideo") {
            val movieUrl = json.parsed<Movies>().content ?: ""
            val duration = getDurationFromString(loadData.watchTime)
            newMovieLoadResponse(title, url, TvType.Movie, movieUrl) {
                this.posterUrl = poster
                this.year = year
                this.plot = plot
                this.duration = duration
                this.tags = tags
            }
        } else {
            val tvData = json.parsed<TvSeries>()
            val episodesData = parseEpisodes(tvData)
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodesData) {
                this.posterUrl = poster
                this.year = year
                this.plot = plot
                this.tags = tags
            }
        }
    }

    private fun buildPlot(data: Data): String? {
        return buildList {
            data.quality?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Quality: $it") }
            data.watchTime?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Runtime: $it") }
            data.metaData?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }.joinToString("<br><br>").ifEmpty { null }
    }

    private fun parseEpisodes(tvData: TvSeries): List<Episode> {
        val episodesData = mutableListOf<Episode>()
        tvData.content.forEachIndexed { seasonIdx, season ->
            val seasonNum = numberRegex.find(season.seasonName)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: (seasonIdx + 1)
            season.episodes.forEachIndexed { epIdx, ep ->
                if (ep.link.isBlank()) return@forEachIndexed
                val epNum = episodeNumRegex.find(ep.title)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: (epIdx + 1)
                episodesData.add(
                    newEpisode(ep.link) {
                        this.name = ep.title.trim().takeIf { it.isNotEmpty() }
                        this.season = seasonNum
                        this.episode = epNum
                    }
                )
            }
        }
        return episodesData
    }

    private fun linkToIp(data: String?): String {
        if (data != null) {
            return when {
                "index.circleftp.net" in data -> data.replace("index.circleftp.net", "15.1.4.2")
                "index2.circleftp.net" in data -> data.replace("index2.circleftp.net", "15.1.4.5")
                "index1.circleftp.net" in data -> data.replace("index1.circleftp.net", "15.1.4.9")
                "ftp3.circleftp.net" in data -> data.replace("ftp3.circleftp.net", "15.1.4.7")
                "ftp4.circleftp.net" in data -> data.replace("ftp4.circleftp.net", "15.1.1.5")
                "ftp5.circleftp.net" in data -> data.replace("ftp5.circleftp.net", "15.1.1.15")
                "ftp6.circleftp.net" in data -> data.replace("ftp6.circleftp.net", "15.1.2.3")
                "ftp7.circleftp.net" in data -> data.replace("ftp7.circleftp.net", "15.1.4.8")
                "ftp8.circleftp.net" in data -> data.replace("ftp8.circleftp.net", "15.1.2.2")
                "ftp9.circleftp.net" in data -> data.replace("ftp9.circleftp.net", "15.1.2.12")
                "ftp10.circleftp.net" in data -> data.replace("ftp10.circleftp.net", "15.1.4.3")
                "ftp11.circleftp.net" in data -> data.replace("ftp11.circleftp.net", "15.1.2.6")
                "ftp12.circleftp.net" in data -> data.replace("ftp12.circleftp.net", "15.1.2.1")
                "ftp13.circleftp.net" in data -> data.replace("ftp13.circleftp.net", "15.1.1.18")
                "ftp15.circleftp.net" in data -> data.replace("ftp15.circleftp.net", "15.1.4.12")
                "ftp17.circleftp.net" in data -> data.replace("ftp17.circleftp.net", "15.1.3.8")
                else -> data
            }
        }
        return ""
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val domainLink = data
        val ipLink = linkToIp(data)

        val customHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64)",
            "Connection" to "close",
            "Accept-Encoding" to "identity"
        )

        callback.invoke(
            newExtractorLink(
                source = this.name,
                name = "${this.name} [Domain]",
                url = domainLink
            ) {
                this.headers = customHeaders
            }
        )

        if (ipLink.isNotBlank() && ipLink != domainLink) {
            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name = "${this.name} [Direct IP]",
                    url = ipLink
                ) {
                    this.headers = customHeaders
                }
            )
        }

        return true
    }

    private fun selectUntilNonInt(string: String?): Int? {
        return string?.let { firstIntRegex.find(it)?.value?.toIntOrNull() }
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
}

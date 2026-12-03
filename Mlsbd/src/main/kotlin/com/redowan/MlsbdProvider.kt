package com.redowan

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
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
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit


//suspend fun main() {
//    val providerTester = com.lagradost.cloudstreamtest.ProviderTester(MlsbdProvider())
////    providerTester.testLoadLinks("https://savelinks.me/view/FdfZ1kEO ; ")
//    providerTester.testLoadLinks("https://savelinks.me/view/EwKQsnWG ; ")
////    providerTester.testAll()
////    providerTester.testMainPage(verbose = true)
////    providerTester.testSearch(query = "gun",verbose = true)
////    providerTester.testLoad("https://mlsbd.shop/sentimentaaal-2024-bengali-hdtv-rip-480p-720p-1080p-x264-500mb-1-1gb-2-8gb-download-watch-online/")
//}

class MlsbdProvider : MainAPI() { // all providers must be an instance of MainAPI
    override var mainUrl = "https://mlsbd.co"
    override var name = "Mlsbd"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val mainPage = mainPageOf(
        "" to "Latest Movies",
        "53" to "Bangla Dubbed",
        "70" to "Multi Audio Movies",
        "40" to "TV Series",
        "790" to "Foreign Language Film",
        "13" to "Bollywood Movies",
        "12" to "Bengali Movies",
        "14" to "Hollywood Movies",
        "16" to "Natok & Teleflim",
        "1816" to "UnRated"
    )

    private val categorySlugs = mapOf(
        "53" to "/category/bangla-dubbed/",
        "70" to "/category/dual-audio-movies/",
        "40" to "/category/tv-series/",
        "790" to "/category/foreign-language-film/",
        "13" to "/category/bollywood-movies/",
        "12" to "/category/bangla-movies/",
        "14" to "/category/hollywood-movies/",
        "16" to "/category/natok-teleflim/",
        "1816" to "/category/unrated/"
    )

    private val cacheLock = Any()
    @Volatile
    private var cachedHomePosts: List<WpPost> = emptyList()
    @Volatile
    private var cachedHomeAtMs: Long = 0L
    private var inFlightLatch: CountDownLatch? = null
    private val cachedCategoryPages = ConcurrentHashMap<Int, Pair<Long, List<SearchResponse>>>()
    private val cachedPostsByPath = ConcurrentHashMap<String, WpPost>()

    private val posterImgRegex = Regex("""<img[^>]+src="([^"]+)"""")
    private val wpFields = "_fields=link,title.rendered,categories,content.rendered"
    private val cacheTtlMs = 120_000L

    override val supportedTypes = setOf(
        TvType.NSFW,
        TvType.Movie,
        TvType.TvSeries,
        TvType.AsianDrama,
        TvType.AnimeMovie,
    )
    private val headers =
        mapOf("user-agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Safari/537.36")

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
                    timeout = 30,
                    headers = headers
                ).text
                cachePosts(AppUtils.parseJson<Array<WpPost>>(json).toList())
                    .mapNotNull { wpPostToSearchResponse(it) }
            }
        }.getOrNull()

        if (!wpResults.isNullOrEmpty()) {
            return newHomePageResponse(
                HomePageList(request.name, wpResults, isHorizontalImages = false),
                hasNext = true
            )
        }

        // Fallback to HTML scraping if WP REST API is unavailable or empty
        val path = categorySlugs[request.data] ?: ""
        val url = if (page <= 1) "$mainUrl$path" else "$mainUrl${path}page/$page/"
        val doc = app.get(
            url,
            cacheTime = 60,
            allowRedirects = true,
            timeout = 30,
            headers = headers
        ).document
        val home = doc.select("div.single-post").mapNotNull { post -> toResult(post) }
        return newHomePageResponse(
            HomePageList(request.name, home, isHorizontalImages = true),
            true
        )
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
            "$mainUrl/wp-json/wp/v2/posts?per_page=24&categories=$catId&$wpFields",
            cacheTime = 60,
            timeout = 30,
            headers = headers
        ).text
        val parsed = cachePosts(AppUtils.parseJson<Array<WpPost>>(json).toList())
            .mapNotNull { wpPostToSearchResponse(it) }
        if (parsed.isNotEmpty()) {
            cachedCategoryPages[catId] = System.currentTimeMillis() to parsed
            return parsed
        }
        return fromHome.mapNotNull { wpPostToSearchResponse(it) }
    }

    private suspend fun getOrFetchHomePosts(): List<WpPost> {
        val now = System.currentTimeMillis()
        if (cachedHomePosts.isNotEmpty() && now - cachedHomeAtMs < cacheTtlMs) {
            return cachedHomePosts
        }

        var waitLatch: CountDownLatch? = null
        var ownerLatch: CountDownLatch? = null
        synchronized(cacheLock) {
            val freshNow = System.currentTimeMillis()
            if (cachedHomePosts.isNotEmpty() && freshNow - cachedHomeAtMs < cacheTtlMs) {
                return cachedHomePosts
            }
            if (inFlightLatch != null) {
                waitLatch = inFlightLatch
            } else {
                ownerLatch = CountDownLatch(1)
                inFlightLatch = ownerLatch
            }
        }

        waitLatch?.let {
            it.await(20, TimeUnit.SECONDS)
            return cachedHomePosts
        }

        return try {
            val json = app.get(
                "$mainUrl/wp-json/wp/v2/posts?per_page=100&$wpFields",
                cacheTime = 60,
                timeout = 30,
                headers = headers
            ).text
            val posts = cachePosts(AppUtils.parseJson<Array<WpPost>>(json).toList())
            synchronized(cacheLock) {
                cachedHomePosts = posts
                cachedHomeAtMs = System.currentTimeMillis()
            }
            posts
        } finally {
            synchronized(cacheLock) {
                inFlightLatch = null
            }
            ownerLatch?.countDown()
        }
    }

    private fun normalizePostPath(url: String): String {
        val path = runCatching { URI(url).path }.getOrNull() ?: url
        return path.trim().trimEnd('/').lowercase()
    }

    private fun cachePosts(posts: List<WpPost>): List<WpPost> {
        if (cachedPostsByPath.size > 400) {
            cachedPostsByPath.clear()
        }
        posts.forEach { post ->
            if (post.link.isNotBlank() && post.content.rendered.isNotBlank()) {
                cachedPostsByPath[normalizePostPath(post.link)] = post
            }
        }
        return posts
    }

    private fun wpPostToSearchResponse(post: WpPost): SearchResponse? {
        if (post.link.isBlank()) return null
        val title = Parser.unescapeEntities(post.title.rendered, false).trim()
        if (title.isEmpty()) return null
        val poster = posterImgRegex.find(post.content.rendered)?.groupValues?.getOrNull(1)
        val isNsfw = 1816 in post.categories || title.contains("18+", ignoreCase = true) ||
            title.contains("unrated", ignoreCase = true)
        val tvType = if (isNsfw) TvType.NSFW else TvType.Movie
        return newMovieSearchResponse(title, post.link, tvType) {
            this.posterUrl = poster
        }
    }

    private fun toResult(post: Element): SearchResponse {
        val title = post.select(".post-title").text()
        val url = post.select(".thumb > a").attr("href")
        val isNsfw = title.contains("18+", ignoreCase = true) || title.contains("unrated", ignoreCase = true)
        return newMovieSearchResponse(title, url, if (isNsfw) TvType.NSFW else TvType.Movie) {
            this.posterUrl = post.selectFirst(".thumb img")?.attr("src")
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc =
            app.get("$mainUrl/?s=$encoded", cacheTime = 60, timeout = 30, headers = headers).document
        val searchResponse = doc.select("div.single-post")
        return searchResponse.mapNotNull { post ->
            toResult(post)
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val cachedPost = cachedPostsByPath[normalizePostPath(url)]
        if (cachedPost != null) {
            val doc = Jsoup.parseBodyFragment(cachedPost.content.rendered)
            val fallbackTitle = Parser.unescapeEntities(cachedPost.title.rendered, false).trim()
            val isNsfw = 1816 in cachedPost.categories ||
                fallbackTitle.contains("18+", ignoreCase = true) ||
                fallbackTitle.contains("unrated", ignoreCase = true)
            return buildLoadResponse(url, doc, fallbackTitle, isNsfw)
        }

        val doc = app.get(url, cacheTime = 60, timeout = 30, headers = headers).document
        val fallbackTitle = doc.select(".single-post-title").text()
        val isNsfw = doc.select(".post-meta, .category, h1").text().let {
            it.contains("18+", ignoreCase = true) || it.contains("unrated", ignoreCase = true)
        } || fallbackTitle.contains("18+", ignoreCase = true)
        return buildLoadResponse(url, doc, fallbackTitle, isNsfw)
    }

    private suspend fun buildLoadResponse(
        url: String,
        doc: Document,
        postTitle: String,
        detectedNsfw: Boolean
    ): LoadResponse {
        val title = doc.select(".name").text().ifBlank { postTitle }
        val year = getYearFromString(title)
        val image = doc.select("img.aligncenter").attr("src")
        val plot = listOf(
            formatPlotSection(postTitle),
            formatPlotBlock(doc.select(".misc")),
            formatPlotBlock(doc.select(".details")),
            formatPlotBlock(doc.select(".storyline")),
            formatPlotBlock(doc.select(".production")),
            formatPlotBlock(doc.select(".media"))
        ).filter { it.isNotBlank() }.joinToString("<br><br>")

        val isNsfw = detectedNsfw || title.contains("18+", ignoreCase = true)

        val episodeDivs = doc.select("div.post-section-title.download").reversed()
        when (episodeDivs.size) {
            1 -> {
                val link = collectSectionLinks(episodeDivs[0])
                return newMovieLoadResponse(title, url, if (isNsfw) TvType.NSFW else TvType.Movie, link) {
                    this.posterUrl = image
                    this.year = year
                    this.plot = plot
                    if (isNsfw) this.contentRating = "18+"
                }
            }

            0 -> return newMovieLoadResponse(title, url, if (isNsfw) TvType.NSFW else TvType.Movie, "") {
                this.posterUrl = image
                this.year = year
                this.plot = plot
                if (isNsfw) this.contentRating = "18+"
            }

            else -> {
                val episodesData = mutableListOf<Episode>()
                var episodeNum = 0
                for (episodeDiv in episodeDivs) {
                    val episodeUrl = collectSectionLinks(episodeDiv)
                    if (episodeUrl.isEmpty()) continue

                    episodeNum++
                    val sectionTitle = episodeDiv.text()
                        .removePrefix("Download Now")
                        .trim()
                        .ifEmpty { "Episode $episodeNum" }
                    episodesData.add(
                        newEpisode(episodeUrl) {
                            this.name = sectionTitle
                            this.episode = episodeNum
                        }
                    )
                }
                return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodesData) {
                    this.posterUrl = image
                    this.year = year
                    this.plot = plot
                    if (isNsfw) this.contentRating = "18+"
                }
            }
        }
    }

    private fun formatPlotSection(text: String): String = text.trim()

    private fun formatPlotBlock(elements: org.jsoup.select.Elements): String {
        if (elements.isEmpty()) return ""
        return elements.joinToString("<br>") { el ->
            el.html()
                .split(Regex("""(?i)<br\s*/?>"""))
                .map { Jsoup.parseBodyFragment(it).text().trim() }
                .filter { it.isNotBlank() }
                .joinToString("<br>")
        }.trim()
    }

    private fun collectSectionLinks(sectionDiv: Element): String {
        val urls = mutableListOf<String>()
        var el = sectionDiv.nextElementSibling()
        while (el != null && !el.hasClass("post-section-title")) {
            el.select("a.Dbtn.hd, a.Dbtn.sd, a.Dbtn.hevc").forEach { anchor ->
                if (anchor.hasClass("watch") || anchor.text().contains("Watch Online", ignoreCase = true)) {
                    return@forEach
                }
                val href = anchor.attr("href").trim()
                if (href.isNotEmpty() && href !in urls) {
                    urls.add(href)
                }
            }
            el = el.nextElementSibling()
        }
        return urls.joinToString(" ; ")
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val inputLinks = data.split(" ; ").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        inputLinks.amap { link ->
            runCatching {
                if (link.contains("savelinks", ignoreCase = true)) {
                    val providerUrls = resolveSaveLinks(link)
                    providerUrls.amap { providerUrl ->
                        runCatching {
                            dispatchProviderUrl(providerUrl, link, subtitleCallback, callback)
                        }
                    }
                } else {
                    dispatchProviderUrl(link, mainUrl, subtitleCallback, callback)
                }
            }
        }
        return true
    }

    private suspend fun resolveSaveLinks(link: String): List<String> {
        val html = app.get(
            link,
            cacheTime = 60,
            timeout = 30,
            headers = headers
        )
        val doc = html.document
        val directLinks = doc.select("ul li a[href], li.py-2 > a[href]")
            .map { it.attr("href").trim() }
            .filter { it.startsWith("http") && !it.contains("savelinks.me/") }
            .distinct()
        if (directLinks.isNotEmpty()) return directLinks

        val input = doc.selectFirst("form.flex > input:nth-child(2)") ?: return emptyList()
        val mediaType = "text/plain".toMediaType()
        val body = "${input.attr("name")}=${input.attr("value")}".toRequestBody(mediaType)
        val cookieHeaderValue = html.cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" }
        val unlockDoc = app.post(
            "${link.replace("/view", "")}unlock",
            requestBody = body,
            allowRedirects = true,
            cacheTime = 60,
            timeout = 30,
            headers = mapOf("Cookie" to cookieHeaderValue, "Host" to "savelinks.me")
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
        url: String, subtitleCallback: (SubtitleFile) -> Unit,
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
                val streamWishUrl = app.get(
                    it.url,
                    cacheTime = 60,
                    timeout = 30
                ).document.select("iframe").attr("src")
                if (streamWishUrl.isNotEmpty()) {
                    loadExtractor(streamWishUrl, subtitleCallback, callback)
                }
            }
        }
    }

    /**
     * Extracts a four-digit year from a string, prioritizing years in parentheses and ensuring no word characters follow.
     *
     * Example:
     *
     * "This is (2023) movie" -> 2023
     *
     * "This is 1920x1080p" -> null
     *
     * "This is 2023 movie" -> 2023
     *
     * "This is 1999-2010 TvSeries" -> 1999
     *
     * @param check The input string.
     * @return The year as an integer, or `null` if no match is found.
     */
    private fun getYearFromString(check: String?): Int? {
        return check?.let {
            parenthesesYear.find(it)?.value?.toIntOrNull()
                ?: withoutParenthesesYear.find(it)?.value?.toIntOrNull()
        }
    }

    private val parenthesesYear = "(?<=\\()\\d{4}(?=\\))".toRegex()
    private val withoutParenthesesYear = "(19|20)\\d{2}(?!\\w)".toRegex()

    data class EmbedUrl(
        val `data`: Data = Data()
    )

    data class Data(
        val alternativeSource: List<AlternativeSource> = listOf()
    )

    data class AlternativeSource(
        val url: String = "" // https://v1.sdsp.xyz/embed/movie/811941
    )

    data class WpPost(
        val link: String = "",
        val title: WpRendered = WpRendered(),
        val content: WpRendered = WpRendered(),
        val categories: List<Int> = emptyList()
    )

    data class WpRendered(
        val rendered: String = ""
    )

}
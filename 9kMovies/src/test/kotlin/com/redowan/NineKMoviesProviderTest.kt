package com.redowan

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class NineKMoviesProviderTest {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Before
    fun registerExtractors() {
        listOf(
            UploadFlix(),
            UploadFlixNet(),
            WatchOnlineMom(),
            HubCloud(),
            HubCloudFoo(),
            GDFlix(),
            GDFlixNew10(),
            GDFlixVip(),
            GDFlixCfd2(),
            GDFlixCfd3(),
            GDFlixCfd4(),
            StreamTapeSite(),
            StreamTapeTo(),
            StreamTapeToTld(),
            DoodLi()
        ).forEach { ext ->
            if (extractorApis.none { it.mainUrl == ext.mainUrl }) {
                extractorApis.add(ext)
            }
        }
    }

    @Test
    fun testInfoProviderEndToEnd() = runBlocking {
        val provider = NineKMoviesProvider()
        verifyProviderCategoriesAndPagination(provider)
        verifySearchLoadAndPlayableStreams(
            provider = provider,
            searchQuery = "Machine",
            movieUrl = "https://9kmovies.info/machine-2017-hindi/",
            seriesUrl = "https://9kmovies.info/the-pitt-2026-amzn-hindi-org-s02e15-dual-audio-series/"
        )
    }

    @Test
    fun testOrgProviderEndToEnd() = runBlocking {
        val provider = NineKMoviesOrgProvider()
        verifyProviderCategoriesAndPagination(provider)
        verifySearchLoadAndPlayableStreams(
            provider = provider,
            searchQuery = "Jogi",
            movieUrl = "https://9kmovies.org/jogi-2022-nf-hind/",
            seriesUrl = "https://9kmovies.org/beef-2026-nf-hindi-org-s02ep01-08-dual-audio-series/"
        )
    }

    private suspend fun verifyProviderCategoriesAndPagination(provider: MainAPI) {
        val tester = ProviderTester(provider)
        val pages = tester.testMainPage(verbose = true)

        assertTrue(
            "${provider.name}: Expected all ${provider.mainPage.size} mainPage categories (got ${pages.size})",
            pages.size == provider.mainPage.size
        )

        pages.forEach { page ->
            val list = page.items.firstOrNull()
            assertTrue(
                "${provider.name}: Expected non-empty items for ${list?.name}",
                list != null && list.list.isNotEmpty()
            )
            assertTrue(
                "${provider.name}: Expected at least one posterUrl in ${list!!.name}",
                list.list.any { !it.posterUrl.isNullOrBlank() }
            )
            assertTrue(
                "${provider.name}: Expected no lazy data:image placeholder in ${list.name}",
                list.list.none { it.posterUrl?.startsWith("data:image") == true }
            )
        }

        val samplePoster = pages.first().items.first().list.firstNotNullOf { it.posterUrl }
        val imgReq = Request.Builder().url(samplePoster).header("Referer", "${provider.mainUrl}/").build()
        httpClient.newCall(imgReq).execute().use { resp ->
            assertTrue("${provider.name}: Expected HTTP 200 poster (got ${resp.code})", resp.code == 200)
        }

        val bollywood = provider.mainPage.first { it.name == "Bollywood" }
        val page2 = provider.getMainPage(2, MainPageRequest(bollywood.name, bollywood.data, bollywood.horizontalImages))
        assertTrue("${provider.name}: Expected page 2 items for Bollywood", page2?.items?.any { it.list.isNotEmpty() } == true)
    }

    private suspend fun verifySearchLoadAndPlayableStreams(
        provider: MainAPI,
        searchQuery: String,
        movieUrl: String,
        seriesUrl: String
    ) {
        val tester = ProviderTester(provider)
        assertTrue("${provider.name}: Expected blank search to return empty", provider.search("  ").orEmpty().isEmpty())

        val searchResults = tester.testSearch(searchQuery, verbose = true)
        assertTrue("${provider.name}: Expected search results for '$searchQuery'", searchResults.isNotEmpty())

        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("${provider.name}: Expected MovieLoadResponse", movieLoad is MovieLoadResponse)
        val movie = movieLoad as MovieLoadResponse
        assertTrue("${provider.name}: Expected formatted plot with <br>", movie.plot?.contains("<br>") == true)
        assertTrue("${provider.name}: Expected movie dataUrl", movie.dataUrl.isNotBlank())

        val (links, _) = tester.testLoadLinks(movie.dataUrl, verbose = true)
        assertTrue("${provider.name}: Expected non-empty links for movie", links.isNotEmpty())
        val firstPartyLinks = links.filter {
            it.name.startsWith("UploadFlix") ||
                it.name.startsWith("WatchOnline") ||
                it.name.startsWith("HubCloud") ||
                it.name.startsWith("GDFlix")
        }
        assertTrue(
            "${provider.name}: Expected UploadFlix/WatchOnline/HubCloud/GDFlix stream links",
            firstPartyLinks.isNotEmpty()
        )
        assertTrue(
            "${provider.name}: Expected EVERY emitted first-party link to be ExoPlayer-playable (206 seekable or valid TS HLS)",
            firstPartyLinks.all { isPlayableLink(it) }
        )
        assertTrue(
            "${provider.name}: Expected at least one ExoPlayer-playable stream",
            links.any { isPlayableLink(it) }
        )

        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("${provider.name}: Expected TvSeriesLoadResponse", seriesLoad is TvSeriesLoadResponse)
        val series = seriesLoad as TvSeriesLoadResponse
        assertTrue("${provider.name}: Expected episodes", series.episodes.isNotEmpty())
        assertTrue("${provider.name}: Expected episodes not to set posterUrl", series.episodes.all { it.posterUrl == null })
    }

    private fun isPlayableLink(link: ExtractorLink): Boolean {
        val reqBuilder = Request.Builder().url(link.url)
        link.referer.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Referer", it) }
        link.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        return runCatching {
            if (link.type == ExtractorLinkType.M3U8) {
                val master = httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code != 200) return@use null
                    resp.body.string().takeIf { it.contains("#EXTM3U") }
                } ?: return@runCatching false
                val variantRel = master.lineSequence().map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return@runCatching true
                val variantUrl = java.net.URI(link.url).resolve(variantRel).toString()
                val vReq = Request.Builder().url(variantUrl).apply {
                    link.referer.takeIf { it.isNotBlank() }?.let { header("Referer", it) }
                    link.headers.forEach { (k, v) -> header(k, v) }
                }.build()
                val variant = httpClient.newCall(vReq).execute().use { resp ->
                    if (resp.code != 200) return@use null
                    resp.body.string().takeIf { it.contains("#EXTM3U") }
                } ?: return@runCatching false
                val segRel = variant.lineSequence().map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return@runCatching true
                val segUrl = java.net.URI(variantUrl).resolve(segRel).toString()
                val sReq = Request.Builder().url(segUrl).apply {
                    link.referer.takeIf { it.isNotBlank() }?.let { header("Referer", it) }
                    link.headers.forEach { (k, v) -> header(k, v) }
                }.build()
                httpClient.newCall(sReq).execute().use { resp ->
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    if (resp.code !in listOf(200, 206) || ct.startsWith("image/") || ct.startsWith("text/html")) {
                        return@use false
                    }
                    val first = ByteArray(1)
                    resp.body.byteStream().use { it.read(first) == 1 && first[0] == 0x47.toByte() }
                }
            } else {
                reqBuilder.header("Range", "bytes=64-1023")
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (resp.code != 206 || contentType.startsWith("text/html")) return@use false
                    val buf = ByteArray(16)
                    resp.body.byteStream().use { it.read(buf) > 0 }
                }
            }
        }.getOrDefault(false)
    }
}

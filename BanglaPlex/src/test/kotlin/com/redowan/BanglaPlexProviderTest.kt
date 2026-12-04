package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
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

class BanglaPlexProviderTest {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Before
    fun registerExtractors() {
        listOf(
            PasteUrlExtractor(),
            PasteTotExtractor(),
            StreamHG(),
            StreamHGCom(),
            StreamHGTo(),
            Vibuxer(),
            GDFlix(),
            GDFlixVip(),
            GDFlixNew1(),
            GDFlixNew2(),
            GDFlixNew3(),
            GDFlixNew4(),
            GDFlixNew10(),
            GDFlixDev(),
            GDFlixCfd()
        ).forEach { ext ->
            if (extractorApis.none { it.mainUrl == ext.mainUrl }) {
                extractorApis.add(ext)
            }
        }
    }

    @Test
    fun testAllMainPageCategoriesPostersAndPagination() = runBlocking {
        val provider = BanglaPlexProvider()
        val tester = ProviderTester(provider)
        val pages = tester.testMainPage(verbose = true)

        assertTrue("Expected all ${provider.mainPage.size} categories", pages.size == provider.mainPage.size)
        pages.forEach { page ->
            val list = page.items.firstOrNull()
            assertTrue("Expected non-empty items in ${list?.name}", list != null && list.list.isNotEmpty())
            assertTrue("Expected posterUrls in ${list!!.name}", list.list.all { !it.posterUrl.isNullOrBlank() })

            val firstPoster = list.list.first().posterUrl!!
            httpClient.newCall(Request.Builder().url(firstPoster).build()).execute().use { resp ->
                assertTrue("Expected HTTP 200 poster for ${list.name} (got ${resp.code})", resp.code == 200)
            }
        }

        val webSeriesPage = pages.first { it.items.first().name == "Bengali Web Series" }
        assertTrue(
            "Expected TvSeriesSearchResponse in Bengali Web Series",
            webSeriesPage.items.first().list.any { it is TvSeriesSearchResponse && it.type == TvType.TvSeries }
        )

        val genrePage = provider.mainPage.first { it.name == "Bengali Movies" }
        val page1Urls = pages.first { it.items.first().name == "Bengali Movies" }.items.first().list.map { it.url }.toSet()
        val page2 = provider.getMainPage(2, MainPageRequest(genrePage.name, genrePage.data, genrePage.horizontalImages))
        val page2List = page2.items.firstOrNull()?.list.orEmpty()
        assertTrue("Expected page 2 items", page2List.isNotEmpty())
        assertTrue("Expected page 2 items to differ from page 1", page2List.any { it.url !in page1Urls })
    }

    @Test
    fun testSearchLoadAndStreamsEndToEnd() = runBlocking {
        val provider = BanglaPlexProvider()
        val tester = ProviderTester(provider)

        val searchResults = tester.testSearch("Tandob", verbose = true)
        assertTrue("Expected search results for Tandob", searchResults.isNotEmpty())

        val movieUrl = "${provider.mainUrl}/watch/tandob.html"
        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse", movieLoad is MovieLoadResponse)
        val movie = movieLoad as MovieLoadResponse
        assertTrue("Expected movie dataUrl", movie.dataUrl.isNotBlank())
        assertTrue("Expected movie tags", !movie.tags.isNullOrEmpty())
        assertTrue("Expected formatted movie plot with <br><br>", movie.plot?.contains("<br><br>") == true)

        val (links, _) = tester.testLoadLinks(movie.dataUrl, verbose = true)
        assertTrue("Expected non-empty extracted links", links.isNotEmpty())
        assertTrue("Expected Speed-DL or Cloud R2 link", links.any { it.name.contains("R2") || it.name.contains("Speed-DL") })

        val playableVerified = links.any { link ->
            val reqBuilder = Request.Builder().url(link.url)
            link.referer.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Referer", it) }
            if (link.type == ExtractorLinkType.M3U8) {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    resp.code == 200 && resp.body.string().contains("#EXTM3U")
                }
            } else {
                reqBuilder.header("Range", "bytes=0-1023")
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    resp.code == 206 && resp.body.bytes().isNotEmpty()
                }
            }
        }
        assertTrue("Expected at least one ExoPlayer-playable stream (M3U8 #EXTM3U or HTTP 206 Range)", playableVerified)

        val seriesUrl = "${provider.mainUrl}/watch/chaalchitro-the-ekchala-murders.html"
        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Chaalchitro", seriesLoad is TvSeriesLoadResponse)
        val series = seriesLoad as TvSeriesLoadResponse
        assertTrue("Expected series episodes", series.episodes.isNotEmpty())
        assertTrue("Expected episodes to not set posterUrl", series.episodes.all { it.posterUrl == null })

        val lotrUrl = "${provider.mainUrl}/watch/the-lord-of-the-rings-the-rings-of-power.html"
        val lotrLoad = tester.testLoad(lotrUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Rings of Power", lotrLoad is TvSeriesLoadResponse)
        val lotr = lotrLoad as TvSeriesLoadResponse
        assertTrue("Expected multiple parts/episodes for Rings of Power", lotr.episodes.size >= 2)
        assertTrue("Expected IMDb score > 0", (lotr.score?.toDouble() ?: 0.0) > 0.0)
        assertTrue("Expected actors without duplicates/blank", !lotr.actors.isNullOrEmpty())
    }
}

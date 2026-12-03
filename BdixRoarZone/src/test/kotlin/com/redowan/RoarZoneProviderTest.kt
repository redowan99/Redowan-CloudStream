package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class RoarZoneProviderTest {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Test
    fun testAllMainPageCategoriesPostersAndPagination() = runBlocking {
        val provider = RoarZoneProvider()
        val tester = ProviderTester(provider)
        val pages = tester.testMainPage(verbose = true)

        assertTrue(
            "Expected all ${provider.mainPage.size} mainPage categories (got ${pages.size})",
            pages.size == provider.mainPage.size
        )

        pages.forEach { page ->
            val categoryList = page.items.firstOrNull()
            assertTrue("Expected non-empty category list", categoryList != null && categoryList.list.isNotEmpty())
            val firstPoster = categoryList!!.list.firstNotNullOfOrNull { it.posterUrl }
            assertTrue("Expected at least one posterUrl in ${categoryList.name}", !firstPoster.isNullOrBlank())

            val imgReq = Request.Builder().url(firstPoster!!).build()
            httpClient.newCall(imgReq).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty()
                assertTrue(
                    "Expected HTTP 200 image for ${categoryList.name} poster (got ${resp.code}, $contentType)",
                    resp.code == 200 && contentType.startsWith("image/")
                )
            }
        }

        val seriesPage = pages.first { it.items.first().name == "Trending Series" }
        assertTrue(
            "Expected TvSeriesSearchResponse items in Trending Series",
            seriesPage.items.first().list.any { it is TvSeriesSearchResponse && it.type == TvType.TvSeries }
        )

        val moviePage = pages.first { it.items.first().name == "Trending Movies" }
        assertTrue(
            "Expected MovieSearchResponse items in Trending Movies",
            moviePage.items.first().list.any { it is MovieSearchResponse && it.type == TvType.Movie }
        )

        val englishMovies = provider.mainPage.first { it.name == "English Movies" }
        val page2 = provider.getMainPage(
            2,
            MainPageRequest(englishMovies.name, englishMovies.data, englishMovies.horizontalImages)
        )
        assertTrue("Expected page 2 of English Movies to return items", page2.items.any { it.list.isNotEmpty() })
    }

    @Test
    fun testSearchLoadMovieSeriesAndStreamsEndToEnd() = runBlocking {
        val provider = RoarZoneProvider()
        val tester = ProviderTester(provider)

        assertTrue("Expected blank query to return empty list", provider.search("   ").isEmpty())

        val searchResults = tester.testSearch(query = "Stranger Things", verbose = true)
        assertTrue("Expected non-empty search results", searchResults.isNotEmpty())
        val seriesItem = searchResults.first { it is TvSeriesSearchResponse }

        val seriesLoad = tester.testLoad(seriesItem.url, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse", seriesLoad is TvSeriesLoadResponse)
        val series = seriesLoad as TvSeriesLoadResponse
        assertTrue("Expected series episodes", series.episodes.isNotEmpty())
        assertTrue("Expected episodes to have non-blank names", series.episodes.all { !it.name.isNullOrBlank() })
        assertTrue("Expected episodes not to populate posterUrl", series.episodes.all { it.posterUrl == null })
        assertTrue("Expected formatted series plot", !series.plot.isNullOrBlank())
        assertTrue("Expected series trailers", series.trailers.isNotEmpty())
        assertTrue("Expected https series trailer URLs", series.trailers.all { it.extractorUrl.startsWith("https://") })

        val firstEp = series.episodes.first()
        val (epLinks, epSubs) = tester.testLoadLinks(firstEp.data, verbose = true)
        assertTrue("Expected non-empty episode links", epLinks.isNotEmpty())

        val epDirect = epLinks.first { it.type == ExtractorLinkType.VIDEO }
        val epHls = epLinks.first { it.type == ExtractorLinkType.M3U8 }
        verifyDirectRangeStream(epDirect.url)
        verifyHlsPlaylist(epHls.url)

        if (epSubs.isNotEmpty()) {
            val subReq = Request.Builder().url(epSubs.first().url).build()
            httpClient.newCall(subReq).execute().use { resp ->
                assertTrue("Expected HTTP 200 on subtitle (got ${resp.code})", resp.code == 200)
                assertTrue("Expected non-empty subtitle body", resp.body.string().isNotBlank())
            }
        }

        val movieSearch = tester.testSearch(query = "The Man with the Bag", verbose = true)
        val movieItem = movieSearch.first { it is MovieSearchResponse }
        val movieLoad = tester.testLoad(movieItem.url, verbose = true)
        assertTrue("Expected MovieLoadResponse", movieLoad is MovieLoadResponse)
        val movie = movieLoad as MovieLoadResponse
        assertTrue("Expected movie tags", !movie.tags.isNullOrEmpty())
        assertTrue("Expected movie duration > 0", (movie.duration ?: 0) > 0)
        assertTrue("Expected formatted movie plot with <br><br>", movie.plot?.contains("<br><br>") == true)
        assertTrue("Expected movie trailers", movie.trailers.isNotEmpty())
        assertTrue("Expected https movie trailer URLs", movie.trailers.all { it.extractorUrl.startsWith("https://") })

        val (movieLinks, _) = tester.testLoadLinks(movie.dataUrl, verbose = true)
        assertTrue("Expected non-empty movie links", movieLinks.isNotEmpty())
        val movieDirect = movieLinks.first { it.type == ExtractorLinkType.VIDEO }
        val movieHls = movieLinks.first { it.type == ExtractorLinkType.M3U8 }
        verifyDirectRangeStream(movieDirect.url)
        verifyHlsPlaylist(movieHls.url)
    }

    private fun verifyDirectRangeStream(url: String) {
        val req = Request.Builder().url(url).header("Range", "bytes=0-1023").build()
        httpClient.newCall(req).execute().use { resp ->
            assertTrue(
                "Expected HTTP 206 Partial Content on direct stream (got ${resp.code}) for $url",
                resp.code == 206
            )
            assertTrue("Expected non-empty range bytes", resp.body.bytes().isNotEmpty())
        }
    }

    private fun verifyHlsPlaylist(url: String) {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            assertTrue("Expected HTTP 200 on HLS playlist (got ${resp.code})", resp.code == 200)
            assertTrue("Expected #EXTM3U in HLS playlist", body.contains("#EXTM3U"))
        }
    }
}

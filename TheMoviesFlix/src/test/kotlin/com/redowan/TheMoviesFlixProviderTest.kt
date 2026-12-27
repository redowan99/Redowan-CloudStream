package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TheMoviesFlixProviderTest {
    private val client = OkHttpClient()

    @Test
    fun testMobileJsrMoviePlayback() = runBlocking {
        val provider = TheMoviesFlixProvider()
        val tester = ProviderTester(provider)
        val url = "${provider.mainUrl}/russian-girl-monica-kabir-part-3-2026-unrated-hindi-hot-short-film-720p-hdrip/"
        val movie = tester.testLoad(url) as MovieLoadResponse
        assertEquals("https://mobilejsr.me/view/4XLBNmrZrq", movie.dataUrl)
        val links = tester.testLoadLinks(movie.dataUrl).first
        println("Movie sources: ${links.map { it.name }}")
        val link = links.first { it.source == "StreamTape" }
        val request = Request.Builder().url(link.url)
            .header("Referer", link.referer).header("Range", "bytes=1000-1015").build()
        client.newCall(request).execute().use {
            assertEquals(206, it.code)
            assertTrue(it.header("Content-Type").orEmpty().startsWith("video/"))
            assertTrue(it.header("Content-Range").orEmpty().startsWith("bytes 1000-1015/"))
            assertEquals(16, it.body.bytes().size)
        }
    }

    @Test
    fun testMainPageCategoriesAndPagination() = runBlocking {
        val provider = TheMoviesFlixProvider()
        val tester = ProviderTester(provider)
        val pages = tester.testMainPage(verbose = true)

        assertTrue("Expected all ${provider.mainPage.size} mainPage categories", pages.size == provider.mainPage.size)
        assertTrue(
            "Expected every mainPage category to return items with posterUrl",
            pages.all { page ->
                page.items.any { list ->
                    list.list.isNotEmpty() && list.list.all { !it.posterUrl.isNullOrBlank() }
                }
            }
        )

        val firstPageData = provider.mainPage.first()
        val page2 = provider.getMainPage(2, MainPageRequest(firstPageData.name, firstPageData.data, firstPageData.horizontalImages))
        assertTrue("Expected page 2 to return items", page2.items.any { it.list.isNotEmpty() })
    }

    @Test
    fun testSearchMovieSeriesAndLinksEndToEnd() = runBlocking {
        val provider = TheMoviesFlixProvider()
        val tester = ProviderTester(provider)

        val searchResults = tester.testSearch(query = "Marshals", verbose = true)
        assertTrue("Expected search results for Marshals", searchResults.isNotEmpty())

        val seriesUrl = "${provider.mainUrl}/marshals-2026-hindi-org-s02e01-08-dual-audio-series-hdrip-1080p-720p-480p-esubs/"
        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Marshals", seriesLoad is TvSeriesLoadResponse)
        val episodes = (seriesLoad as TvSeriesLoadResponse).episodes
        assertTrue("Expected non-empty episodes for Marshals", episodes.isNotEmpty())
        assertTrue("Expected episodes to not set posterUrl", episodes.all { it.posterUrl == null })

        val (epLinks, _) = tester.testLoadLinks(episodes.first().data, verbose = true)
        assertTrue("Expected non-empty links for series episode", epLinks.isNotEmpty())

        val packUrl = "${provider.mainUrl}/kiska-kasoor-2026-amzn-hindi-org-s01e01-15-web-series-hdrip-720p-480p-esubs/"
        val packLoad = tester.testLoad(packUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Kiska Kasoor", packLoad is TvSeriesLoadResponse)
        val packEpisodes = (packLoad as TvSeriesLoadResponse).episodes
        assertTrue("Expected season pack episode", packEpisodes.isNotEmpty())

        val movieUrl = "${provider.mainUrl}/operation-kabul-2026-hindi-full-dubbed-full-movie-hdrip-1080p-720p-480p/"
        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse for Operation Kabul", movieLoad is MovieLoadResponse)
        val (movieLinks, _) = tester.testLoadLinks((movieLoad as MovieLoadResponse).dataUrl, verbose = true)
        assertTrue("Expected non-empty links for Operation Kabul", movieLinks.isNotEmpty())
    }
}

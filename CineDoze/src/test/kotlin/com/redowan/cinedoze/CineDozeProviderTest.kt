package com.redowan.cinedoze

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class CineDozeProviderTest {
    @Test
    fun testMainPageCategoriesAndPagination() = runBlocking {
        val provider = CineDozeProvider()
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
        assertTrue("Expected page 2 of Latest to return items", page2.items.any { it.list.isNotEmpty() })
    }

    @Test
    fun testSearchMovieAndSeriesEndToEnd() = runBlocking {
        val provider = CineDozeProvider()
        val tester = ProviderTester(provider)

        val searchResults = tester.testSearch(query = "Marshals", verbose = true)
        assertTrue("Expected search results for Marshals", searchResults.isNotEmpty())

        val seriesUrl = "https://cinedoze.me/movies/marshals-2026-s02-dual-audio-hindi-org-english-hotstar/"
        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Marshals", seriesLoad is TvSeriesLoadResponse)
        val episodes = (seriesLoad as TvSeriesLoadResponse).episodes
        assertTrue("Expected non-empty episodes for Marshals", episodes.isNotEmpty())
        assertTrue("Expected episodes to not set posterUrl", episodes.all { it.posterUrl == null })

        val (epLinks, _) = tester.testLoadLinks(episodes.first().data, verbose = true)
        assertTrue("Expected non-empty links for first episode", epLinks.isNotEmpty())

        val movieUrl = "https://cinedoze.me/movies/in-a-holidaze-2026-dual-audio-hindi-org-english-netflix/"
        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse for In a Holidaze", movieLoad is MovieLoadResponse)
        val (movieLinks, _) = tester.testLoadLinks((movieLoad as MovieLoadResponse).dataUrl, verbose = true)
        assertTrue("Expected non-empty links for In a Holidaze movie", movieLinks.isNotEmpty())
    }
}

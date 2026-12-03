package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class MoviPKProviderTest {
    @Test
    fun testMainPageCategoriesAndPagination() = runBlocking {
        val provider = MoviPKProvider()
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
        val provider = MoviPKProvider()
        val tester = ProviderTester(provider)

        val searchResults = tester.testSearch(query = "Bachhon", verbose = true)
        assertTrue("Expected search results for Bachhon", searchResults.isNotEmpty())

        val seriesUrl = "https://www.movi.pk/hello-bachhon-2026-hindi-season-1-complete/"
        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Hello Bachhon", seriesLoad is TvSeriesLoadResponse)
        val episodes = (seriesLoad as TvSeriesLoadResponse).episodes
        assertTrue("Expected 5 episodes for Hello Bachhon", episodes.size == 5)
        assertTrue("Expected episodes to not set posterUrl", episodes.all { it.posterUrl == null })

        val movieUrl = "https://www.movi.pk/dont-move-2026-hindi-dubbed/"
        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse for Dont Move", movieLoad is MovieLoadResponse)
        val (movieLinks, _) = tester.testLoadLinks((movieLoad as MovieLoadResponse).dataUrl, verbose = true)
        assertTrue("Expected non-empty links for Dont Move", movieLinks.isNotEmpty())
    }
}

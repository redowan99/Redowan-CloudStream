package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class EmwBDProviderTest {
    @Test
    fun testMainPageCategoriesAndPagination() = runBlocking {
        val provider = EmwBDProvider()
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
        val provider = EmwBDProvider()
        val tester = ProviderTester(provider)

        val searchResults = tester.testSearch(query = "Bachelor Point", verbose = true)
        assertTrue("Expected search results for Bachelor Point", searchResults.isNotEmpty())

        val seriesUrl = "https://www.emwbd.site/bachelor-point-2026-s05-ep-135-140-complete-bengali-bongobd/"
        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse for Bachelor Point", seriesLoad is TvSeriesLoadResponse)
        val episodes = (seriesLoad as TvSeriesLoadResponse).episodes
        assertTrue("Expected multiple episodes for Bachelor Point", episodes.size >= 6)
        assertTrue("Expected episodes to not set posterUrl", episodes.all { it.posterUrl == null })

        val (epLinks, _) = tester.testLoadLinks(episodes.first().data, verbose = true)
        assertTrue("Expected non-empty links for series episode", epLinks.isNotEmpty())

        val movieUrl = "https://www.emwbd.site/hope-2026-hdtc-with-bangla-subtitle/"
        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse for Hope", movieLoad is MovieLoadResponse)
        val (movieLinks, _) = tester.testLoadLinks((movieLoad as MovieLoadResponse).dataUrl, verbose = true)
        assertTrue("Expected non-empty links for Hope", movieLinks.isNotEmpty())

        val iconManUrl = "https://www.emwbd.site/icon-man-2022-bangla-hd-esub/"
        val iconManLoad = tester.testLoad(iconManUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse for Icon Man 2022", iconManLoad is MovieLoadResponse)
        val (iconManLinks, _) = tester.testLoadLinks((iconManLoad as MovieLoadResponse).dataUrl, verbose = true)
        assertTrue("Expected non-empty links for Icon Man 2022", iconManLinks.isNotEmpty())
    }
}

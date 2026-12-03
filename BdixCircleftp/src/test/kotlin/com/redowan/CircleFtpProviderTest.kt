package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class CircleFtpProviderTest {
    @Test
    fun testMainPageCategoriesAndPagination() = runBlocking {
        val provider = CircleFtpProvider()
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

        val seriesPage = pages.first { it.items.first().name == "English & Foreign TV Series" }
        assertTrue(
            "Expected series search responses for TV series category",
            seriesPage.items.first().list.any { it is TvSeriesSearchResponse && it.type == TvType.TvSeries }
        )

        val firstPageData = provider.mainPage.first()
        val page2 = provider.getMainPage(2, MainPageRequest(firstPageData.name, firstPageData.data, firstPageData.horizontalImages))
        assertTrue("Expected page 2 to return items", page2.items.any { it.list.isNotEmpty() })
    }

    @Test
    fun testSearchLoadMovieSeriesAndStreamsEndToEnd() = runBlocking {
        val provider = CircleFtpProvider()
        val tester = ProviderTester(provider)

        assertTrue("Expected blank query to return empty list", provider.search("   ").isEmpty())

        val searchResults = tester.testSearch(query = "Discovery Of Witches", verbose = true)
        assertTrue("Expected URL-encoded multi-word search results", searchResults.isNotEmpty())

        val seriesUrl = "${provider.mainUrl}/content/86584"
        val seriesLoad = tester.testLoad(seriesUrl, verbose = true)
        assertTrue("Expected TvSeriesLoadResponse", seriesLoad is TvSeriesLoadResponse)
        val series = seriesLoad as TvSeriesLoadResponse
        assertTrue("Expected tags from categories", !series.tags.isNullOrEmpty())
        assertTrue("Expected formatted plot with <br><br>", series.plot?.contains("<br><br>") == true)
        assertTrue("Expected multiple seasons", series.episodes.mapNotNull { it.season }.distinct().size >= 3)
        assertTrue("Expected non-blank episode names", series.episodes.all { !it.name.isNullOrBlank() })
        assertTrue("Expected episodes to not set posterUrl", series.episodes.all { it.posterUrl == null })

        val (epLinks, _) = tester.testLoadLinks(series.episodes.first().data, verbose = true)
        assertTrue("Expected non-empty episode links", epLinks.isNotEmpty())

        val movieUrl = "${provider.mainUrl}/content/106546"
        val movieLoad = tester.testLoad(movieUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse", movieLoad is MovieLoadResponse)
        val movie = movieLoad as MovieLoadResponse
        assertTrue("Expected movie tags", !movie.tags.isNullOrEmpty())
        assertTrue("Expected movie duration", (movie.duration ?: 0) > 0)
        assertTrue("Expected movie year 1989", movie.year == 1989)

        val (movieLinks, _) = tester.testLoadLinks(movie.dataUrl, verbose = true)
        assertTrue("Expected non-empty movie links", movieLinks.isNotEmpty())

        val domainLink = movieLinks.first()
        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(domainLink.url).header("Range", "bytes=0-1023").build()
        client.newCall(req).execute().use { resp ->
            assertTrue("Expected HTTP 200/206 on CircleFTP domain stream (got ${resp.code})", resp.code in 200..206)
            assertTrue("Expected non-empty video bytes", resp.body.bytes().isNotEmpty())
        }
    }
}

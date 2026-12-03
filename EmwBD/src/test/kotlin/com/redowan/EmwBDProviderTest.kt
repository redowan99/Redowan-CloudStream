package com.redowan

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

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

        // Verify ExoPlayer stream readiness: Range 206 + MKV EBML magic or valid HLS playlist
        val pixeldrainLink = iconManLinks.firstOrNull { it.name.contains("Pixeldrain", ignoreCase = true) }
        assertTrue("Expected Pixeldrain HTTP 206 seekable mirror for Icon Man 2022", pixeldrainLink != null)
        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
        val pdReq = Request.Builder().url(pixeldrainLink!!.url).header("Range", "bytes=0-1023").build()
        client.newCall(pdReq).execute().use { resp ->
            val bytes = resp.body.bytes()
            val isMkv = bytes.size >= 4 &&
                bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
            assertTrue("Expected HTTP 206 from Pixeldrain (got ${resp.code})", resp.code == 206)
            assertTrue("Expected valid MKV EBML header from Pixeldrain", isMkv)
        }

        val sagaUrl = "https://www.emwbd.site/saga-of-love-2026-hindi-hd-amzn-esub/"
        val sagaLoad = tester.testLoad(sagaUrl, verbose = true)
        assertTrue("Expected MovieLoadResponse for Saga of Love", sagaLoad is MovieLoadResponse)
        val (sagaLinks, _) = tester.testLoadLinks((sagaLoad as MovieLoadResponse).dataUrl, verbose = true)
        assertTrue("Expected non-empty links for Saga of Love", sagaLinks.isNotEmpty())

        val icebladeEp = "https://ecloud.my.id/stream?id=576ad5e64dbbbee8a4a5d879&embed=true"
        val (icebladeLinks, _) = tester.testLoadLinks(icebladeEp, verbose = true)
        assertTrue("Expected non-empty links for Iceblade Sorcerer", icebladeLinks.isNotEmpty())
    }
}

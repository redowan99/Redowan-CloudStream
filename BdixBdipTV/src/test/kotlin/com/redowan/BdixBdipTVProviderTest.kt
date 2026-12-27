package com.redowan

import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BdixBdipTVProviderTest {
    @Test fun bdipTV() = verify(BdixBdipTVProvider())
    @Test fun iptvidn() = verify(BdixIptvidnProvider())

    private fun verify(provider: BdixBdipTVProvider) = runBlocking {
        val tester = ProviderTester(provider)
        val pages = tester.testMainPage(verbose = true)
        assertEquals(provider.mainPage.size, pages.size)
        val listings = app.get(provider.mainUrl).document
        val search = tester.testSearch("")
        var playableRows = 0
        for ((index, page) in pages.withIndex()) {
            val row = page.items.single()
            val category = provider.mainPage[index]
            assertEquals(category.name, row.name)
            val anchor = requireNotNull(listings.selectFirst("div.item.${category.data} a[onclick]"))
            val stream = anchor.attr("onclick").substringAfter("stream=").substringBefore("'")
            val listed = search.first { it.name == stream.replace('-', ' ').replace('_', ' ') }
            val first = row.list.firstOrNull() ?: listed
            val image = app.get(requireNotNull(first.posterUrl), headers = mapOf("Connection" to "close"))
            assertTrue(row.name, image.isSuccessful && image.headers["Content-Type"]?.startsWith("image/") == true)
            val episodes = (tester.testLoad(first.url) as TvSeriesLoadResponse).episodes
            assertEquals(search.size, episodes.size)
            if (index == 0) println("${provider.name}: ${episodes.size} channel episodes")
            assertEquals(search.size, episodes.distinctBy { it.data }.size)
            assertTrue(episodes.none { it.data.startsWith("http") })
            val start = search.indexOfFirst { it.url == first.url }
            assertTrue(start >= 0)
            assertEquals((search.drop(start) + search.take(start)).map { it.name }, episodes.map { it.name })
            assertEquals((1..episodes.size).toList(), episodes.map { it.episode })
            if (row.list.isEmpty()) continue
            playableRows++
            val link = tester.testLoadLinks(episodes.first().data).first.single()
            val playlist = app.get(link.url, referer = link.referer)
            assertTrue(row.name, playlist.isSuccessful && playlist.text.startsWith("#EXTM3U"))
        }
        assertTrue(playableRows > 0)
        assertTrue(tester.testSearch("star sports").isNotEmpty())
    }
}

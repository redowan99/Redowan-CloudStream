package com.redowan

import com.lagradost.cloudstream3.LiveStreamLoadResponse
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
            val image = app.get(requireNotNull(first.posterUrl))
            assertTrue(row.name, image.isSuccessful && image.headers["Content-Type"]?.startsWith("image/") == true)
            if (row.list.isEmpty()) {
                // Live events and whole categories can go offline. Check a listing with the longer playback timeout.
                assertEquals(row.name, null, tester.testLoad(listed.url))
                continue
            }
            playableRows++
            val channel = tester.testLoad(first.url) as LiveStreamLoadResponse
            val link = tester.testLoadLinks(channel.dataUrl).first.single()
            val playlist = app.get(link.url, referer = link.referer)
            assertTrue(row.name, playlist.isSuccessful && playlist.text.startsWith("#EXTM3U"))
        }
        assertTrue(playableRows > 0)
        assertTrue(tester.testSearch("star sports").isNotEmpty())
    }
}

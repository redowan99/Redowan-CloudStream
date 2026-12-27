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
            val series = tester.testLoad(first.url) as TvSeriesLoadResponse
            val episodes = series.episodes
            assertEquals(search.size, episodes.size)
            if (index == 0) println("${provider.name}: ${episodes.size} channel episodes")
            assertEquals(search.size, episodes.distinctBy { it.data }.size)
            assertTrue(episodes.none { it.data.startsWith("http") })
            val seasons = requireNotNull(series.seasonNames)
            assertEquals(category.name, seasons.first().name)
            assertEquals(first.name, episodes.first().name)
            assertEquals(1, episodes.first().season)
            assertEquals(provider.mainPage.size, seasons.size)
            for (group in provider.mainPage) {
                val season = seasons.single { it.name == group.name }
                val members = episodes.filter { it.season == season.season }
                val expected = listings.select("div.item.${group.data} a[onclick]").map {
                    it.attr("onclick").substringAfter("stream=").substringBefore("'")
                }
                assertEquals(expected.toSet(), members.map { it.data }.toSet())
                assertEquals((1..members.size).toList(), members.map { it.episode })
            }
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

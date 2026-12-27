package com.redowan

import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstreamtest.ProviderTester
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class BdixBdipTVProviderTest {
    @Test fun bdipTV() = verify(BdixBdipTVProvider())
    @Test fun iptvidn() = verify(BdixIptvidnProvider())

    @Test fun onlyWorkingChannelsAreSharedAcrossConcurrentRequests() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val provider = BdixBdipTVProvider().apply { mainUrl = "http://127.0.0.1:${server.address.port}" }
        val requests = AtomicInteger()
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            val body = when (exchange.requestURI.path) {
                "/" -> listOf("sports" to "OK", "sports" to "OFF", "news" to "DOWN").joinToString("") { (group, id) ->
                    """<div class="item $group"><a onclick="play.php?stream=$id'"><img src="logo.jpg"></a></div>"""
                }
                "/play.php" -> """<iframe src="/${exchange.requestURI.query.substringAfter('=')}/embed.html"></iframe>"""
                "/OK/index.fmp4.m3u8" -> "#EXTM3U\n#EXTINF:4,\nsegment.ts"
                else -> "<html>Unavailable</html>"
            }.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val tester = ProviderTester(provider)
            val homepage = async { tester.testMainPage() }
            val selected = tester.testSearch("").single()
            assertEquals("OK", selected.name)
            assertEquals(1, homepage.await().sumOf { it.items.single().list.size })
            val count = requests.get()
            repeat(2) {
                val series = tester.testLoad(selected.url) as TvSeriesLoadResponse
                assertEquals("Sports", series.seasonNames?.single()?.name)
                assertEquals("OK", series.episodes.single().data)
                assertEquals(1, tester.testLoadLinks("OK").first.size)
                assertEquals(null, tester.testLoad("logo.jpg ; OFF ; OFF"))
                tester.testMainPage()
                assertEquals(count, requests.get())
            }
        } finally {
            server.stop(0)
        }
    }

    private fun verify(provider: BdixBdipTVProvider) = runBlocking {
        val tester = ProviderTester(provider)
        val pages = tester.testMainPage(verbose = true)
        assertEquals(provider.mainPage.size, pages.size)
        val rows = pages.map { it.items.single() }.filter { it.list.isNotEmpty() }
        val search = tester.testSearch("")
        assertTrue(rows.isNotEmpty())
        assertEquals(rows.flatMap { it.list }.map { it.url }.toSet(), search.map { it.url }.toSet())
        println("${provider.name}: ${search.size} verified channels in ${rows.size} seasons")
        for ((index, page) in pages.withIndex()) {
            val row = page.items.single()
            val category = provider.mainPage[index]
            assertEquals(category.name, row.name)
            val first = row.list.firstOrNull() ?: continue
            val image = app.get(requireNotNull(first.posterUrl), headers = mapOf("Connection" to "close"))
            assertTrue(row.name, image.isSuccessful && image.headers["Content-Type"]?.startsWith("image/") == true)
            val series = tester.testLoad(first.url) as TvSeriesLoadResponse
            val episodes = series.episodes
            assertEquals(search.size, episodes.size)
            assertEquals(search.size, episodes.distinctBy { it.data }.size)
            assertTrue(episodes.none { it.data.startsWith("http") })
            val seasons = requireNotNull(series.seasonNames)
            assertEquals(category.name, seasons.first().name)
            assertEquals(first.name, episodes.first().name)
            assertEquals(1, episodes.first().season)
            assertEquals(rows.size, seasons.size)
            for (group in rows) {
                val season = seasons.single { it.name == group.name }
                val members = episodes.filter { it.season == season.season }
                assertEquals(group.list.map { it.name }.toSet(), members.map { it.name }.toSet())
                assertEquals((1..members.size).toList(), members.map { it.episode })
            }
            val link = tester.testLoadLinks(episodes.first().data).first.single()
            val playlist = app.get(link.url, referer = link.referer)
            assertTrue(row.name, playlist.isSuccessful && playlist.text.startsWith("#EXTM3U"))
        }
        assertTrue(tester.testSearch(search.first().name).isNotEmpty())
    }
}

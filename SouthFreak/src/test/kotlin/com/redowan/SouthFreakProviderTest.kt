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

class SouthFreakProviderTest {
    private val provider = SouthFreakProvider()
    private val tester = ProviderTester(provider)
    private val client = OkHttpClient()

    @Test fun categoriesAndPagination() = runBlocking {
        val pages = tester.testMainPage(verbose = true)
        assertEquals(provider.mainPage.size, pages.size)
        for ((index, page) in pages.withIndex()) {
            val row = page.items.single()
            assertEquals(provider.mainPage[index].name, row.name)
            assertTrue(row.name, row.list.isNotEmpty())
            assertTrue(row.name, row.list.all { it.posterUrl?.startsWith("https://") == true })
            val image = Request.Builder().url(requireNotNull(row.list.first().posterUrl)).build()
            client.newCall(image).execute().use {
                assertTrue("${row.name} poster: ${it.code}", it.isSuccessful && it.header("Content-Type").orEmpty().startsWith("image/"))
            }
        }
        val latest = provider.mainPage.first()
        val page2 = provider.getMainPage(2, MainPageRequest(latest.name, latest.data, latest.horizontalImages))
        assertTrue(page2.items.single().list.any { it.url !in pages.first().items.single().list.map { card -> card.url } })
    }

    @Test fun movie() = runBlocking {
        val result = tester.testSearch("Vrushakarma").first { "Vrushakarma" in it.name }
        val movie = tester.testLoad(result.url) as MovieLoadResponse
        assertEquals(2026, movie.year)
        assertTrue(!movie.plot.isNullOrBlank())
        assertTrue(!movie.tags.isNullOrEmpty())
        verifyVideo(movie.dataUrl)
    }

    @Test fun individualEpisodes() = runBlocking {
        val result = tester.testSearch("Dark 2019").first { it.name.contains("Dark 2019 S02", true) }
        val show = tester.testLoad(result.url) as TvSeriesLoadResponse
        assertTrue(show.episodes.size >= 2)
        assertTrue(show.episodes.all { it.season == 2 })
        assertEquals((1..show.episodes.size).toList(), show.episodes.map { it.episode })
        assertEquals(show.episodes.size, show.episodes.distinctBy { it.data }.size)
        verifyVideo(show.episodes.first().data)
    }

    @Test fun completeSeasonFile() = runBlocking {
        val show = tester.testLoad("${provider.mainUrl}/uppercut-2026-s01/") as TvSeriesLoadResponse
        val episode = show.episodes.single()
        assertEquals("Full Season", episode.name)
        verifyVideo(episode.data)
    }

    private suspend fun verifyVideo(data: String) {
        val links = tester.testLoadLinks(data).first
        assertTrue(links.isNotEmpty())
        for (link in links) {
            val request = Request.Builder().url(link.url).header("Range", "bytes=1000-1015").build()
            client.newCall(request).execute().use { response ->
                val label = "${link.name} ${link.quality}p"
                println("$label: ${response.code}, ${response.header("Content-Range")}")
                assertEquals(label, 206, response.code)
                assertTrue(label, response.header("Content-Range").orEmpty().startsWith("bytes 1000-1015/"))
                assertEquals(16, response.body.bytes().size)
            }
        }
    }
}

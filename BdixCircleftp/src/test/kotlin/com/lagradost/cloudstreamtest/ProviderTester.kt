package com.lagradost.cloudstreamtest

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink

class ProviderTester(private val api: MainAPI) {
    suspend fun testMainPage(verbose: Boolean = false): List<HomePageResponse> {
        val results = mutableListOf<HomePageResponse>()
        api.mainPage.forEachIndexed { index, data ->
            val t0 = System.currentTimeMillis()
            val req = MainPageRequest(data.name, data.data, data.horizontalImages)
            val res = api.getMainPage(1, req)
            val dt = System.currentTimeMillis() - t0
            if (verbose) {
                val counts = res?.items?.joinToString { "${it.name}:${it.list.size}" } ?: "null"
                println("[MainPage #${index + 1}] ${data.name} (${data.data}) -> ${dt}ms [$counts]")
            }
            if (res != null) results.add(res)
        }
        return results
    }

    suspend fun testSearch(query: String, verbose: Boolean = false): List<SearchResponse> {
        val t0 = System.currentTimeMillis()
        val res = api.search(query) ?: emptyList()
        if (verbose) {
            println("[Search] '$query' -> ${res.size} results in ${System.currentTimeMillis() - t0}ms")
        }
        return res
    }

    suspend fun testLoad(url: String, verbose: Boolean = false): LoadResponse? {
        val t0 = System.currentTimeMillis()
        val res = api.load(url)
        if (verbose) {
            println("[Load] $url -> ${res?.name} in ${System.currentTimeMillis() - t0}ms")
        }
        return res
    }

    suspend fun testLoadLinks(
        data: String,
        verbose: Boolean = false
    ): Pair<List<ExtractorLink>, List<SubtitleFile>> {
        val links = mutableListOf<ExtractorLink>()
        val subs = mutableListOf<SubtitleFile>()
        val t0 = System.currentTimeMillis()
        api.loadLinks(data, false, { subs.add(it) }, { links.add(it) })
        if (verbose) {
            println("[LoadLinks] ${links.size} links, ${subs.size} subs in ${System.currentTimeMillis() - t0}ms")
            links.forEach { println("  - ${it.name}: ${it.url}") }
        }
        return links to subs
    }

    suspend fun testAll(query: String = "Avengers", verbose: Boolean = true) {
        val main = testMainPage(verbose)
        val search = testSearch(query, verbose)
        val firstUrl = search.firstOrNull()?.url
            ?: main.firstOrNull()?.items?.firstOrNull()?.list?.firstOrNull()?.url
            ?: return
        val loaded = testLoad(firstUrl, verbose) ?: return
        val linkData = when (loaded) {
            is TvSeriesLoadResponse -> loaded.episodes.firstOrNull()?.data
            is MovieLoadResponse -> loaded.dataUrl
            else -> null
        } ?: return
        testLoadLinks(linkData, verbose)
    }
}

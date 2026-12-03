package com.redowan

import com.lagradost.cloudstreamtest.ProviderTester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class MlsbdProviderTest {
    @Test
    fun benchmarkMainPage() = runBlocking {
        val provider = MlsbdProvider()
        val tester = ProviderTester(provider)
        val start = System.currentTimeMillis()
        val pages = tester.testMainPage(verbose = true)
        val elapsedMs = System.currentTimeMillis() - start
        println("TOTAL testMainPage: ${pages.size} pages in ${elapsedMs}ms")
        assertTrue("Expected all 10 main pages", pages.size == 10)
        assertTrue("Expected non-empty main page", pages.all { it.items.any { list -> list.list.isNotEmpty() } })
    }

    @Test
    fun testEndToEndWithProviderTester() = runBlocking {
        val provider = MlsbdProvider()
        val tester = ProviderTester(provider)
        tester.testAll(query = "Kiska", verbose = true)

        // Also benchmark load() on a homepage-cached item
        val pages = tester.testMainPage(verbose = false)
        val homeItemUrl = pages.firstOrNull()?.items?.firstOrNull()?.list?.firstOrNull()?.url
        if (homeItemUrl != null) {
            val t0 = System.currentTimeMillis()
            val loaded = tester.testLoad(homeItemUrl, verbose = true)
            println("Cached homepage load() took ${System.currentTimeMillis() - t0}ms -> ${loaded?.name}")
        }
    }
}

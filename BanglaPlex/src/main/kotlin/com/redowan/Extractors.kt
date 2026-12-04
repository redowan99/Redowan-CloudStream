package com.redowan

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI

open class PasteUrlExtractor : ExtractorApi() {
    override var name = "PasteURL"
    override var mainUrl = "https://pasteurl.net"
    override val requiresReferer = false

    private val tag = "PasteUrlExtractor"
    private val ignoredAssetRegex = Regex("""(?i)\.(?:css|js|png|jpe?g|gif|svg|webp|ico|woff2?)(?:$|\?)""")

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val pageUrl = if (url.startsWith("http")) url else "https://$url"
        Log.d(tag, "getUrl: pageUrl='$pageUrl'")

        val doc = try {
            app.get(pageUrl).document
        } catch (e: Exception) {
            Log.e(tag, "Error fetching pageUrl '$pageUrl': ${e.message}")
            return
        }

        val formParams = doc.select("form input[name]").associateBy({ it.attr("name") }, { it.attr("value") })
        val unlockedDoc = if (formParams.isNotEmpty()) {
            try {
                app.post(pageUrl, referer = pageUrl, data = formParams).document
            } catch (e: Exception) {
                Log.e(tag, "Error unlocking form: ${e.message}")
                doc
            }
        } else {
            doc
        }

        val extractedLinks = unlockedDoc.select("a[href]")
            .map { it.attr("href").trim() }
            .filter { href ->
                href.startsWith("http") &&
                    !href.contains("pasteurl") &&
                    !href.contains("pastetot") &&
                    !href.contains("bootstrapcdn") &&
                    !href.contains("googleapis") &&
                    !ignoredAssetRegex.containsMatchIn(href)
            }
            .distinct()

        Log.d(tag, "Extracted ${extractedLinks.size} links from $pageUrl: $extractedLinks")

        extractedLinks.amap { link ->
            loadExtractor(link, pageUrl, subtitleCallback, callback)
        }
    }
}

class PasteTotExtractor : PasteUrlExtractor() {
    override var name = "PasteTot"
    override var mainUrl = "https://pastetot.com"
}

open class StreamHG : ExtractorApi() {
    override var name = "StreamHG"
    override var mainUrl = "https://hgcloud.to"
    override val requiresReferer = false

    private val tag = "StreamHG"
    private val vttRegex = Regex("""https?://[^\s"'<>]+\.vtt[^\s"'<>]*""")
    private val streamRegex = Regex("""https?://[^\s"'<>]+\.(?:m3u8|mp4)[^\s"'<>]*""")
    private val hlsFallbackRegex = Regex("""https?://[^\s"'<>]*(?:master|index|playlist|hls)[^\s"'<>]*""")

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val pageUrl = if (url.startsWith("http")) url else "$mainUrl$url"
        val fetchUrl = when {
            pageUrl.contains("hgcloud.to") -> pageUrl.replace("hgcloud.to", "vibuxer.com")
            pageUrl.contains("streamhg.com") -> pageUrl.replace("streamhg.com", "vibuxer.com")
            pageUrl.contains("streamhg.to") -> pageUrl.replace("streamhg.to", "vibuxer.com")
            else -> pageUrl
        }
        Log.d(tag, "getUrl: pageUrl='$pageUrl', fetchUrl='$fetchUrl'")

        val response = try {
            app.get(fetchUrl, referer = referer ?: mainUrl)
        } catch (e: Exception) {
            Log.e(tag, "Error fetching StreamHG '$fetchUrl': ${e.message}")
            return
        }

        val html = response.text
        val unpackedText = getAndUnpack(html)
        val textToSearch = (unpackedText.ifBlank { html }).replace("\\/", "/")

        vttRegex.findAll(textToSearch).forEach { match ->
            val subUrl = match.value.trim()
            val lang = if (subUrl.contains("_eng", ignoreCase = true)) "English" else "Subtitle"
            subtitleCallback(newSubtitleFile(lang, subUrl))
        }

        val streamUrls = streamRegex.findAll(textToSearch)
            .map { it.value.trim() }
            .distinct()
            .toList()

        val finalUrls = streamUrls.ifEmpty {
            hlsFallbackRegex.findAll(textToSearch)
                .map { it.value.trim() }
                .filter { it.contains(".m3u8") || it.contains(".mp4") || it.contains("/master") }
                .distinct()
                .toList()
        }

        finalUrls.forEach { streamUrl ->
            val isM3u8 = streamUrl.contains(".m3u8") || streamUrl.contains("/master") || streamUrl.contains("hls")
            callback(
                newExtractorLink(
                    source = name,
                    name = name,
                    url = streamUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = fetchUrl
                }
            )
        }
    }
}

class Vibuxer : StreamHG() {
    override var name = "Vibuxer"
    override var mainUrl = "https://vibuxer.com"
}

class StreamHGCom : StreamHG() {
    override var name = "StreamHG"
    override var mainUrl = "https://streamhg.com"
}

class StreamHGTo : StreamHG() {
    override var name = "StreamHG"
    override var mainUrl = "https://streamhg.to"
}

open class GDFlix : ExtractorApi() {
    override var name = "GDFlix"
    override var mainUrl = "https://gdflix.io"
    override val requiresReferer = false

    private val tag = "GDFlix"

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val pageUrl = if (url.startsWith("http")) url else "$mainUrl$url"
        val domain = try {
            val uri = URI(pageUrl)
            "${uri.scheme}://${uri.host}"
        } catch (_: Exception) {
            mainUrl
        }

        Log.d(tag, "getUrl: pageUrl='$pageUrl', domain='$domain'")

        val doc = try {
            app.get(pageUrl, referer = referer ?: mainUrl).document
        } catch (e: Exception) {
            Log.e(tag, "Error fetching GDFlix pageUrl '$pageUrl': ${e.message}")
            return
        }

        val allLinks = doc.select("div.text-center a[href]")
        Log.d(tag, "Found ${allLinks.size} links on GDFlix page")

        allLinks.amap { a ->
            val text = a.text().trim()
            val href = a.attr("href").trim()
            if (href.isBlank()) return@amap

            val isPixeldrain = href.contains("pixeldrain.com") ||
                href.contains("pixeldra.in") ||
                href.contains("pixeldrain.dev") ||
                text.contains("pixeldrain", ignoreCase = true) ||
                text.contains("pixel", ignoreCase = true)

            val isCloudR2 = text.contains("Cloud R2", ignoreCase = true) ||
                text.contains("R2 Cloud", ignoreCase = true) ||
                (text.contains("Cloud", ignoreCase = true) && text.contains("R2", ignoreCase = true))

            val isSpeedDl = href.contains("speed-dl.", ignoreCase = true) ||
                href.contains("mxgserver.workers.dev", ignoreCase = true)

            when {
                isPixeldrain -> resolvePixeldrain(href, domain, pageUrl, subtitleCallback, callback)
                isCloudR2 -> resolveCloudR2(href, domain, pageUrl, subtitleCallback, callback)
                isSpeedDl -> emitDirectVideo("$name [Speed-DL]", href, domain, callback)
            }
        }
    }

    private suspend fun resolvePixeldrain(
        href: String,
        domain: String,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val targetUrl = if (href.startsWith("http")) href else "$domain$href"
        if (targetUrl.contains("pixeldrain.com") || targetUrl.contains("pixeldra.in") || targetUrl.contains("pixeldrain.dev")) {
            loadExtractor(targetUrl, pageUrl, subtitleCallback, callback)
            return
        }
        try {
            val targetRes = app.get(targetUrl, referer = pageUrl, timeout = 20L)
            val pixelLink = targetRes.document.select("a[href]")
                .map { it.attr("href") }
                .find { it.contains("pixeldrain.com") || it.contains("pixeldra.in") || it.contains("pixeldrain.dev") }
                ?: targetRes.url
            loadExtractor(pixelLink, pageUrl, subtitleCallback, callback)
        } catch (e: Exception) {
            Log.e(tag, "Error resolving Pixeldrain link '$targetUrl': ${e.message}")
        }
    }

    private suspend fun resolveCloudR2(
        href: String,
        domain: String,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val targetUrl = if (href.startsWith("http")) href else "$domain$href"
        if (targetUrl.contains(".r2.dev") && targetUrl.startsWith("http")) {
            emitDirectVideo("$name [Cloud R2]", targetUrl, domain, callback)
            return
        }
        try {
            val targetRes = app.get(targetUrl, referer = pageUrl, timeout = 20L)
            val directUrl = targetRes.document
                .selectFirst("a.btn-success, a.btn-primary, a[href*='download'], a.btn")
                ?.attr("href")
                ?.ifBlank { null }
                ?: targetRes.url

            if (directUrl.isNotBlank() && directUrl.startsWith("http")) {
                if (directUrl.contains("pixeldrain.com") || directUrl.contains("pixeldra.in")) {
                    loadExtractor(directUrl, pageUrl, subtitleCallback, callback)
                } else {
                    emitDirectVideo("$name [Cloud R2]", directUrl, domain, callback)
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Error resolving Cloud R2 link '$targetUrl': ${e.message}")
        }
    }

    private suspend fun emitDirectVideo(
        label: String,
        href: String,
        domain: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val url = if (href.startsWith("http")) href else "$domain$href"
        if (url.startsWith("http")) {
            callback(
                newExtractorLink(
                    source = label,
                    name = label,
                    url = url,
                    type = ExtractorLinkType.VIDEO
                )
            )
        }
    }
}

class GDFlixVip : GDFlix() { override var mainUrl = "https://gdflix.vip" }
class GDFlixNew1 : GDFlix() { override var mainUrl = "https://new1.gdflix.io" }
class GDFlixNew2 : GDFlix() { override var mainUrl = "https://new2.gdflix.io" }
class GDFlixNew3 : GDFlix() { override var mainUrl = "https://new3.gdflix.io" }
class GDFlixNew4 : GDFlix() { override var mainUrl = "https://new4.gdflix.io" }
class GDFlixNew10 : GDFlix() { override var mainUrl = "https://new10.gdflix.io" }
class GDFlixDev : GDFlix() { override var mainUrl = "https://gdflix.dev" }
class GDFlixCfd : GDFlix() { override var mainUrl = "https://gdflix.cfd" }

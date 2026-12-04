package com.redowan

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.DoodLaExtractor
import com.lagradost.cloudstream3.extractors.StreamTape
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.TimeUnit

private val qualityRegex = Regex("""\b(2160p|1440p|1080p|720p|480p|360p)\b""", RegexOption.IGNORE_CASE)
private val m3u8OrMp4Regex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4)[^\s"'<>\\]*""")
private val vttRegex = Regex("""https?://[^\s"'<>\\]+\.vtt[^\s"'<>\\]*""")
private val resolutionHeightRegex = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)
private val resolutionWidthRegex = Regex("""RESOLUTION=(\d+)x\d+""", RegexOption.IGNORE_CASE)

private const val BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private val probeHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
}

private fun extractQualityInt(text: String?): Int {
    val label = qualityRegex.find(text.orEmpty())?.groupValues?.getOrNull(1)
    return if (label != null) getQualityFromName(label) else Qualities.Unknown.value
}

private fun extractQualityLabel(text: String?): String {
    return qualityRegex.find(text.orEmpty())?.groupValues?.getOrNull(1)?.uppercase() ?: ""
}

private fun resolveAbsoluteUrl(baseUrl: String, href: String): String {
    val trimmed = href.trim()
    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
    return runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrElse { trimmed }
}

private fun unwrapRedirectWrapper(url: String): String {
    val paramKeys = listOf("dl.php?link=", "?url=", "&url=", "?link=", "&link=")
    for (key in paramKeys) {
        if (key in url) {
            val raw = url.substringAfter(key).substringBefore("&")
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrElse { raw }
            if (decoded.startsWith("http")) return decoded
        }
    }
    return url
}

private fun sanitizeRequestUrl(url: String): String = url.trim().replace(" ", "%20")

private fun resolveDirectStreamUrl(startUrl: String): String? {
    var current = sanitizeRequestUrl(unwrapRedirectWrapper(startUrl))
    repeat(5) {
        current = sanitizeRequestUrl(unwrapRedirectWrapper(current))
        val req = Request.Builder()
            .url(current)
            .header("User-Agent", BROWSER_UA)
            // Probe a non-zero offset so servers ignoring Range (200-only) are rejected cleanly.
            .header("Range", "bytes=64-127")
            .build()

        val outcome = runCatching {
            probeHttpClient.newCall(req).execute().use { resp ->
                val loc = resp.header("Location")?.trim()
                if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                    "REDIRECT:$loc"
                } else {
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    if (resp.code == 206 && !ct.startsWith("text/html") && !ct.startsWith("application/json")) {
                        "OK"
                    } else {
                        "FAIL"
                    }
                }
            }
        }.getOrNull() ?: return null

        when {
            outcome.startsWith("REDIRECT:") -> {
                val loc = outcome.removePrefix("REDIRECT:")
                current = sanitizeRequestUrl(unwrapRedirectWrapper(resolveAbsoluteUrl(current, loc)))
            }
            outcome == "OK" -> return current
            else -> return null
        }
    }
    return null
}

private fun verifyPixelDrainApiUrl(rawUrl: String): String? {
    val fileId = rawUrl.substringAfter("/u/").substringBefore("?").substringBefore("/")
    if (fileId.isEmpty() || !rawUrl.contains("/u/")) return null
    val host = runCatching {
        val u = URI(rawUrl)
        "${u.scheme}://${u.authority}"
    }.getOrElse { "https://pixeldrain.dev" }
    val apiUrl = "$host/api/file/$fileId"
    val req = Request.Builder()
        .url(apiUrl)
        .header("User-Agent", BROWSER_UA)
        .header("Range", "bytes=0-15")
        .build()
    return runCatching {
        probeHttpClient.newCall(req).execute().use { resp ->
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            if (resp.code in listOf(200, 206) && !ct.startsWith("application/json") && !ct.startsWith("text/html")) {
                apiUrl
            } else {
                null
            }
        }
    }.getOrNull()
}

class StreamTapeTo : StreamTape() {
    override var mainUrl = "https://streamtape.net"
}

class StreamTapeSite : StreamTape() {
    override var mainUrl = "https://streamtape.site"
}

class StreamTapeToTld : StreamTape() {
    override var mainUrl = "https://streamtape.to"
}

class DoodLi : DoodLaExtractor() {
    override var mainUrl = "https://dood.li"
}

class WatchOnlineMom : ExtractorApi() {
    override val name = "WatchOnline"
    override val mainUrl = "https://watch-online.mom"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val response = runCatching {
            app.get(
                url,
                referer = referer ?: "$mainUrl/",
                headers = mapOf("User-Agent" to BROWSER_UA),
                timeout = 20L
            )
        }.getOrNull() ?: return

        val html = response.text
        val unpacked = getAndUnpack(html)
        val searchText = (unpacked.ifBlank { html }).replace("\\/", "/")

        vttRegex.findAll(searchText)
            .map { it.value.trim() }
            .distinct()
            .forEach { subUrl ->
                val lang = if ("_eng" in subUrl.lowercase()) "English" else "Subtitle"
                subtitleCallback.invoke(newSubtitleFile(lang, subUrl))
            }

        m3u8OrMp4Regex.findAll(searchText)
            .map { it.value.trim() }
            .distinct()
            .forEach { streamUrl ->
                val isM3u8 = ".m3u8" in streamUrl.lowercase()
                if (isM3u8) {
                    val qualityLabel = verifyWatchOnlineHls(streamUrl, url) ?: return@forEach
                    val qualityInt = if (qualityLabel.isNotEmpty()) getQualityFromName(qualityLabel) else Qualities.Unknown.value
                    val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""
                    callback.invoke(
                        newExtractorLink(
                            source = name,
                            name = "$name$suffix",
                            url = streamUrl,
                            type = ExtractorLinkType.M3U8
                        ) {
                            this.referer = url
                            this.quality = qualityInt
                            this.headers = mapOf("User-Agent" to BROWSER_UA)
                        }
                    )
                } else {
                    val verified = resolveDirectStreamUrl(streamUrl) ?: return@forEach
                    callback.invoke(
                        newExtractorLink(
                            source = name,
                            name = name,
                            url = verified,
                            type = ExtractorLinkType.VIDEO
                        ) {
                            this.referer = url
                            this.headers = mapOf("User-Agent" to BROWSER_UA)
                        }
                    )
                }
            }
    }

    private fun verifyWatchOnlineHls(masterUrl: String, pageReferer: String): String? {
        val masterBody = runCatching {
            val req = Request.Builder()
                .url(masterUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", pageReferer)
                .build()
            probeHttpClient.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@use null
                resp.body.string().takeIf { it.contains("#EXTM3U") }
            }
        }.getOrNull() ?: return null

        val width = resolutionWidthRegex.find(masterBody)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val height = resolutionHeightRegex.find(masterBody)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val qualityLabel = when {
            width >= 1800 || height >= 1000 -> "1080P"
            width >= 1100 || height >= 700 -> "720P"
            width > 0 || height > 0 -> "480P"
            else -> ""
        }

        val variantRel = masterBody.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return qualityLabel
        val variantUrl = resolveAbsoluteUrl(masterUrl, variantRel)

        val variantBody = runCatching {
            val req = Request.Builder()
                .url(variantUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", pageReferer)
                .build()
            probeHttpClient.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@use null
                resp.body.string().takeIf { it.contains("#EXTM3U") }
            }
        }.getOrNull() ?: return null

        val segRel = variantBody.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return qualityLabel
        val segUrl = resolveAbsoluteUrl(variantUrl, segRel)

        val validTs = runCatching {
            val req = Request.Builder()
                .url(segUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", pageReferer)
                .build()
            probeHttpClient.newCall(req).execute().use { resp ->
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (resp.code !in listOf(200, 206) || ct.startsWith("image/") || ct.startsWith("text/html")) {
                    return@use false
                }
                val first = ByteArray(1)
                resp.body.byteStream().use { it.read(first) == 1 && first[0] == 0x47.toByte() }
            }
        }.getOrDefault(false)

        return if (validTs) qualityLabel else null
    }
}

class UploadFlixNet : UploadFlix() {
    override val mainUrl = "https://1uploadflix.net"
}

open class UploadFlix : ExtractorApi() {
    override val name = "UploadFlix"
    override val mainUrl = "https://dl.uploadflix.com"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val initial = runCatching {
            app.get(url, allowRedirects = true, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 10L)
        }.getOrNull() ?: return

        val seen = Collections.synchronizedSet(mutableSetOf<String>())
        if (emitUploadFlixLinks(initial.document, initial.document.title(), seen, callback)) return

        val formInputs = initial.document.select("form input[name]")
            .mapNotNull { input ->
                val key = input.attr("name").trim()
                if (key.isEmpty()) null else key to input.attr("value")
            }

        val formBody = FormBody.Builder().apply {
            if (formInputs.isNotEmpty()) {
                formInputs.forEach { (k, v) -> add(k, v) }
            } else {
                add("op", "download2")
                add("id", url.substringAfterLast("/").substringBefore("?"))
            }
        }.build()

        val postResp = runCatching {
            app.post(
                initial.url,
                requestBody = formBody,
                cookies = initial.cookies,
                headers = mapOf("User-Agent" to BROWSER_UA, "Referer" to initial.url),
                allowRedirects = true,
                timeout = 10L
            )
        }.getOrNull() ?: return

        val pageTitle = "${initial.document.title()} ${postResp.document.title()}"
        emitUploadFlixLinks(postResp.document, pageTitle, seen, callback)
    }

    private suspend fun emitUploadFlixLinks(
        doc: org.jsoup.nodes.Document,
        pageTitle: String,
        seen: MutableSet<String>,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        doc.select("a[href]").forEach { anchor ->
            val rawHref = anchor.attr("href").trim()
            if (!rawHref.startsWith("http")) return@forEach
            val lower = rawHref.lowercase()
            val isDirectFile = ("/d/" in lower || lower.endsWith(".mkv") || lower.endsWith(".mp4")) &&
                "1uploadflix.net/f/" !in lower &&
                "dl.uploadflix.com/" !in lower
            if (!isDirectFile) return@forEach

            val direct = resolveDirectStreamUrl(rawHref) ?: return@forEach
            if (seen.add(direct)) {
                found = true
                val meta = "$pageTitle $rawHref"
                val qualityInt = extractQualityInt(meta)
                val qualityLabel = extractQualityLabel(meta)
                val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""
                callback.invoke(
                    newExtractorLink(name, "$name$suffix", direct) {
                        this.quality = qualityInt
                        this.headers = mapOf("User-Agent" to BROWSER_UA)
                    }
                )
            }
        }
        return found
    }
}

class HubCloudFoo : HubCloud() {
    override val mainUrl = "https://hubcloud.foo"
}

open class HubCloud : ExtractorApi() {
    override val name = "HubCloud"
    override val mainUrl = "https://hubcloud.mov"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val initialDoc = runCatching {
            app.get(url, allowRedirects = true, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 25L).document
        }.getOrNull() ?: return

        val intermediateHref = initialDoc.selectFirst("a[href*=gamerxyt.com], a#download[href]")
            ?.attr("href")
            ?.trim()
            ?.takeIf { it.startsWith("http") }

        val targetDoc = if (intermediateHref != null) {
            runCatching {
                app.get(
                    intermediateHref,
                    allowRedirects = true,
                    headers = mapOf("Referer" to url, "User-Agent" to BROWSER_UA),
                    timeout = 25L
                ).document
            }.getOrNull() ?: initialDoc
        } else {
            initialDoc
        }

        val titleText = "${initialDoc.title()} ${targetDoc.title()}"
        val qualityInt = extractQualityInt(titleText)
        val qualityLabel = extractQualityLabel(titleText)
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""
        val seen = Collections.synchronizedSet(mutableSetOf<String>())

        targetDoc.select("a[href]").amap { anchor ->
            val href = anchor.attr("href").trim()
            val text = anchor.text().trim()
            if (!href.startsWith("http") || text.isEmpty()) return@amap

            when {
                href.contains("pixel.hubcloud", ignoreCase = true) ||
                    href.contains("workers.dev", ignoreCase = true) ||
                    href.contains("r2.dev", ignoreCase = true) ||
                    text.contains("Download File", ignoreCase = true) -> {
                    val resolved = resolveDirectStreamUrl(href) ?: return@amap
                    if (seen.add(resolved)) {
                        callback.invoke(
                            newExtractorLink("HubCloud", "HubCloud [Fast]$suffix", resolved) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("gpdl", ignoreCase = true) || text.contains("10Gbps", ignoreCase = true) -> {
                    val resolved = resolveDirectStreamUrl(href) ?: return@amap
                    if (seen.add(resolved)) {
                        callback.invoke(
                            newExtractorLink("HubCloud", "HubCloud [10Gbps]$suffix", resolved) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("pixeldrain", ignoreCase = true) -> {
                    val apiUrl = verifyPixelDrainApiUrl(href) ?: return@amap
                    if (seen.add(apiUrl)) {
                        callback.invoke(
                            newExtractorLink("HubCloud", "HubCloud [PixelDrain]$suffix", apiUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }
            }
        }
    }
}

class GDFlixNew10 : GDFlix() { override val mainUrl = "https://new10.gdflix.io" }
class GDFlixVip : GDFlix() { override val mainUrl = "https://gdflix.vip" }
class GDFlixCfd2 : GDFlix() { override val mainUrl = "https://new2.gdflix.cfd" }
class GDFlixCfd3 : GDFlix() { override val mainUrl = "https://new3.gdflix.cfd" }
class GDFlixCfd4 : GDFlix() { override val mainUrl = "https://new4.gdflix.cfd" }

open class GDFlix : ExtractorApi() {
    override val name = "GDFlix"
    override val mainUrl = "https://gdflix.io"
    override val requiresReferer = false

    private val drivebotTokenRegex = Regex("""formData\.append\('token', '([a-f0-9]+)'\)""")
    private val drivebotIdRegex = Regex("""fetch\('/download\?id=([a-zA-Z0-9/+]+)'""")
    private val drivebotUrlRegex = Regex(""""url":"(.*?)"""")

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        var targetUrl = url
        if (targetUrl.contains("/goto/token/")) {
            val base = runCatching {
                val u = URI(targetUrl)
                "${u.scheme}://${u.authority}"
            }.getOrElse { mainUrl }
            val partial = runCatching {
                app.get(targetUrl, allowRedirects = true, headers = mapOf("User-Agent" to BROWSER_UA)).text
                    .substringAfter("replace(\"", "")
                    .substringBefore("\")", "")
            }.getOrNull().orEmpty()
            if (partial.isNotEmpty()) targetUrl = resolveAbsoluteUrl(base, partial)
        }

        val response = runCatching {
            app.get(targetUrl, allowRedirects = true, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 25L)
        }.getOrNull() ?: return
        val resolvedBase = runCatching {
            val u = URI(response.url)
            "${u.scheme}://${u.authority}"
        }.getOrElse { mainUrl }
        val doc = response.document

        val metaText = "${doc.title()} ${doc.selectFirst("meta[property=og:description]")?.attr("content").orEmpty()}"
        val qualityInt = extractQualityInt(metaText)
        val qualityLabel = extractQualityLabel(metaText)
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""
        val seen = Collections.synchronizedSet(mutableSetOf<String>())

        doc.select("a[href]").amap { anchor ->
            val href = anchor.attr("href").trim()
            if (href.isEmpty() || href == "#" || href.startsWith("/login")) return@amap
            val text = anchor.text().trim()
            val absHref = resolveAbsoluteUrl(resolvedBase, href)

            when {
                href.contains("instadl.", ignoreCase = true) || text.contains("Instant DL", ignoreCase = true) -> {
                    val direct = resolveDirectStreamUrl(absHref) ?: return@amap
                    if (seen.add(direct)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [Direct]$suffix", direct) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("r2.dev") || text.contains("CLOUD DOWNLOAD", ignoreCase = true) -> {
                    val direct = resolveDirectStreamUrl(absHref) ?: return@amap
                    if (seen.add(direct)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [R2]$suffix", direct) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("workers.dev") && !href.contains("multiup") && !text.contains("GoFile", ignoreCase = true) -> {
                    val direct = resolveDirectStreamUrl(absHref) ?: return@amap
                    if (!direct.contains("goflix") && !direct.contains("/mirror/") && seen.add(direct)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [Cloud]$suffix", direct) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("pixeldrain", ignoreCase = true) -> {
                    val apiUrl = verifyPixelDrainApiUrl(absHref) ?: return@amap
                    if (seen.add(apiUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [PixelDrain]$suffix", apiUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                text.contains("FAST CLOUD DL", ignoreCase = true) -> {
                    val rawTrueUrl = runCatching {
                        app.get(absHref, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 20L)
                            .document.selectFirst("a.btn-success")?.attr("href")
                    }.getOrNull().orEmpty()
                    val trueUrl = resolveDirectStreamUrl(rawTrueUrl) ?: return@amap
                    if (seen.add(trueUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [Fast Cloud]$suffix", trueUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                text.contains("DRIVEBOT", ignoreCase = true) -> {
                    extractDriveBot(absHref, qualityInt, suffix, seen, callback)
                }
            }
        }
    }

    private suspend fun extractDriveBot(
        driveLink: String,
        qualityInt: Int,
        suffix: String,
        seen: MutableSet<String>,
        callback: (ExtractorLink) -> Unit
    ) {
        val id = driveLink.substringAfter("id=", "").substringBefore("&")
        val doId = driveLink.substringAfter("do=", "").substringBefore("==")
        if (id.isEmpty() || doId.isEmpty()) return

        val indexbotLink = "https://indexbot.lol/download?id=$id&do=$doId"
        val res = runCatching {
            app.get(indexbotLink, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 20L)
        }.getOrNull() ?: return
        if (!res.isSuccessful) return

        val sid = res.cookies["PHPSESSID"].orEmpty()
        val docStr = res.document.toString()
        val token = drivebotTokenRegex.find(docStr)?.groupValues?.get(1) ?: return
        val postId = drivebotIdRegex.find(docStr)?.groupValues?.get(1) ?: return

        val postRes = runCatching {
            app.post(
                "https://indexbot.lol/download?id=$postId",
                requestBody = FormBody.Builder().add("token", token).build(),
                headers = mapOf("Referer" to indexbotLink, "User-Agent" to BROWSER_UA),
                cookies = mapOf("PHPSESSID" to sid),
                timeout = 20L
            ).text
        }.getOrNull().orEmpty()

        val rawDownload = drivebotUrlRegex.find(postRes)?.groupValues?.get(1)
            ?.replace("\\", "")
            ?.takeIf { it.startsWith("http") } ?: return
        val downloadLink = resolveDirectStreamUrl(rawDownload) ?: return

        if (seen.add(downloadLink)) {
            callback.invoke(
                newExtractorLink("GDFlix", "GDFlix [IndexBot]$suffix", downloadLink) {
                    this.quality = qualityInt
                }
            )
        }
    }
}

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
import java.net.URI
import java.net.URLDecoder
import java.util.Collections

private val qualityRegex = Regex("""\b(2160p|1440p|1080p|720p|480p|360p)\b""", RegexOption.IGNORE_CASE)
private val m3u8OrMp4Regex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4)[^\s"'<>\\]*""")
private val vttRegex = Regex("""https?://[^\s"'<>\\]+\.vtt[^\s"'<>\\]*""")

private const val BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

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
    if ("dl.php?link=" in url) {
        val raw = url.substringAfter("dl.php?link=").substringBefore("&")
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrElse { raw }
        if (decoded.startsWith("http")) return decoded
    }
    return url
}

private fun buildPixelDrainApiUrl(rawUrl: String): String {
    val fileId = rawUrl.substringAfter("/u/").substringBefore("?").substringBefore("/")
    if (fileId.isEmpty() || !rawUrl.contains("/u/")) return rawUrl
    val host = runCatching {
        val u = URI(rawUrl)
        "${u.scheme}://${u.authority}"
    }.getOrElse { "https://pixeldrain.dev" }
    return "$host/api/file/$fileId"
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
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = name,
                        url = streamUrl,
                        type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        this.referer = url
                    }
                )
            }
    }
}

class HubCloud : ExtractorApi() {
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
                    val loc = runCatching {
                        app.get(
                            href,
                            allowRedirects = false,
                            headers = mapOf("User-Agent" to BROWSER_UA),
                            timeout = 15L
                        ).headers["Location"]
                    }.getOrNull()
                    val resolved = unwrapRedirectWrapper(loc?.takeIf { it.startsWith("http") } ?: href)
                    if (seen.add(resolved)) {
                        callback.invoke(
                            newExtractorLink("HubCloud", "HubCloud [Fast]$suffix", resolved) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("gpdl", ignoreCase = true) || text.contains("10Gbps", ignoreCase = true) -> {
                    val loc = runCatching {
                        app.get(
                            href,
                            allowRedirects = false,
                            headers = mapOf("User-Agent" to BROWSER_UA),
                            timeout = 15L
                        ).headers["Location"]
                    }.getOrNull()
                    val resolved = unwrapRedirectWrapper(loc?.takeIf { it.startsWith("http") } ?: href)
                    if (seen.add(resolved)) {
                        callback.invoke(
                            newExtractorLink("HubCloud", "HubCloud [10Gbps]$suffix", resolved) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("pixeldrain", ignoreCase = true) -> {
                    val apiUrl = buildPixelDrainApiUrl(href)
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
                href.contains("r2.dev") || text.contains("CLOUD DOWNLOAD", ignoreCase = true) -> {
                    if (href.startsWith("http") && seen.add(absHref)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [R2]$suffix", absHref) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("workers.dev") && !href.contains("multiup") && !text.contains("GoFile", ignoreCase = true) -> {
                    val finalUrl = runCatching {
                        app.get(absHref, allowRedirects = false, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 15L)
                            .headers["Location"]
                    }.getOrNull()?.takeIf { it.startsWith("http") } ?: absHref
                    if (!finalUrl.contains("goflix") && !finalUrl.contains("/mirror/") && seen.add(finalUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [Cloud]$suffix", finalUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("pixeldrain", ignoreCase = true) -> {
                    val apiUrl = buildPixelDrainApiUrl(absHref)
                    if (seen.add(apiUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [PixelDrain]$suffix", apiUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                text.contains("FAST CLOUD DL", ignoreCase = true) -> {
                    val trueUrl = runCatching {
                        app.get(absHref, headers = mapOf("User-Agent" to BROWSER_UA), timeout = 20L)
                            .document.selectFirst("a.btn-success")?.attr("href")
                    }.getOrNull().orEmpty()
                    if (trueUrl.isNotEmpty() && seen.add(trueUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [Fast Cloud]$suffix", trueUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                text.contains("DRIVEBOT LINK", ignoreCase = true) -> {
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

        val downloadLink = drivebotUrlRegex.find(postRes)?.groupValues?.get(1)
            ?.replace("\\", "")
            ?.takeIf { it.startsWith("http") } ?: return

        if (seen.add(downloadLink)) {
            callback.invoke(
                newExtractorLink("GDFlix", "GDFlix [IndexBot]$suffix", downloadLink) {
                    this.quality = qualityInt
                }
            )
        }
    }
}

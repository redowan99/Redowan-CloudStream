package com.redowan

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.FormBody
import org.jsoup.nodes.Document
import java.net.URI

private val qualityRegex = """\b(2160p|1440p|1080p|720p|480p|360p)\b""".toRegex(RegexOption.IGNORE_CASE)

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

class GDFlix1 : GDFlix() {
    override val mainUrl: String = "https://new3.gdflix.cfd"
}

class GDFlix2 : GDFlix() {
    override val mainUrl: String = "https://new2.gdflix.cfd"
}

class GDFlixVip : GDFlix() {
    override val mainUrl: String = "https://gdflix.vip"
}

class GDFlixIo : GDFlix() {
    override val mainUrl: String = "https://new10.gdflix.io"
}

open class GDFlix : ExtractorApi() {
    override val name: String = "GDFlix"
    override val mainUrl: String = "https://new4.gdflix.cfd"
    override val requiresReferer = false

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
            val partial = app.get(targetUrl, allowRedirects = true).text
                .substringAfter("replace(\"", "")
                .substringBefore("\")", "")
            if (partial.isNotEmpty()) targetUrl = resolveAbsoluteUrl(base, partial)
        }

        val response = app.get(targetUrl, allowRedirects = true, timeout = 30L)
        val resolvedPageUrl = response.url
        val resolvedBase = runCatching {
            val u = URI(resolvedPageUrl)
            "${u.scheme}://${u.authority}"
        }.getOrElse { mainUrl }
        val doc = response.document

        val metaText = "${doc.title()} ${doc.selectFirst("meta[property=og:description]")?.attr("content").orEmpty()}"
        val qualityInt = extractQualityInt(metaText)
        val qualityLabel = extractQualityLabel(metaText)
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""

        emitDirectLinks(doc, resolvedBase, qualityInt, suffix, subtitleCallback, callback)
    }

    private suspend fun emitDirectLinks(
        doc: Document,
        baseUrl: String,
        qualityInt: Int,
        suffix: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val seen = mutableSetOf<String>()

        doc.select("a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            if (href.isEmpty() || href == "#" || href.startsWith("/login")) return@forEach
            val text = anchor.text().trim()
            val absHref = resolveAbsoluteUrl(baseUrl, href)

            when {
                // Direct Cloudflare R2 stream link
                href.contains("r2.dev") || text.contains("CLOUD DOWNLOAD", ignoreCase = true) -> {
                    if (seen.add(absHref)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [R2]$suffix", absHref) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                // Direct Cloudflare Workers redirect (skip multiup/goflix HTML mirrors; keep direct Mega/CDN streams)
                href.contains("workers.dev") && !href.contains("multiup") && !text.contains("GoFile", ignoreCase = true) -> {
                    val finalUrl = runCatching {
                        app.get(absHref, allowRedirects = false, timeout = 20L).headers["Location"]
                    }.getOrNull()?.takeIf { it.startsWith("http") } ?: absHref
                    if (!finalUrl.contains("goflix") && !finalUrl.contains("/mirror/") && seen.add(finalUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [Cloud]$suffix", finalUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                // PixelDrain link (handles pixeldrain.dev and pixeldrain.com)
                href.contains("pixeldrain", ignoreCase = true) -> {
                    val fileId = absHref.substringAfter("/u/").substringBefore("?").substringBefore("/")
                    val apiUrl = if (fileId.isNotEmpty() && absHref.contains("/u/")) {
                        val host = runCatching {
                            val u = URI(absHref)
                            "${u.scheme}://${u.authority}"
                        }.getOrElse { "https://pixeldrain.dev" }
                        "$host/api/file/$fileId"
                    } else {
                        absHref
                    }
                    if (seen.add(apiUrl)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [PixelDrain]$suffix", apiUrl) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                // Legacy Fast Cloud / DriveBot fallbacks
                text.contains("FAST CLOUD DL", ignoreCase = true) -> {
                    val trueUrl = runCatching {
                        app.get(absHref, timeout = 30L).document.selectFirst("a.btn-success")?.attr("href")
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
        val res = runCatching { app.get(indexbotLink, timeout = 30L) }.getOrNull() ?: return
        if (!res.isSuccessful) return

        val sid = res.cookies["PHPSESSID"].orEmpty()
        val docStr = res.document.toString()
        val token = Regex("""formData\.append\('token', '([a-f0-9]+)'\)""").find(docStr)?.groupValues?.get(1) ?: return
        val postId = Regex("""fetch\('/download\?id=([a-zA-Z0-9/+]+)'""").find(docStr)?.groupValues?.get(1) ?: return

        val postRes = runCatching {
            app.post(
                "https://indexbot.lol/download?id=$postId",
                requestBody = FormBody.Builder().add("token", token).build(),
                headers = mapOf("Referer" to indexbotLink),
                cookies = mapOf("PHPSESSID" to sid),
                timeout = 30L
            ).text
        }.getOrNull().orEmpty()

        val downloadLink = Regex(""""url":"(.*?)"""").find(postRes)?.groupValues?.get(1)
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

class MultiCloudLinks : ExtractorApi() {
    override val name: String = "MultiCloudLinks"
    override val mainUrl: String = "https://new3.multicloudlinks.com"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val doc = app.get(url, allowRedirects = true, timeout = 30L).document
        val metaText = "${doc.title()} ${doc.select("div.meta-item, span.meta-val, h1, h2").text()}"
        val qualityInt = extractQualityInt(metaText)
        val qualityLabel = extractQualityLabel(metaText)
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""

        doc.select("a.premium-btn[href], a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            val text = anchor.text().trim()
            if (href.isEmpty() || text.contains("Watch Online", ignoreCase = true) || href.contains("/watch/")) return@forEach

            when {
                text.contains("Turbo Download", ignoreCase = true) || href.contains("multidownload") -> {
                    val direct = runCatching {
                        app.get(href, allowRedirects = false, timeout = 20L).headers["Location"]
                    }.getOrNull()?.takeIf { it.startsWith("http") }
                        ?: if (href.contains("action=download")) href else "$href&action=download"
                    callback.invoke(
                        newExtractorLink("MultiCloud", "MultiCloud [Turbo R2]$suffix", direct) {
                            this.quality = qualityInt
                        }
                    )
                }

                href.contains("gdflix", ignoreCase = true) -> {
                    GDFlix().getUrl(href, url, subtitleCallback, callback)
                }
            }
        }
    }
}

class GDxFiles : ExtractorApi() {
    override val name: String = "GDxFiles"
    override val mainUrl: String = "https://gdxfiles.com"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val doc = app.get(url, allowRedirects = true, timeout = 30L).document
        val qualityInt = extractQualityInt(doc.title())
        val qualityLabel = extractQualityLabel(doc.title())
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""

        val r2Href = doc.selectFirst("a[href*=/file/r2/]")?.attr("href")?.trim() ?: return
        val r2Html = runCatching { app.get(r2Href, allowRedirects = true, timeout = 20L).text }.getOrNull() ?: return
        val completionUrl = Regex("""completionUrl\s*=\s*"([^"]+)"""").find(r2Html)?.groupValues?.get(1) ?: return
        val statusUrl = "${r2Href.substringBefore("?")}/status"

        val statusJson = runCatching {
            app.get(
                statusUrl,
                headers = mapOf(
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "application/json"
                ),
                timeout = 15L
            ).text
        }.getOrNull().orEmpty()

        if (statusJson.contains("\"completed\"") || statusJson.contains("\"active\"")) {
            callback.invoke(
                newExtractorLink("GDxFiles", "GDxFiles [R2]$suffix", completionUrl) {
                    this.quality = qualityInt
                }
            )
        }
    }
}

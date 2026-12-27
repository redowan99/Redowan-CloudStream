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

private fun buildPixelDrainApiUrl(rawUrl: String): String {
    val fileId = rawUrl.substringAfter("/u/").substringBefore("?").substringBefore("/")
    if (fileId.isEmpty() || !rawUrl.contains("/u/")) return rawUrl
    val host = runCatching {
        val u = URI(rawUrl)
        "${u.scheme}://${u.authority}"
    }.getOrElse { "https://pixeldrain.dev" }
    return "$host/api/file/$fileId"
}

class GDFlix1 : GDFlix() {
    override val mainUrl: String = "https://new3.gdflix.cfd"
}

class GDFlix2 : GDFlix() {
    override val mainUrl: String = "https://new2.gdflix.cfd"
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
        val resolvedBase = runCatching {
            val u = URI(response.url)
            "${u.scheme}://${u.authority}"
        }.getOrElse { mainUrl }
        val doc = response.document

        val metaText = "${doc.title()} ${doc.selectFirst("meta[property=og:description]")?.attr("content").orEmpty()}"
        val qualityInt = extractQualityInt(metaText)
        val qualityLabel = extractQualityLabel(metaText)
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""

        emitDirectLinks(doc, resolvedBase, qualityInt, suffix, callback)
    }

    private suspend fun emitDirectLinks(
        doc: Document,
        baseUrl: String,
        qualityInt: Int,
        suffix: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val seen = mutableSetOf<String>()

        doc.select("a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            if (href.isEmpty() || href == "#" || href.startsWith("/login")) return@forEach
            val text = anchor.text().trim()
            val absHref = resolveAbsoluteUrl(baseUrl, href)

            when {
                href.contains("r2.dev") || text.contains("CLOUD DOWNLOAD", ignoreCase = true) -> {
                    if (seen.add(absHref)) {
                        callback.invoke(
                            newExtractorLink("GDFlix", "GDFlix [R2]$suffix", absHref) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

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

class HubCloud : ExtractorApi() {
    override val name: String = "HubCloud"
    override val mainUrl: String = "https://hubcloud.mov"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val initialDoc = app.get(url, allowRedirects = true, timeout = 30L).document
        val intermediateHref = initialDoc.selectFirst("a[href*=gamerxyt.com], a#download[href]")
            ?.attr("href")
            ?.trim()
            ?.takeIf { it.startsWith("http") }

        val targetDoc = if (intermediateHref != null) {
            app.get(intermediateHref, allowRedirects = true, headers = mapOf("Referer" to url), timeout = 30L).document
        } else {
            initialDoc
        }

        val qualityInt = extractQualityInt("${initialDoc.title()} ${targetDoc.title()}")
        val qualityLabel = extractQualityLabel("${initialDoc.title()} ${targetDoc.title()}")
        val suffix = if (qualityLabel.isNotEmpty()) " [$qualityLabel]" else ""
        val seen = mutableSetOf<String>()

        targetDoc.select("a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            val text = anchor.text().trim()
            if (!href.startsWith("http") || text.isEmpty()) return@forEach

            when {
                href.contains(".r2.cloudflarestorage.com/") || href.contains("workers.dev") ||
                    href.contains("r2.dev") || text.contains("Download File", ignoreCase = true) -> {
                    if (seen.add(href)) {
                        callback.invoke(
                            newExtractorLink("HubCloud", "HubCloud [Fast]$suffix", href) {
                                this.quality = qualityInt
                            }
                        )
                    }
                }

                href.contains("gpdl", ignoreCase = true) || text.contains("10Gbps", ignoreCase = true) -> {
                    val resolved = runCatching {
                        app.get(href, allowRedirects = false, timeout = 20L).headers["Location"]
                    }.getOrNull()?.takeIf { it.startsWith("http") } ?: href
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

package com.redowan

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.DoodLaExtractor
import com.lagradost.cloudstream3.extractors.MixDrop
import com.lagradost.cloudstream3.extractors.VidHidePro
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI

class Do7go : DoodLaExtractor() {
    override var mainUrl: String = "https://do7go.com"
}

class Doply : DoodLaExtractor() {
    override var mainUrl: String = "https://doply.net"
}

class Movearnpre : VidHidePro() {
    override val mainUrl: String = "https://movearnpre.com"
}

class Morencius : VidHidePro() {
    override val mainUrl: String = "https://morencius.com"
}

class Miiiixdrop : MixDrop() {
    override var mainUrl: String = "https://miiiixdrop.net"
}

class ECloud : ExtractorApi() {
    override val name: String = "ECloud"
    override val mainUrl: String = "https://ecloud.my.id"
    override val requiresReferer = false

    private val qualityRegex = """\b(2160p|1440p|1080p|720p|480p|360p)\b""".toRegex(RegexOption.IGNORE_CASE)
    private val serversJsonRegex = """const\s+servers\s*=\s*(\{[^}]*\})""".toRegex()
    private val toxServersRegex = """const\s+currentServers\s*=\s*(\[[\s\S]*?\]);""".toRegex()
    private val shareIdRegex = """[?&]id=([A-Za-z0-9_-]+)""".toRegex()
    private val pixelSessionRegex = """let\s+session\s*=\s*(\{.*?\});""".toRegex()
    private val pixelIdRegex = """/(?:u|file)/([A-Za-z0-9]+)""".toRegex()
    private val luluIdRegex = """lulustream\.com/(?:e/|d/)?([A-Za-z0-9]+)(?:\.html)?""".toRegex(RegexOption.IGNORE_CASE)
    private val m3u8UrlRegex = """https?://[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*""".toRegex()

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val cleanUrl = url.replace("&embed=true", "").replace("&#038;embed=true", "")
        val streamUrl = if (cleanUrl.contains("/file?")) cleanUrl.replace("/file?", "/stream?") else cleanUrl
        val fileUrl = if (cleanUrl.contains("/stream?")) cleanUrl.replace("/stream?", "/file?") else cleanUrl

        val fetchedPages = listOf(streamUrl, fileUrl).distinct().amap { pageUrl ->
            pageUrl to runCatching {
                app.get(pageUrl, headers = mapOf("Referer" to (referer ?: mainUrl)), timeout = 25L)
            }.getOrNull()
        }.toMap()

        val streamRes = fetchedPages[streamUrl]
        val fileRes = fetchedPages[fileUrl]
        val primaryDoc = streamRes?.document ?: fileRes?.document ?: return
        val streamHtml = streamRes?.text.orEmpty()
        val fileDoc = fileRes?.document

        val qLabel = qualityRegex.find(primaryDoc.title())?.groupValues?.getOrNull(1)?.uppercase().orEmpty()
        val qInt = if (qLabel.isNotEmpty()) getQualityFromName(qLabel) else Qualities.Unknown.value
        val qSuffix = if (qLabel.isNotEmpty()) " [$qLabel]" else ""

        // Extract direct embed servers from ECloud stream page
        val directServersJson = serversJsonRegex.find(streamHtml)?.groupValues?.getOrNull(1)
        val directServers = directServersJson?.let {
            runCatching { AppUtils.parseJson<Map<String, String>>(it) }.getOrNull()
        }.orEmpty()

        // Collect direct mirror anchors (e.g. Vidara) from ECloud /file page
        val fileMirrorUrls = fileDoc?.select("#actual-download-buttons a[href], a[data-track][href]")
            ?.mapNotNull { el ->
                el.attr("href").trim().takeIf { href ->
                    href.startsWith("http") &&
                        !href.contains("ecloud.my.id", ignoreCase = true) &&
                        !href.contains("t.me/", ignoreCase = true) &&
                        !href.contains("toxcloud.info", ignoreCase = true) &&
                        !href.contains("neocloud.sbs", ignoreCase = true) &&
                        !href.contains("/cdn-cgi/", ignoreCase = true)
                }
            }.orEmpty()

        val driveId = streamRes?.document?.selectFirst("#toxcloud-watch-btn")?.attr("data-drive-id")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: fileDoc?.selectFirst("#direct-download-btn, #toxcloud-download-btn, #toxcloud-watch-btn")
                ?.attr("data-drive-id")?.trim().orEmpty()
        val shareId = shareIdRegex.find(cleanUrl)?.groupValues?.getOrNull(1)
            ?: fileDoc?.selectFirst("#pixeldrain-btn-service, #gofile-btn-service")
                ?.attr("data-share-id")?.trim().orEmpty()

        // Phase 1: Resolve fast seekable (Pixeldrain HTTP 206 / ToxplayHD) and HLS (Vidara / Lulustream) mirrors first
        val toxServers = mutableListOf<Pair<String, String>>()
        val jobs = listOf("pixeldrain", "toxcloud", "direct_mirrors")
        jobs.amap { job ->
            when (job) {
                "pixeldrain" -> {
                    if (driveId.isNotEmpty() && shareId.isNotEmpty()) {
                        resolvePixeldrain(driveId, shareId, fileUrl, qInt, qSuffix, callback)
                    }
                }

                "toxcloud" -> {
                    if (driveId.isNotEmpty()) {
                        val toxEmbedUrl = resolveToxCloudEmbed(driveId, streamUrl)
                        if (!toxEmbedUrl.isNullOrEmpty()) {
                            fetchToxServers(toxEmbedUrl).forEach { srv ->
                                val srvUrl = srv.url.trim()
                                if (srvUrl.startsWith("http")) {
                                    synchronized(toxServers) {
                                        toxServers.add(srvUrl to toxEmbedUrl)
                                    }
                                }
                            }
                        }
                    }
                }

                "direct_mirrors" -> {
                    val directCandidates = buildList {
                        directServers.values.forEach { if (it.startsWith("http")) add(it to streamUrl) }
                        fileMirrorUrls.forEach { add(it to fileUrl) }
                    }.distinctBy { it.first }
                    extractCandidates(directCandidates, qInt, qSuffix, subtitleCallback, callback)
                }
            }
        }

        if (toxServers.isNotEmpty()) {
            extractCandidates(toxServers.distinctBy { it.first }, qInt, qSuffix, subtitleCallback, callback)
        }

        // Phase 2: Add non-seekable Googleusercontent direct stream at lower priority so it never auto-hijacks ExoPlayer
        if (driveId.isNotEmpty()) {
            resolveGdMaxInstant(driveId, fileUrl, Qualities.Unknown.value, qSuffix, callback)
        }
    }

    private suspend fun extractCandidates(
        candidates: List<Pair<String, String>>,
        qInt: Int,
        qSuffix: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        candidates.amap { (srvUrl, srvReferer) ->
            runCatching {
                when {
                    srvUrl.contains("abyssplayer.com", ignoreCase = true) -> Unit

                    srvUrl.contains("lulustream.com", ignoreCase = true) -> {
                        resolveLulustream(srvUrl, srvReferer, qInt, qSuffix, subtitleCallback, callback)
                    }

                    srvUrl.contains("toxhost.workers.dev", ignoreCase = true) -> {
                        resolveToxPlayHd(srvUrl, qInt, qSuffix, callback)
                    }

                    else -> {
                        loadExtractor(srvUrl, srvReferer, subtitleCallback, callback)
                    }
                }
            }
        }
    }

    private suspend fun resolveLulustream(
        url: String,
        referer: String,
        qualityInt: Int,
        suffix: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val id = luluIdRegex.find(url)?.groupValues?.getOrNull(1) ?: return
        val embedUrl = "https://lulustream.com/e/$id"
        var emitted = false
        val trackingCallback: (ExtractorLink) -> Unit = { link ->
            emitted = true
            callback.invoke(link)
        }
        loadExtractor(embedUrl, referer, subtitleCallback, trackingCallback)
        if (emitted) return

        val html = runCatching {
            app.get(embedUrl, headers = mapOf("Referer" to referer), timeout = 15L).text
        }.getOrNull().orEmpty()
        if (html.isEmpty()) return
        val unpacked = runCatching { getAndUnpack(html) }.getOrElse { html }
        val m3u8Url = (m3u8UrlRegex.find(unpacked) ?: m3u8UrlRegex.find(html))?.value ?: return
        callback.invoke(
            newExtractorLink("Lulustream", "Lulustream$suffix", m3u8Url, INFER_TYPE) {
                this.referer = "https://lulustream.com/"
                this.quality = qualityInt
            }
        )
    }

    private suspend fun resolveGdMaxInstant(
        driveId: String,
        referer: String,
        qualityInt: Int,
        suffix: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val body = FormBody.Builder()
            .add("action", "gdmax_instant")
            .add("drive_id", driveId)
            .build()
        val json = runCatching {
            app.post(
                "$mainUrl/request/proxy_handler.php",
                requestBody = body,
                headers = mapOf(
                    "Referer" to referer,
                    "Accept" to "application/json"
                ),
                timeout = 20L
            ).text
        }.getOrNull().orEmpty()

        if (!json.trimStart().startsWith("{")) return
        val parsed = runCatching { AppUtils.parseJson<GdMaxInstantResponse>(json) }.getOrNull() ?: return
        val downloadUrl = parsed.download_url?.takeIf { parsed.success == true && it.startsWith("http") } ?: return
        callback.invoke(
            newExtractorLink("ECloud Instant", "ECloud Instant$suffix", downloadUrl) {
                this.type = ExtractorLinkType.VIDEO
                this.quality = qualityInt
            }
        )
    }

    private suspend fun resolvePixeldrain(
        driveId: String,
        shareId: String,
        referer: String,
        qualityInt: Int,
        suffix: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val body = FormBody.Builder()
            .add("drive_id", driveId)
            .add("share_id", shareId)
            .add("mirror", "pixeldrain")
            .build()
        val json = runCatching {
            app.post(
                "$mainUrl/request/gofile_proxy.php",
                requestBody = body,
                headers = mapOf(
                    "Referer" to referer,
                    "Accept" to "application/json"
                ),
                timeout = 15L
            ).text
        }.getOrNull().orEmpty()

        if (!json.trimStart().startsWith("{")) return
        val proxyRes = runCatching { AppUtils.parseJson<MirrorProxyResponse>(json) }.getOrNull() ?: return
        val workerUrl = proxyRes.url?.takeIf { proxyRes.success == true && it.startsWith("http") } ?: return

        val workerHtml = runCatching {
            app.get(workerUrl, headers = mapOf("Referer" to referer), timeout = 12L).text
        }.getOrNull().orEmpty()
        val sessionJson = pixelSessionRegex.find(workerHtml)?.groupValues?.getOrNull(1) ?: return
        val session = runCatching { AppUtils.parseJson<PixeldrainSession>(sessionJson) }.getOrNull() ?: return
        if (!session.status.equals("ready", ignoreCase = true)) return

        val pdPageUrl = session.url?.takeIf { it.startsWith("http") } ?: return
        val pdId = pixelIdRegex.find(pdPageUrl)?.groupValues?.getOrNull(1) ?: return
        val pdHost = runCatching { URI(pdPageUrl).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "pixeldrain.dev"
        callback.invoke(
            newExtractorLink("Pixeldrain", "Pixeldrain$suffix", "https://$pdHost/api/file/$pdId") {
                this.type = ExtractorLinkType.VIDEO
                this.quality = qualityInt
            }
        )
    }

    private suspend fun resolveToxCloudEmbed(driveId: String, referer: String): String? {
        val body = """{"drive_id":"$driveId"}""".toRequestBody("application/json".toMediaType())
        val json = runCatching {
            app.post(
                "$mainUrl/request/toxcloud_proxy.php",
                requestBody = body,
                headers = mapOf(
                    "Referer" to referer,
                    "Accept" to "application/json"
                ),
                timeout = 20L
            ).text
        }.getOrNull().orEmpty()

        if (!json.trimStart().startsWith("{")) return null
        val parsed = runCatching { AppUtils.parseJson<ToxProxyResponse>(json) }.getOrNull() ?: return null
        return parsed.data?.embed_url?.takeIf { it.startsWith("http") }
            ?: parsed.data?.id?.takeIf { it.isNotEmpty() }?.let { "https://toxcloud.info/embed/$it" }
    }

    private suspend fun fetchToxServers(embedUrl: String): List<ToxServer> {
        val html = runCatching {
            app.get(embedUrl, headers = mapOf("Referer" to "$mainUrl/"), timeout = 20L).text
        }.getOrNull().orEmpty()
        val arrJson = toxServersRegex.find(html)?.groupValues?.getOrNull(1) ?: return emptyList()
        return runCatching { AppUtils.parseJson<Array<ToxServer>>(arrJson).toList() }.getOrElse { emptyList() }
    }

    private suspend fun resolveToxPlayHd(
        playUrl: String,
        qualityInt: Int,
        suffix: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val checkUrl = if (playUrl.contains("?")) "$playUrl&check=1" else "$playUrl?check=1"
        val json = runCatching { app.get(checkUrl, timeout = 12L).text }.getOrNull().orEmpty()
        if (!json.trimStart().startsWith("{")) return
        val status = runCatching { AppUtils.parseJson<ToxPlayStatus>(json) }.getOrNull() ?: return
        val streamUrl = status.streamUrl?.takeIf { status.ready == true && it.startsWith("http") } ?: return
        callback.invoke(
            newExtractorLink("ToxplayHD", "ToxplayHD$suffix", streamUrl) {
                this.quality = qualityInt
            }
        )
    }

    data class ToxProxyResponse(
        val success: Boolean? = null,
        val data: ToxProxyData? = null
    )

    data class ToxProxyData(
        val id: String? = null,
        val embed_url: String? = null
    )

    data class ToxServer(
        val key: String = "",
        val name: String = "",
        val url: String = ""
    )

    data class ToxPlayStatus(
        val ready: Boolean? = null,
        val streamUrl: String? = null
    )

    data class GdMaxInstantResponse(
        val success: Boolean? = null,
        val download_url: String? = null
    )

    data class MirrorProxyResponse(
        val success: Boolean? = null,
        val url: String? = null
    )

    data class PixeldrainSession(
        val status: String? = null,
        val url: String? = null
    )
}

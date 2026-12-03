package com.redowan

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI

class BBUploadDownload : BBUpload() {
    override val mainUrl: String = "https://download.bbupload.to"
}

open class BBUpload : ExtractorApi() {
    override val name: String = "BBUpload"
    override val mainUrl: String = "https://bbupload.to"
    override val requiresReferer = false

    private val qualityRegex = """\b(2160p|1440p|1080p|720p|480p|360p)\b""".toRegex(RegexOption.IGNORE_CASE)

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val uri = runCatching { URI(url) }.getOrNull() ?: return
        val slug = uri.query
            ?.split("&")
            ?.firstOrNull { it.startsWith("v=") }
            ?.substringAfter("v=")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return

        val base = "${uri.scheme}://${uri.authority}"
        val json = app.get(
            "$base/ajax.php?action=getdownload&data=$slug",
            headers = mapOf(
                "Referer" to url,
                "X-Requested-With" to "XMLHttpRequest"
            ),
            timeout = 30L
        ).text

        if (!json.trimStart().startsWith("{")) return
        val parsed = runCatching { AppUtils.parseJson<BbUploadResponse>(json) }.getOrNull() ?: return
        val downloadUrl = parsed.data?.downloadUrl?.takeIf { it.startsWith("http") } ?: return
        val fileName = parsed.data.FileName.orEmpty()
        val qualityStr = qualityRegex.find(fileName)?.groupValues?.getOrNull(1)
        val qualityInt = if (qualityStr != null) getQualityFromName(qualityStr) else Qualities.Unknown.value
        val label = qualityStr?.uppercase()?.let { "BBUpload [$it]" } ?: "BBUpload"

        callback.invoke(
            newExtractorLink(name, label, downloadUrl) {
                this.type = ExtractorLinkType.VIDEO
                this.referer = "$base/"
                this.quality = qualityInt
            }
        )
    }

    data class BbUploadResponse(
        val status: String? = null,
        val data: BbUploadData? = null
    )

    data class BbUploadData(
        val downloadUrl: String? = null,
        val FileName: String? = null
    )
}

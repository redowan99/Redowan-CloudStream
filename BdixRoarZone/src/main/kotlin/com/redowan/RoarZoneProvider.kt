package com.redowan

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.UUID

class RoarZoneProvider : MainAPI() {
    override var mainUrl = "http://160.187.56.254:8096"
    override var name = "(BDIX) RoarZone"
    override var lang = "bn"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val hasQuickSearch = false
    override val hasChromecastSupport = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.Cartoon,
        TvType.AsianDrama,
        TvType.Documentary,
        TvType.Others
    )

    override val mainPage = mainPageOf(
        "462860" to "Trending Movies",
        "462862" to "Trending Series",
        "276190" to "English Movies",
        "264103" to "Hindi Movies",
        "268386" to "South Indian Movies",
        "268388" to "Korean Movies",
        "329966" to "Animation Movies",
        "275358" to "Foreign Movies",
        "268390" to "Spanish Movies",
        "233902" to "TV Shows",
        "459899" to "TV Series Hindi",
        "313375" to "TV Series Korean",
        "276418" to "TV Shows Bangla"
    )

    private data class EmbySession(val userId: String, val token: String)

    private val authMutex = Mutex()
    private val deviceId = "cloudstream-roarzone-${UUID.randomUUID()}"
    private val embyAuthHeader =
        "MediaBrowser Client=\"CloudStream\", Device=\"Android\", DeviceId=\"$deviceId\", Version=\"1.0.0\""

    @Volatile
    private var cachedSession: EmbySession? = null

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val itemFields =
        "PrimaryImageAspectRatio,ProductionYear,CommunityRating,Genres,MediaSources"
    private val itemIdQueryRegex = Regex("""[?&]id=([A-Za-z0-9_-]+)""")

    private suspend fun getSession(forceRefresh: Boolean = false): EmbySession {
        if (!forceRefresh) {
            cachedSession?.let { return it }
        }
        return authMutex.withLock {
            if (!forceRefresh) {
                cachedSession?.let { return@withLock it }
            }
            val session = authenticateGuest()
            cachedSession = session
            session
        }
    }

    private suspend fun authenticateGuest(): EmbySession {
        val primary = tryAuthenticate("RoarZone_Guest")
        if (primary != null) return primary

        val publicUsersResp = app.get(
            "$mainUrl/Users/Public",
            headers = mapOf("X-Emby-Authorization" to embyAuthHeader),
            cacheTime = 0
        )
        if (publicUsersResp.code in 200..299) {
            val users = AppUtils.parseJson<Array<EmbyUser>>(publicUsersResp.text)
            val guestUser = users.firstOrNull { !it.hasPassword } ?: users.firstOrNull()
            if (guestUser != null) {
                tryAuthenticate(guestUser.name)?.let { return it }
            }
        }

        throw ErrorLoadingException("Failed to authenticate with RoarZone Emby server")
    }

    private suspend fun tryAuthenticate(username: String): EmbySession? {
        val payload = """{"Username":"${escapeJson(username)}","Pw":""}"""
        val resp = app.post(
            "$mainUrl/Users/AuthenticateByName",
            headers = mapOf(
                "X-Emby-Authorization" to embyAuthHeader,
                "Content-Type" to "application/json"
            ),
            requestBody = payload.toRequestBody(jsonMediaType)
        )
        if (resp.code !in 200..299) return null
        val auth = AppUtils.parseJson<EmbyAuthResponse>(resp.text)
        val token = auth.accessToken?.takeIf { it.isNotBlank() } ?: return null
        val userId = auth.user?.id?.takeIf { it.isNotBlank() } ?: return null
        return EmbySession(userId, token)
    }

    private suspend fun embyRequest(
        pathBuilder: (userId: String) -> String,
        postJsonBody: String? = null,
        cacheTimeMinutes: Int = 10
    ): NiceResponse {
        var session = getSession()
        repeat(2) { attempt ->
            val path = pathBuilder(session.userId)
            val fullUrl = if (path.startsWith("http")) path else "$mainUrl$path"
            val headers = buildMap {
                put("X-Emby-Token", session.token)
                put("X-Emby-Authorization", embyAuthHeader)
                if (postJsonBody != null) put("Content-Type", "application/json")
            }
            val resp = if (postJsonBody != null) {
                app.post(
                    fullUrl,
                    headers = headers,
                    requestBody = postJsonBody.toRequestBody(jsonMediaType)
                )
            } else {
                app.get(
                    fullUrl,
                    headers = headers,
                    cacheTime = cacheTimeMinutes
                )
            }
            if (resp.code == 401 && attempt == 0) {
                session = getSession(forceRefresh = true)
            } else {
                return resp
            }
        }
        throw ErrorLoadingException("Unauthorized response from RoarZone Emby server")
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val limit = 30
        val startIndex = ((page - 1).coerceAtLeast(0)) * limit
        val resp = embyRequest(
            pathBuilder = { userId ->
                "/Users/$userId/Items" +
                    "?ParentId=${request.data}" +
                    "&Recursive=true" +
                    "&IncludeItemTypes=Movie,Series" +
                    "&SortBy=DateCreated,SortName" +
                    "&SortOrder=Descending" +
                    "&StartIndex=$startIndex" +
                    "&Limit=$limit" +
                    "&Fields=$itemFields"
            },
            cacheTimeMinutes = 15
        )
        if (resp.code !in 200..299) {
            throw ErrorLoadingException("Failed to load ${request.name} (HTTP ${resp.code})")
        }
        val data = AppUtils.parseJson<EmbyItemsResponse>(resp.text)
        val items = data.items.mapNotNull(::toSearchResponse)
        val hasNext = (startIndex + data.items.size) < data.totalRecordCount
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val resp = embyRequest(
            pathBuilder = { userId ->
                "/Users/$userId/Items" +
                    "?SearchTerm=$encoded" +
                    "&Recursive=true" +
                    "&IncludeItemTypes=Movie,Series" +
                    "&Limit=40" +
                    "&Fields=$itemFields"
            },
            cacheTimeMinutes = 0
        )
        if (resp.code !in 200..299) return emptyList()
        return AppUtils.parseJson<EmbyItemsResponse>(resp.text)
            .items
            .mapNotNull(::toSearchResponse)
    }

    override suspend fun load(url: String): LoadResponse {
        val itemId = extractItemId(url)
            ?: throw ErrorLoadingException("Invalid RoarZone item URL: $url")

        val itemResp = embyRequest(
            pathBuilder = { userId -> "/Users/$userId/Items/$itemId" },
            cacheTimeMinutes = 15
        )
        if (itemResp.code !in 200..299) {
            throw ErrorLoadingException("Failed to load item $itemId (HTTP ${itemResp.code})")
        }
        val item = AppUtils.parseJson<EmbyItem>(itemResp.text)
        val canonicalUrl = itemWebUrl(item.id)
        val poster = buildPosterUrl(item, maxHeight = 900)
        val backdrop = buildBackdropUrl(item, maxWidth = 1280)
        val tags = item.genres
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .distinct()
            .takeIf { it.isNotEmpty() }
        val actors = buildActors(item)
        val recommendations = fetchRecommendations(item.id)
        val trailers = buildTrailerUrls(item)
        val plot = buildPlot(item)
        val ratingScore = item.communityRating?.let { Score.from10(it) }

        return if (item.type.equals("Series", ignoreCase = true)) {
            val episodes = fetchSeriesEpisodes(item.id)
            newTvSeriesLoadResponse(item.name, canonicalUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.year = item.productionYear
                this.plot = plot
                this.tags = tags
                this.score = ratingScore
                if (actors.isNotEmpty()) this.actors = actors
                if (recommendations.isNotEmpty()) this.recommendations = recommendations
                if (trailers.isNotEmpty()) addTrailer(trailers)
            }
        } else {
            newMovieLoadResponse(item.name, canonicalUrl, TvType.Movie, item.id) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.year = item.productionYear
                this.plot = plot
                this.duration = ticksToMinutes(item.runTimeTicks)
                this.tags = tags
                this.score = ratingScore
                if (actors.isNotEmpty()) this.actors = actors
                if (recommendations.isNotEmpty()) this.recommendations = recommendations
                if (trailers.isNotEmpty()) addTrailer(trailers)
            }
        }
    }

    private suspend fun fetchSeriesEpisodes(seriesId: String): List<com.lagradost.cloudstream3.Episode> {
        val epResp = embyRequest(
            pathBuilder = { userId ->
                "/Shows/$seriesId/Episodes" +
                    "?UserId=$userId" +
                    "&Fields=Overview,RunTimeTicks,MediaSources" +
                    "&Limit=2000"
            },
            cacheTimeMinutes = 15
        )
        if (epResp.code !in 200..299) return emptyList()
        val epData = AppUtils.parseJson<EmbyItemsResponse>(epResp.text)
        return epData.items.mapIndexed { idx, ep ->
            newEpisode(ep.id) {
                this.name = ep.name.trim().takeIf { it.isNotEmpty() }
                this.season = ep.parentIndexNumber ?: 1
                this.episode = ep.indexNumber ?: (idx + 1)
                this.description = ep.overview?.trim()?.takeIf { it.isNotEmpty() }
                this.runTime = ticksToMinutes(ep.runTimeTicks)
            }
        }
    }

    private suspend fun fetchRecommendations(itemId: String): List<SearchResponse> {
        return try {
            val resp = embyRequest(
                pathBuilder = { userId ->
                    "/Items/$itemId/Similar?UserId=$userId&Limit=12&Fields=$itemFields"
                },
                cacheTimeMinutes = 30
            )
            if (resp.code !in 200..299) return emptyList()
            AppUtils.parseJson<EmbyItemsResponse>(resp.text)
                .items
                .mapNotNull(::toSearchResponse)
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val itemId = extractItemId(data) ?: data.trim()
        if (itemId.isEmpty()) return false

        val playbackProfile = """
            {
              "DeviceProfile": {
                "MaxStreamingBitrate": 120000000,
                "DirectPlayProfiles": [
                  {"Container": "mp4,m4v,mkv,webm,mov,avi,ts", "Type": "Video"}
                ],
                "TranscodingProfiles": [
                  {
                    "Container": "ts",
                    "Type": "Video",
                    "AudioCodec": "aac,mp3,ac3,eac3",
                    "VideoCodec": "h264,hevc",
                    "Protocol": "hls"
                  }
                ]
              }
            }
        """.trimIndent()

        var mediaSources: List<EmbyMediaSource> = emptyList()
        val pbResp = embyRequest(
            pathBuilder = { userId -> "/Items/$itemId/PlaybackInfo?UserId=$userId" },
            postJsonBody = playbackProfile,
            cacheTimeMinutes = 0
        )
        if (pbResp.code in 200..299) {
            mediaSources = AppUtils.parseJson<EmbyPlaybackInfoResponse>(pbResp.text).mediaSources
        }

        if (mediaSources.isEmpty()) {
            val itemResp = embyRequest(
                pathBuilder = { userId -> "/Users/$userId/Items/$itemId" },
                cacheTimeMinutes = 0
            )
            if (itemResp.code in 200..299) {
                mediaSources = AppUtils.parseJson<EmbyItem>(itemResp.text).mediaSources
            }
        }

        if (mediaSources.isEmpty()) return false
        val token = getSession().token
        var emitted = false

        mediaSources.forEachIndexed { index, ms ->
            val sourceId = ms.id.ifBlank { "mediasource_$itemId" }
            emitSubtitles(itemId, sourceId, ms.mediaStreams, token, subtitleCallback)

            val videoStream = ms.mediaStreams.firstOrNull { it.type.equals("Video", ignoreCase = true) }
            val quality = inferQualityValue(videoStream)
            val labelSuffix = buildMediaSourceLabel(ms, videoStream, index, mediaSources.size)

            val directUrl = buildDirectStreamUrl(itemId, sourceId, ms, token)
            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name = "${this.name} [Direct$labelSuffix]",
                    url = directUrl,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.quality = quality
                }
            )
            emitted = true

            val hlsUrl = buildHlsUrl(itemId, sourceId, ms, token)
            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name = "${this.name} [HLS$labelSuffix]",
                    url = hlsUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.quality = quality
                }
            )
        }

        return emitted
    }

    private suspend fun emitSubtitles(
        itemId: String,
        mediaSourceId: String,
        streams: List<EmbyMediaStream>,
        token: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ) {
        val textCodecs = setOf("srt", "subrip", "vtt", "webvtt", "ass", "ssa")
        streams
            .filter { stream ->
                stream.type.equals("Subtitle", ignoreCase = true) && (
                    stream.isTextSubtitleStream ||
                        stream.supportsExternalStream ||
                        stream.codec?.lowercase() in textCodecs
                    )
            }
            .forEach { sub ->
                val ext = when (sub.codec?.lowercase()) {
                    "vtt", "webvtt" -> "vtt"
                    else -> "srt"
                }
                val subUrl =
                    "$mainUrl/Videos/$itemId/$mediaSourceId/Subtitles/${sub.index}/Stream.$ext?api_key=$token"
                val langBase = sub.displayLanguage?.takeIf { it.isNotBlank() }
                    ?: sub.language?.takeIf { it.isNotBlank() }
                    ?: "Subtitle"
                val titleExtra = sub.title?.trim()?.takeIf {
                    it.isNotEmpty() && !it.equals(langBase, ignoreCase = true)
                }
                val label = if (titleExtra != null) "$langBase ($titleExtra)" else langBase
                subtitleCallback.invoke(newSubtitleFile(label, subUrl))
            }
    }

    private fun buildDirectStreamUrl(
        itemId: String,
        mediaSourceId: String,
        ms: EmbyMediaSource,
        token: String
    ): String {
        val rawDirect = ms.directStreamUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (rawDirect != null) {
            val full = if (rawDirect.startsWith("http")) rawDirect else "$mainUrl$rawDirect"
            return if ("api_key=" in full) full else appendQueryParam(full, "api_key=$token")
        }
        val ext = ms.container?.trim()?.takeIf { it.isNotEmpty() }?.let { ".$it" } ?: ""
        return "$mainUrl/Videos/$itemId/stream$ext?Static=true&MediaSourceId=$mediaSourceId&api_key=$token"
    }

    private fun buildHlsUrl(
        itemId: String,
        mediaSourceId: String,
        ms: EmbyMediaSource,
        token: String
    ): String {
        val rawTranscode = ms.transcodingUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (rawTranscode != null) {
            val full = if (rawTranscode.startsWith("http")) rawTranscode else "$mainUrl$rawTranscode"
            return if ("api_key=" in full) full else appendQueryParam(full, "api_key=$token")
        }
        return "$mainUrl/Videos/$itemId/master.m3u8" +
            "?MediaSourceId=$mediaSourceId" +
            "&api_key=$token" +
            "&VideoCodec=h264,hevc" +
            "&AudioCodec=aac,mp3,ac3,eac3" +
            "&MaxStreamingBitrate=20000000"
    }

    private fun buildMediaSourceLabel(
        ms: EmbyMediaSource,
        videoStream: EmbyMediaStream?,
        index: Int,
        total: Int
    ): String {
        val parts = buildList {
            if (total > 1) add("#${index + 1}")
            videoStream?.height?.let { h ->
                when {
                    h >= 2160 -> add("4K")
                    h >= 1080 -> add("1080p")
                    h >= 720 -> add("720p")
                    h >= 480 -> add("480p")
                    else -> add("${h}p")
                }
            }
            ms.container?.uppercase()?.takeIf { it.isNotBlank() }?.let { add(it) }
            ms.size?.takeIf { it > 0 }?.let { bytes ->
                val gb = bytes / (1024.0 * 1024.0 * 1024.0)
                if (gb >= 1.0) {
                    add(String.format("%.2f GB", gb))
                } else {
                    val mb = bytes / (1024.0 * 1024.0)
                    add(String.format("%.0f MB", mb))
                }
            }
        }
        return if (parts.isNotEmpty()) " ${parts.joinToString(" · ")}" else ""
    }

    private fun toSearchResponse(item: EmbyItem): SearchResponse? {
        if (item.id.isBlank() || item.name.isBlank()) return null
        val url = itemWebUrl(item.id)
        val poster = buildPosterUrl(item, maxHeight = 600)
        val quality = inferSearchQuality(item)

        return if (item.type.equals("Series", ignoreCase = true)) {
            newTvSeriesSearchResponse(item.name, url, TvType.TvSeries) {
                this.posterUrl = poster
                this.quality = quality
            }
        } else if (item.type.equals("Movie", ignoreCase = true)) {
            newMovieSearchResponse(item.name, url, TvType.Movie) {
                this.posterUrl = poster
                this.year = item.productionYear
                this.quality = quality
            }
        } else {
            null
        }
    }

    private fun buildPosterUrl(item: EmbyItem, maxHeight: Int): String? {
        item.imageTags?.primary?.takeIf { it.isNotBlank() }?.let { tag ->
            return "$mainUrl/Items/${item.id}/Images/Primary?tag=$tag&maxHeight=$maxHeight&quality=90"
        }
        item.imageTags?.thumb?.takeIf { it.isNotBlank() }?.let { tag ->
            return "$mainUrl/Items/${item.id}/Images/Thumb?tag=$tag&maxHeight=$maxHeight&quality=90"
        }
        item.backdropImageTags.firstOrNull()?.takeIf { it.isNotBlank() }?.let { tag ->
            return "$mainUrl/Items/${item.id}/Images/Backdrop/0?tag=$tag&maxHeight=$maxHeight&quality=90"
        }
        item.imageTags?.banner?.takeIf { it.isNotBlank() }?.let { tag ->
            return "$mainUrl/Items/${item.id}/Images/Banner?tag=$tag&maxHeight=$maxHeight&quality=90"
        }
        return null
    }

    private fun buildBackdropUrl(item: EmbyItem, maxWidth: Int): String? {
        val tag = item.backdropImageTags.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return "$mainUrl/Items/${item.id}/Images/Backdrop/0?tag=$tag&maxWidth=$maxWidth&quality=90"
    }

    private fun buildActors(item: EmbyItem): List<ActorData> {
        return item.people
            .filter { person ->
                person.name.isNotBlank() &&
                    (person.type == null || person.type.equals("Actor", ignoreCase = true))
            }
            .take(20)
            .map { person ->
                val imgUrl = person.primaryImageTag?.takeIf { it.isNotBlank() && person.id.isNotBlank() }?.let { tag ->
                    "$mainUrl/Items/${person.id}/Images/Primary?tag=$tag&maxHeight=400&quality=90"
                }
                ActorData(
                    actor = Actor(person.name, imgUrl),
                    roleString = person.role?.trim()?.takeIf { it.isNotEmpty() }
                )
            }
    }

    private fun buildTrailerUrls(item: EmbyItem): List<String> {
        return item.remoteTrailers
            .mapNotNull { trailer ->
                val raw = trailer.url?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                if (raw.startsWith("http://", ignoreCase = true)) {
                    "https://${raw.substring(7)}"
                } else {
                    raw
                }
            }
            .distinct()
    }

    private fun buildPlot(item: EmbyItem): String? {
        val metaLines = buildList {
            item.officialRating?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Rated: $it") }
            val ms = item.mediaSources.firstOrNull()
            val videoInfo = ms?.mediaStreams
                ?.firstOrNull { it.type.equals("Video", ignoreCase = true) }
                ?.displayTitle
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val containerInfo = item.container?.uppercase()?.takeIf { it.isNotEmpty() }
            val formatLine = listOfNotNull(videoInfo, containerInfo).joinToString(" · ")
            if (formatLine.isNotEmpty()) add("Format: $formatLine")

            val audioLangs = ms?.mediaStreams
                ?.filter { it.type.equals("Audio", ignoreCase = true) }
                ?.mapNotNull { it.displayLanguage?.trim()?.takeIf(String::isNotEmpty) ?: it.language?.uppercase() }
                ?.distinct()
                ?.takeIf { it.isNotEmpty() }
            audioLangs?.let { add("Audio: ${it.joinToString(", ")}") }
        }

        val sections = buildList {
            if (metaLines.isNotEmpty()) add(metaLines.joinToString("<br>"))
            item.overview?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        return sections.joinToString("<br><br>").ifEmpty { null }
    }

    private fun inferSearchQuality(item: EmbyItem): SearchQuality? {
        val height = item.mediaSources
            .firstOrNull()
            ?.mediaStreams
            ?.firstOrNull { it.type.equals("Video", ignoreCase = true) }
            ?.height
            ?: return null
        return when {
            height >= 2160 -> SearchQuality.FourK
            height >= 720 -> SearchQuality.HD
            else -> null
        }
    }

    private fun inferQualityValue(videoStream: EmbyMediaStream?): Int {
        val height = videoStream?.height ?: return Qualities.Unknown.value
        return when {
            height >= 2160 -> Qualities.P2160.value
            height >= 1440 -> Qualities.P1440.value
            height >= 1080 -> Qualities.P1080.value
            height >= 720 -> Qualities.P720.value
            height >= 480 -> Qualities.P480.value
            height >= 360 -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }

    private fun itemWebUrl(itemId: String): String = "$mainUrl/web/index.html#!/item?id=$itemId"

    private fun extractItemId(urlOrId: String): String? {
        val trimmed = urlOrId.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("http", ignoreCase = true)) {
            return trimmed
        }
        itemIdQueryRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        return trimmed.substringAfterLast('/').substringBefore('?').takeIf { it.isNotBlank() }
    }

    private fun ticksToMinutes(ticks: Long?): Int? {
        if (ticks == null || ticks <= 0L) return null
        val mins = (ticks / 600_000_000L).toInt()
        return mins.takeIf { it > 0 }
    }

    private fun appendQueryParam(url: String, param: String): String {
        val sep = if ('?' in url) '&' else '?'
        return "$url$sep$param"
    }

    private fun escapeJson(value: String): String {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
    }
}

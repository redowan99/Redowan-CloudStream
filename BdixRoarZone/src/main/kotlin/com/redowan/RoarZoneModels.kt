package com.redowan

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyAuthResponse(
    @JsonProperty("User") val user: EmbyUser? = null,
    @JsonProperty("AccessToken") val accessToken: String? = null,
    @JsonProperty("ServerId") val serverId: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyUser(
    @JsonProperty("Id") val id: String = "",
    @JsonProperty("Name") val name: String = "",
    @JsonProperty("HasPassword") val hasPassword: Boolean = true
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyItemsResponse(
    @JsonProperty("Items") val items: List<EmbyItem> = emptyList(),
    @JsonProperty("TotalRecordCount") val totalRecordCount: Int = 0
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyItem(
    @JsonProperty("Id") val id: String = "",
    @JsonProperty("Name") val name: String = "",
    @JsonProperty("OriginalTitle") val originalTitle: String? = null,
    @JsonProperty("ServerId") val serverId: String? = null,
    @JsonProperty("Type") val type: String = "",
    @JsonProperty("CollectionType") val collectionType: String? = null,
    @JsonProperty("Overview") val overview: String? = null,
    @JsonProperty("ProductionYear") val productionYear: Int? = null,
    @JsonProperty("CommunityRating") val communityRating: Double? = null,
    @JsonProperty("OfficialRating") val officialRating: String? = null,
    @JsonProperty("RunTimeTicks") val runTimeTicks: Long? = null,
    @JsonProperty("Container") val container: String? = null,
    @JsonProperty("Genres") val genres: List<String> = emptyList(),
    @JsonProperty("IndexNumber") val indexNumber: Int? = null,
    @JsonProperty("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @JsonProperty("ImageTags") val imageTags: EmbyImageTags? = null,
    @JsonProperty("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    @JsonProperty("People") val people: List<EmbyPerson> = emptyList(),
    @JsonProperty("MediaSources") val mediaSources: List<EmbyMediaSource> = emptyList(),
    @JsonProperty("RemoteTrailers") val remoteTrailers: List<EmbyTrailer> = emptyList()
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyTrailer(
    @JsonProperty("Url") val url: String? = null,
    @JsonProperty("Name") val name: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyImageTags(
    @JsonProperty("Primary") val primary: String? = null,
    @JsonProperty("Thumb") val thumb: String? = null,
    @JsonProperty("Banner") val banner: String? = null,
    @JsonProperty("Logo") val logo: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyPerson(
    @JsonProperty("Name") val name: String = "",
    @JsonProperty("Id") val id: String = "",
    @JsonProperty("Role") val role: String? = null,
    @JsonProperty("Type") val type: String? = null,
    @JsonProperty("PrimaryImageTag") val primaryImageTag: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyPlaybackInfoResponse(
    @JsonProperty("MediaSources") val mediaSources: List<EmbyMediaSource> = emptyList(),
    @JsonProperty("PlaySessionId") val playSessionId: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyMediaSource(
    @JsonProperty("Id") val id: String = "",
    @JsonProperty("Name") val name: String? = null,
    @JsonProperty("Container") val container: String? = null,
    @JsonProperty("Size") val size: Long? = null,
    @JsonProperty("Bitrate") val bitrate: Long? = null,
    @JsonProperty("DirectStreamUrl") val directStreamUrl: String? = null,
    @JsonProperty("TranscodingUrl") val transcodingUrl: String? = null,
    @JsonProperty("SupportsDirectPlay") val supportsDirectPlay: Boolean = false,
    @JsonProperty("SupportsDirectStream") val supportsDirectStream: Boolean = false,
    @JsonProperty("MediaStreams") val mediaStreams: List<EmbyMediaStream> = emptyList()
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class EmbyMediaStream(
    @JsonProperty("Type") val type: String = "",
    @JsonProperty("Index") val index: Int = 0,
    @JsonProperty("Codec") val codec: String? = null,
    @JsonProperty("Language") val language: String? = null,
    @JsonProperty("DisplayLanguage") val displayLanguage: String? = null,
    @JsonProperty("DisplayTitle") val displayTitle: String? = null,
    @JsonProperty("Title") val title: String? = null,
    @JsonProperty("Height") val height: Int? = null,
    @JsonProperty("Width") val width: Int? = null,
    @JsonProperty("IsDefault") val isDefault: Boolean = false,
    @JsonProperty("IsTextSubtitleStream") val isTextSubtitleStream: Boolean = false,
    @JsonProperty("SupportsExternalStream") val supportsExternalStream: Boolean = false
)

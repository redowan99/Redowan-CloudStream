package com.redowan

data class PageData(
    val posts: List<Post> = emptyList(),
    val pagination: Pagination? = null
)

data class Pagination(
    val total: Int = 0,
    val active: Int = 1,
    val limit: Int = 20,
    val pages: Int = 1
)

data class Post(
    val id: Int = 0,
    val type: String = "",
    val imageSm: String = "",
    val title: String = "",
    val name: String? = null,
    val quality: String? = null,
    val year: String? = null,
    val categories: List<CategoryInfo> = emptyList()
)

data class Data(
    val type: String = "",
    val imageSm: String = "",
    val title: String = "",
    val image: String = "",
    val metaData: String? = null,
    val name: String = "",
    val quality: String? = null,
    val year: String? = null,
    val watchTime: String? = null,
    val categories: List<CategoryInfo> = emptyList()
)

data class CategoryInfo(
    val id: Int = 0,
    val name: String = "",
    val type: String? = null
)

data class TvSeries(
    val content: List<Content> = emptyList()
)

data class Content(
    val episodes: List<EpisodeData> = emptyList(),
    val seasonName: String = ""
)

data class EpisodeData(
    val link: String = "",
    val title: String = ""
)

data class Movies(
    val content: String? = null
)

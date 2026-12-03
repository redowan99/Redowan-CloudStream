// use an integer for version numbers
version = 1

android {
    namespace = "com.redowan.cinedoze"
}

cloudstream {
    description = "CineDoze Movies & Web Series"
    authors = listOf("Redowan")

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     */
    status = 1

    tvTypes = listOf(
        "NSFW",
        "Movie",
        "TvSeries",
        "Anime",
        "AnimeMovie",
        "AsianDrama"
    )
    language = "bn"

    iconUrl = "https://cinedoze.me/wp-content/uploads/2024/05/cropped-4980085-192x192.png"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

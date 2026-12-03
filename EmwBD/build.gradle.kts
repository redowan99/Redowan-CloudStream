// use an integer for version numbers
version = 21

android {
    namespace = "com.redowan"
}

cloudstream {
    description = "Movie website in Bangladesh"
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
        "Movie",
        "TvSeries",
        "AnimeMovie",
        "AsianDrama",
        "NSFW"
    )
    language = "bn"

    iconUrl = "https://www.emwbd.site/wp-content/uploads/2025/12/cropped-ChatGPT-Image-Dec-9-2025-12_45_24-PM-192x192.png"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

// use an integer for version numbers
version = 7

android {
    namespace = "com.redowan"
}

cloudstream {
    description = "720p Movies, 1080p movies, Dual Audio Movies, Hindi Dubbed Series, Hollywood Movies"
    authors = listOf("salman731,Redowan")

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
        "NSFW",
    )
    language = "hi"

    iconUrl = "https://themoviesflix.talk/wp-content/uploads/2025/09/moviesflix-favicon.png"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

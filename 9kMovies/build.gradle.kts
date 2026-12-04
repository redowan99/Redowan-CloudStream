// use an integer for version numbers
version = 15

android {
    namespace = "com.redowan"
}

cloudstream {
    description = "9kMovies (Info & Org) - Bollywood, Dual Audio & South Indian Movies"
    authors = listOf("Redowan")

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     * */
    status = 1 // will be 3 if unspecified

    tvTypes = listOf(
        "Movie",
        "TvSeries"
    )
    language = "hi"

    iconUrl = "https://9kmovies.info/wp-content/uploads/2025/12/cropped-9kmovies-logo-150x150.png"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

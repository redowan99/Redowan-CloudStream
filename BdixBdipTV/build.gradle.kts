// use an integer for version numbers
version = 13

android {
    namespace = "com.redowan"
}

cloudstream {
    description = "BDIX Live Tv in Bangladesh"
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
        "Live", "TvSeries"
    )
    language = "bn"

    iconUrl = "http://tv.bdiptv.net/assets/images/Live1.jpeg"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

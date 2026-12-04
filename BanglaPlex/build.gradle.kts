// use an integer for version numbers
version = 4

android {
    namespace = "com.redowan.banglaplex"
}

cloudstream {
    description = "BanglaPlex Movies & Web Series"
    authors = listOf("Redowan")

    status = 1

    tvTypes = listOf(
        "Movie",
        "TvSeries"
    )
    language = "bn"

    iconUrl = "https://banglaplex.one/uploads/system_logo/favicon_61916a9838d38.png"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

version = 1

android {
    namespace = "com.redowan"
}

cloudstream {
    description = "SouthFreak movies and web series in Hindi, Bengali, Tamil, Telugu, Malayalam and Kannada"
    authors = listOf("Redowan")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    language = "hi"
    iconUrl = "https://southfreak.app/wp-content/uploads/2018/11/7.png"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

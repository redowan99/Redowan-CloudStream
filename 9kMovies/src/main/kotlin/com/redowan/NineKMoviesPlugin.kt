package com.redowan

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class NineKMoviesPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(NineKMoviesProvider())
        registerMainAPI(NineKMoviesOrgProvider())
        registerExtractorAPI(UploadFlix())
        registerExtractorAPI(UploadFlixNet())
        registerExtractorAPI(WatchOnlineMom())
        registerExtractorAPI(HubCloud())
        registerExtractorAPI(HubCloudFoo())
        registerExtractorAPI(GDFlix())
        registerExtractorAPI(GDFlixNew10())
        registerExtractorAPI(GDFlixVip())
        registerExtractorAPI(GDFlixCfd2())
        registerExtractorAPI(GDFlixCfd3())
        registerExtractorAPI(GDFlixCfd4())
        registerExtractorAPI(StreamTapeSite())
        registerExtractorAPI(StreamTapeTo())
        registerExtractorAPI(StreamTapeToTld())
        registerExtractorAPI(DoodLi())
    }
}

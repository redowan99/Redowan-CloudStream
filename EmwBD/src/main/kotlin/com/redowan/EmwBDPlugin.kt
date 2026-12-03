package com.redowan

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class EmwBDPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(EmwBDProvider())
        registerExtractorAPI(ECloud())
        registerExtractorAPI(Do7go())
        registerExtractorAPI(Doply())
        registerExtractorAPI(Movearnpre())
        registerExtractorAPI(Morencius())
        registerExtractorAPI(Miiiixdrop())
    }
}

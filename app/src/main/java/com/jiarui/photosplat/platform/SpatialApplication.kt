package com.jiarui.photosplat.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.jiarui.photosplat.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}

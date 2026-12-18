package com.jiarui.shijing.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.jiarui.shijing.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}

package com.jiarui.photosplat.platform

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 图片选择结果的中转（Activity onActivityResult -> Compose）。 */
object UploadPicker {
    /** 不要用 1001：LaunchActivity 的眼动权限请求占用了同一个 code。 */
    const val REQUEST_CODE = 2001

    var uri: Uri? by mutableStateOf(null)
        private set

    /** 每次回传自增：重复选同一张图也能触发 Compose 刷新。 */
    var revision by mutableIntStateOf(0)
        private set

    fun set(value: Uri?) {
        uri = value
        revision++
    }

    fun consume(): Uri? {
        val u = uri
        uri = null
        return u
    }
}

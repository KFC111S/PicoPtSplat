package com.jiarui.photosplat.data

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 「生成」窗口的底图。
 *
 * 不能放在 Composable 的 remember 里：Stage → 生成窗口来回跳会重建内容，
 * 局部状态丢掉后退出切割就会变成"没有可用的改图底图"。
 */
object UploadSession {
    var preview: Bitmap? by mutableStateOf(null)
        private set

    var sourceName: String by mutableStateOf("")
        private set

    /** 每次换图自增，UI 靠它强制刷新（重复选同一张图也会生效）。 */
    var revision by mutableIntStateOf(0)
        private set

    fun set(bitmap: Bitmap, name: String) {
        preview = bitmap
        sourceName = name
        revision++
    }
}

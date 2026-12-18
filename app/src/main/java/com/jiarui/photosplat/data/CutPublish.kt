package com.jiarui.photosplat.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 看模型点「AI 改图」/「去 AI 改图」时，把当前模型的图片交给「生成」窗口替换为原图。
 *
 * 用 revision 计数触发（和 BubbleController 一样），而不是拿 [pendingFile] 当 key：
 * consume() 会把 pendingFile 置空，若用它当 LaunchedEffect 的 key，
 * 同一张图重复发布或置空/再设的竞态会导致 effect 不触发，生成窗口就收不到图。
 */
object CutPublish {
    var pendingFile: String? by mutableStateOf(null)
        private set

    /** 每次 publish 自增，UI 靠它可靠触发（重复同一路径也生效）。 */
    var revision by mutableIntStateOf(0)
        private set

    fun publish(path: String) {
        pendingFile = path
        revision++
    }

    fun consume(): String? {
        val path = pendingFile
        pendingFile = null
        return path
    }
}

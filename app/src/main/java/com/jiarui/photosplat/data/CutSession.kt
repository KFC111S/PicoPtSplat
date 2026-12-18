package com.jiarui.photosplat.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 最近一次裁切的结果，供生成窗口显示切割图案、后续接图文生图使用。 */
object CutSession {
    var jobId: String? by mutableStateOf(null)
        private set

    /** 原始模型本地路径（<id>.ply）。 */
    var originalPath: String? by mutableStateOf(null)
        private set

    /** 裁切后模型本地路径（<id>_cut.ply）。 */
    var cutModelPath: String? by mutableStateOf(null)
        private set

    /** 服务端渲染的裁切结果预览图（本地 PNG）。 */
    var previewFile: String? by mutableStateOf(null)
        private set

    var title: String by mutableStateOf("")

    fun update(
        jobId: String,
        originalPath: String?,
        cutModelPath: String?,
        previewFile: String?,
        title: String,
    ) {
        this.jobId = jobId
        this.originalPath = originalPath
        this.cutModelPath = cutModelPath
        this.previewFile = previewFile
        this.title = title
    }

    fun setPreview(previewFile: String?) {
        this.previewFile = previewFile
    }

    fun clear() {
        jobId = null
        originalPath = null
        cutModelPath = null
        previewFile = null
        title = ""
    }
}

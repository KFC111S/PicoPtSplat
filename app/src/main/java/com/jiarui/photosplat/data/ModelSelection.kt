package com.jiarui.photosplat.data

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 当前要在模型 Stage 里展示的模型。
 *
 * 关键点：Stage 只在“还没打开”时 openStage；已经打开时只更新这里的 bundle，
 * 让 Stage 内容原地换模型，从而保持 Stage 的初始空间锚点不变，模型不会每次都跳到头显前方。
 */
object ModelSelection {
    var bundle: Bundle? by mutableStateOf(null)
        private set

    /** 每次选择自增，用于强制重建 Stage 里的模型实体与状态。 */
    var sessionId by mutableIntStateOf(0)
        private set

    /** 模型 Stage 当前是否处于打开状态（由 Stage 内容维护）。 */
    var stageOpen by mutableStateOf(false)

    /** 一次性标记：Stage 打开/切换模型后自动进入空间切割。 */
    private var pendingCut = false

    fun select(bundle: Bundle) {
        this.bundle = bundle
        sessionId++
    }

    /** 「生成」窗口点「切割」时置位，Stage 加载完模型后消费。 */
    fun requestCut() {
        pendingCut = true
    }

    fun consumeCut(): Boolean {
        val value = pendingCut
        pendingCut = false
        return value
    }
}

package com.jiarui.photosplat.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 应用当前是否为了手势而打开了 Full Space（空白 Stage）。
 * 默认 false：保持 Shared Space，PICO 系统层和其他应用正常可见。
 */
object SpaceMode {
    var gestureMode by mutableStateOf(false)
        private set

    /** 浏览器窗口是否开着（它依赖 Full Space 才有手势数据）。 */
    var browserOpen by mutableStateOf(false)
        private set

    fun enter() {
        gestureMode = true
    }

    fun exit() {
        gestureMode = false
    }

    fun onBrowserOpened() {
        browserOpen = true
    }

    fun onBrowserClosed() {
        browserOpen = false
    }

    /** 进模型前被我们隐藏的窗口 id，退出时要按原样恢复。 */
    private val hiddenWindows = mutableListOf<String>()

    fun rememberHidden(id: String) {
        if (!hiddenWindows.contains(id)) hiddenWindows.add(id)
    }

    /** 取出并清空隐藏列表（谁来恢复谁负责消费）。 */
    fun takeHidden(): List<String> {
        val copy = hiddenWindows.toList()
        hiddenWindows.clear()
        return copy
    }
}

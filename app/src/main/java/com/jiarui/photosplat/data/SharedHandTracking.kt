package com.jiarui.photosplat.data

import com.pico.spatial.tracking.hand.HandTrackingProvider

/**
 * 全局共享的手部追踪。
 *
 * 实测多个 HandTrackingProvider 各自 start/stop 会互相影响：浏览器窗口关闭时
 * OkGesture 的 provider.stop() 会把整个手部追踪停掉，导致刚打开的模型 Stage 里
 * 另一个 provider 的 latestData 冻结在最后一帧，照片卡片就无法捏合抓取。
 * 这里用一个全局实例 + 引用计数，只有最后一个使用者释放时才真正 stop。
 */
object SharedHandTracking {
    val provider: HandTrackingProvider = HandTrackingProvider()

    private var refs = 0
    private var started = false

    @Synchronized
    fun acquire(): Any? {
        refs++
        if (!started) {
            started = true
            return runCatching { provider.start() }.getOrNull()
        }
        return null
    }

    @Synchronized
    fun release() {
        if (refs > 0) refs--
        if (refs == 0 && started) {
            started = false
            runCatching { provider.stop() }
        }
    }
}

package com.jiarui.photosplat.platform

import android.content.Context
import android.util.Log
import com.pico.spatial.core.container.SpaceState
import com.pico.spatial.core.container.getSelfSpaceState
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import kotlinx.coroutines.delay

private const val TAG = "PhotoSplat"

/**
 * 关闭当前 Stage 并回到共享空间（Shared Space）。
 *
 * 打开 Stage 会让应用进入独占空间（Full Space），PICO 系统 UI 会被隐藏；
 * 看完模型必须用这个方法退出，才能回到共享空间、重新看到系统桌面和画廊窗口。
 */
suspend fun SpatialNavigator.exitToSharedSpace(context: Context) {
    runCatching { closeStage() }
    // 等系统完成空间切换，日志里能看到最终状态
    repeat(30) {
        val state = runCatching { context.getSelfSpaceState() }.getOrNull()
        if (state == null || state == SpaceState.SHARED_SPACE) {
            Log.i(TAG, "back to shared space: $state")
            return
        }
        delay(100)
    }
    Log.w(TAG, "still not shared space: ${context.getSelfSpaceState()}")
}

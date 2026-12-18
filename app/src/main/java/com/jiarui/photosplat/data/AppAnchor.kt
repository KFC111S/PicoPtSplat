package com.jiarui.photosplat.data

import com.pico.spatial.core.ecs.Entity

/**
 * 应用启动时默认窗口（画廊）的坐标空间。
 *
 * HMD 追踪只在 Full Space 有数据，Shared Space 里拿不到应用启动时的头位；
 * 但默认窗口本身就在应用启动位置（用户前方约 1.75m）。
 * 在画廊里放一个 1dp 的 SpatialView，把它的坐标空间存下来，
 * 进 Stage 后再换算成 Stage 坐标，就能把照片放回应用刚启动的位置。
 */
object AppAnchor {
    /** 画廊窗口里那个 1dp SpatialView 的根实体（位于窗口中心）。 */
    var windowRoot: Entity? = null
        private set

    fun setWindowRoot(root: Entity) {
        if (windowRoot == null) windowRoot = root
    }
}

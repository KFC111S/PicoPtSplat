package com.jiarui.photosplat.data

/**
 * 调试开关。通过启动 Intent 打开，例如：
 * `adb shell am start -n com.jiarui.photosplat/.platform.LaunchActivity --ez autoPickup true`
 *
 * 注意：autoPickup 是用 getBooleanExtra 读的，Intent 必须用 `--ez` 传布尔值；
 * 用 `--es` 传进来会被当成字符串，getBooleanExtra 读出来是 false（开关静默失效）。
 *
 * autoPickup：打开模型后自动走一遍「捏合 → 粒子飞向手心 → 张开手展开」，
 * 方便在没有手势的条件下测帧率和录屏。
 */
object DebugFlags {
    var autoPickup: Boolean = false
}

package com.jiarui.photosplat.platform

import android.os.Build

/** 是否运行在模拟器上（用来只在模拟器显示调试用的键盘截图按钮）。 */
fun isEmulatorDevice(): Boolean {
    val fp = Build.FINGERPRINT.orEmpty()
    val model = Build.MODEL.orEmpty()
    val product = Build.PRODUCT.orEmpty()
    val hardware = Build.HARDWARE.orEmpty()
    return fp.startsWith("generic") ||
        fp.contains("emulator") ||
        model.contains("sdk", ignoreCase = true) ||
        model.contains("Emulator", ignoreCase = true) ||
        product.contains("sdk", ignoreCase = true) ||
        product.contains("emulator", ignoreCase = true) ||
        hardware.contains("goldfish") ||
        hardware.contains("ranchu")
}

/** 硬件键盘快捷键桥：浏览器窗口获得焦点时按 Y 等同 OK 手势截图，方便模拟器/电脑上测试。 */
object KeyShortcut {
    @Volatile
    var onScreenshot: (() -> Unit)? = null

    fun triggerScreenshot(): Boolean {
        val callback = onScreenshot ?: return false
        callback()
        return true
    }
}

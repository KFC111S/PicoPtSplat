package com.jiarui.photosplat.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/**
 * Spatial 窗口里的 LocalContext 常常是包了一层的 ContextWrapper，
 * 直接 context as? Activity 会转成 null，导致 startActivityForResult 静默失败。
 */
fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c != null) {
        if (c is Activity) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}

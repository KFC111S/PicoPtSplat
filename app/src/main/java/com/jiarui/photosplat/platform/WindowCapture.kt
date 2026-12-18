package com.jiarui.photosplat.platform

import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

private const val TAG = "PhotoSplat"

/** 一次截图的结果：位图用于即时预览，文件用于后续上传/回顾。 */
data class CaptureResult(val bitmap: Bitmap, val file: File?)

/**
 * 截取窗口画面（回退路径）。视频帧请优先走页面 canvas 取帧。
 */
fun captureWindow(
    activity: Activity,
    crop: Rect? = null,
    root: View? = null,
    onResult: (CaptureResult?) -> Unit,
) {
    val videoSurface = root?.let { findSurfaceView(it) } ?: findSurfaceView(activity.window.decorView)
    if (videoSurface != null) {
        captureSurface(videoSurface) { bitmap ->
            if (bitmap != null) {
                onResult(CaptureResult(bitmap, null))
            } else {
                Log.w(TAG, "surface capture failed, fallback to window")
                captureWindowArea(activity, crop, onResult)
            }
        }
        return
    }
    captureWindowArea(activity, crop, onResult)
}

private fun captureSurface(surfaceView: SurfaceView, onDone: (Bitmap?) -> Unit) {
    val width = surfaceView.width
    val height = surfaceView.height
    if (width <= 0 || height <= 0) {
        onDone(null)
        return
    }
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    PixelCopy.request(
        surfaceView,
        bitmap,
        { result ->
            if (result == PixelCopy.SUCCESS) onDone(bitmap) else onDone(null)
        },
        Handler(Looper.getMainLooper()),
    )
}

private fun captureWindowArea(activity: Activity, crop: Rect?, onResult: (CaptureResult?) -> Unit) {
    val window = activity.window
    val view = window.decorView
    val bounds = Rect(0, 0, view.width, view.height)
    val area = crop?.takeIf { bounds.intersect(it) } ?: bounds
    if (area.width() <= 0 || area.height() <= 0) {
        onResult(null)
        return
    }

    val bitmap = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
    PixelCopy.request(
        window,
        area,
        bitmap,
        { result ->
            if (result == PixelCopy.SUCCESS) onResult(CaptureResult(bitmap, null)) else onResult(null)
        },
        Handler(Looper.getMainLooper()),
    )
}

private fun findSurfaceView(view: View): SurfaceView? {
    if (view is SurfaceView && view.width > 0 && view.height > 0) return view
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            findSurfaceView(view.getChildAt(i))?.let { return it }
        }
    }
    return null
}

/**
 * 保存截图：只压缩一次 PNG，写应用私有目录 + 系统图库 DCIM/Screenshots。
 * 耗时操作，调用方必须放在 IO 线程。
 */
fun saveCapture(activity: Activity, bitmap: Bitmap): File? {
    val name = "capture_${System.currentTimeMillis()}.png"
    val bytes = runCatching {
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }.onFailure { Log.e(TAG, "compress failed", it) }.getOrNull() ?: return null

    val file = runCatching {
        val dir = File(activity.filesDir, "captures").apply { mkdirs() }
        File(dir, name).also { target ->
            FileOutputStream(target).use { it.write(bytes) }
        }
    }.onFailure { Log.e(TAG, "save private capture failed", it) }.getOrNull()

    runCatching {
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_DCIM}/Screenshots",
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            Log.i(TAG, "capture saved to gallery: $uri")
        }
    }.onFailure { Log.e(TAG, "save gallery capture failed", it) }

    return file
}

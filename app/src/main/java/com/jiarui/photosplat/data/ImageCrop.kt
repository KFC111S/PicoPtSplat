package com.jiarui.photosplat.data

import android.graphics.Bitmap

/**
 * 裁掉预览图四周的纯色黑边，让内容填满画面。
 *
 * 切割预览是服务端用「原始模型的相机」渲染的，切完只剩一小块点时，
 * 图片大部分是深色背景（如 760×760 里内容只占中间 350×280）。
 * 送回生成窗口当原图前裁掉黑边，AI 改图参考图也更清晰。
 */
object ImageCrop {
    /** 内容边界小于这个比例才裁（避免把正常照片误裁）。 */
    private const val MIN_FILL = 0.92f
    /** 亮度阈值：RGB 之和低于它视为背景。 */
    private const val LUM_SUM = 150
    /** 裁剪后保留的边距（占内容尺寸比例）。 */
    private const val MARGIN = 0.03f

    fun cropDarkBorders(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 32 || h < 32) return src

        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val c = pixels[row + x]
                val a = (c ushr 24) and 0xff
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff
                if (a > 40 && (r + g + b) > LUM_SUM) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return src

        val contentW = maxX - minX + 1
        val contentH = maxY - minY + 1
        // 内容本来就基本填满 → 不是带黑边的切割预览，原样返回
        if (contentW >= w * MIN_FILL && contentH >= h * MIN_FILL) return src

        val mx = (contentW * MARGIN).toInt().coerceAtLeast(2)
        val my = (contentH * MARGIN).toInt().coerceAtLeast(2)
        val x0 = (minX - mx).coerceAtLeast(0)
        val y0 = (minY - my).coerceAtLeast(0)
        val x1 = (maxX + mx).coerceAtMost(w - 1)
        val y1 = (maxY + my).coerceAtMost(h - 1)
        return Bitmap.createBitmap(src, x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }
}

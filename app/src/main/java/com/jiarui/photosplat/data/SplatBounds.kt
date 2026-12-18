package com.jiarui.photosplat.data

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "PhotoSplat"

/**
 * 用分位数算"占多数的那坨点"的包围盒。
 *
 * 为什么不用 getVisualBounds：SHARP 重建里常有少量飞到几十米外的离群高斯，
 * min/max 会被它们拉爆——实测一个房间模型量出 22 × 25 × **122 米**，
 * 中心还偏到 z=-65m，结果碰撞盒把用户整个罩住、射线也打不到模型。
 *
 * 这里取每轴 2%~98% 分位，剔掉长尾，剩下的才对应"看得见的模型"。
 */
object SplatBounds {

    /** 返回 [minX,minY,minZ,maxX,maxY,maxZ]（模型局部坐标系）；解析失败返回 null。 */
    fun compute(src: File, keep: Float = 0.88f): FloatArray? {
        if (!src.isFile || src.length() < 1024) return null
        return runCatching {
            val bytes = src.readBytes()
            val marker = "end_header".toByteArray(Charsets.ISO_8859_1)
            var headEnd = -1
            for (i in 0..bytes.size - marker.size) {
                var hit = true
                for (j in marker.indices) if (bytes[i + j] != marker[j]) { hit = false; break }
                if (hit) {
                    headEnd = i + marker.size
                    // 只吃掉 end_header 自身的换行（LF 或 CRLF）：二进制数据首字节可能是 0x0A/0x0D，不能被当作换行跳过
                    if (headEnd < bytes.size && bytes[headEnd] == '\r'.code.toByte()) headEnd++
                    if (headEnd < bytes.size && bytes[headEnd] == '\n'.code.toByte()) headEnd++
                    break
                }
            }
            if (headEnd <= 0) return@runCatching null
            val header = String(bytes, 0, headEnd, Charsets.ISO_8859_1)
            val count = Regex("element vertex (\\d+)").find(header)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@runCatching null
            val stride = Regex("property float").findAll(header).count() * 4
            if (count <= 0 || stride < 24) return@runCatching null
            if (!header.contains("f_dc_0")) return@runCatching null

            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val xs = FloatArray(count)
            val ys = FloatArray(count)
            val zs = FloatArray(count)
            var n = 0
            for (i in 0 until count) {
                val base = headEnd + i * stride
                if (base + 12 > bytes.size) break
                val x = buf.getFloat(base)
                val y = buf.getFloat(base + 4)
                val z = buf.getFloat(base + 8)
                if (!x.isFinite() || !y.isFinite() || !z.isFinite()) continue
                xs[n] = x
                ys[n] = y
                zs[n] = z
                n++
            }
            if (n < 1000) return@runCatching null
            // 1) 各轴中位数当作"模型中心"的初值
            val cx = xs.copyOf(n).also { it.sort() }
            val cy = ys.copyOf(n).also { it.sort() }
            val cz = zs.copyOf(n).also { it.sort() }
            val mx = cx[n / 2]
            val my = cy[n / 2]
            val mz = cz[n / 2]

            // 2) 按"到中心的距离"排序取分位，比逐轴取分位更能剔掉三维飞点
            val d2 = FloatArray(n)
            for (i in 0 until n) {
                val dx = xs[i] - mx
                val dy = ys[i] - my
                val dz = zs[i] - mz
                d2[i] = dx * dx + dy * dy + dz * dz
            }
            val sortedD2 = d2.copyOf(n).also { it.sort() }
            val cut = sortedD2[((n - 1) * keep).toInt().coerceIn(0, n - 1)]

            // 3) 只用保留下来的点求 bbox
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            var kept = 0
            for (i in 0 until n) {
                if (d2[i] > cut) continue
                kept++
                if (xs[i] < minX) minX = xs[i]
                if (xs[i] > maxX) maxX = xs[i]
                if (ys[i] < minY) minY = ys[i]
                if (ys[i] > maxY) maxY = ys[i]
                if (zs[i] < minZ) minZ = zs[i]
                if (zs[i] > maxZ) maxZ = zs[i]
            }
            if (kept < 1000) return@runCatching null
            Log.i(
                TAG,
                "robust kept=$kept/$n radius=${kotlin.math.sqrt(cut)} " +
                    "bbox x=[$minX,$maxX] y=[$minY,$maxY] z=[$minZ,$maxZ] " +
                    "rawZ=[${cz[0]},${cz[n - 1]}]",
            )
            floatArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
        }.onFailure { Log.w(TAG, "robust bounds failed: ${it.message}") }.getOrNull()
    }
}

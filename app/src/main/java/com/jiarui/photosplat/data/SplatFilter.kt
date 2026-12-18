package com.jiarui.photosplat.data

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 去掉 SHARP 模型里"贴在镜头前面的一层黑色高斯"。
 *
 * 现象：截图原图没有黑边，但生成的 PLY 里有大量近黑色、不透明度很高、
 * 且深度明显比主体更靠前的高斯点，渲染时像两块黑板挡在模型前。
 *
 * 规则：近黑（f_dc 三个通道都很小）且 z 小于主体中位深度的 65% 的点视为前层黑雾，直接丢弃。
 * 只处理带 f_dc 与 opacity 字段的 SHARP PLY；其他格式原样返回。
 */
object SplatFilter {
    private const val TAG = "SplatFilter"

    fun ensureClean(src: File): File {
        if (!src.isFile || src.length() < 1024) return src
        val dst = File(src.parentFile, src.nameWithoutExtension + "_clean.ply")
        if (dst.isFile && dst.length() > 1024 && dst.lastModified() >= src.lastModified()) {
            return dst
        }
        return runCatching {
            if (filter(src, dst)) dst else src
        }.onFailure { Log.w(TAG, "filter failed: ${it.message}", it) }.getOrDefault(src)
    }

    private fun filter(src: File, dst: File): Boolean {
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
        if (headEnd <= 0) return false

        val header = String(bytes, 0, headEnd, Charsets.ISO_8859_1)
        val count = Regex("element vertex (\\d+)").find(header)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        val stride = Regex("property float").findAll(header).count() * 4
        if (count <= 0 || stride < 24) return false
        if (!header.contains("f_dc_0")) return false

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // 1) 取非黑点的 z 中位数，作为"主体深度"
        val zs = FloatArray(count)
        var zn = 0
        for (i in 0 until count) {
            val base = headEnd + i * stride
            if (base + 24 > bytes.size) break
            val c0 = buf.getFloat(base + 12)
            val c1 = buf.getFloat(base + 16)
            val c2 = buf.getFloat(base + 20)
            if (!(c0 < -1.2f && c1 < -1.2f && c2 < -1.2f)) {
                zs[zn++] = buf.getFloat(base + 8)
            }
        }
        if (zn < 1000) return false
        zs.sort(0, zn)
        val medianZ = zs[zn / 2]
        val zCut = medianZ * 0.65f

        // 2) 统计要保留的点数
        var kept = 0
        for (i in 0 until count) {
            val base = headEnd + i * stride
            if (base + 24 > bytes.size) break
            val c0 = buf.getFloat(base + 12)
            val c1 = buf.getFloat(base + 16)
            val c2 = buf.getFloat(base + 20)
            val z = buf.getFloat(base + 8)
            val blackFront = c0 < -1.2f && c1 < -1.2f && c2 < -1.2f && z < zCut
            if (!blackFront) kept++
        }
        if (kept <= 0) return false

        val newHeader = header.replace(Regex("element vertex \\d+"), "element vertex $kept")
        FileOutputStream(dst).buffered(1 shl 20).use { out ->
            out.write(newHeader.toByteArray(Charsets.ISO_8859_1))
            val row = ByteArray(stride)
            for (i in 0 until count) {
                val base = headEnd + i * stride
                if (base + stride > bytes.size) break
                val c0 = buf.getFloat(base + 12)
                val c1 = buf.getFloat(base + 16)
                val c2 = buf.getFloat(base + 20)
                val z = buf.getFloat(base + 8)
                val blackFront = c0 < -1.2f && c1 < -1.2f && c2 < -1.2f && z < zCut
                if (blackFront) continue
                System.arraycopy(bytes, base, row, 0, stride)
                out.write(row)
            }
        }
        Log.i(TAG, "cleaned ${src.name}: $count -> $kept (medianZ=$medianZ zCut=$zCut)")
        return true
    }
}

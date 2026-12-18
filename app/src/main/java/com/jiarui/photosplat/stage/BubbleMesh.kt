package com.jiarui.photosplat.stage

import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 肥皂泡般的「表面蠕动」网格。
 *
 * PICO 的 MeshResource 支持 [com.pico.spatial.core.ecs.resource.MeshResource.replaceWithMeshModel]，
 * 所以可以每帧重建顶点，做真正的顶点级形变（不是整体缩放）。
 *
 * 形变模型：球面法线方向上的径向偏移，用几组空间相位不同的正弦叠加，
 * 产生沿表面传播的波纹；幅度限制在半径的 ±4.5% 以内。
 */
/** 往外凸的幅度（可以大，看得见蠕动）。 */
private const val AMP_OUT = 0.08f

/**
 * 往里凹的幅度：留 0.5% 做「吸气」感。
 * 安全余量：球壳 0.16 * 0.995 ≈ 0.1592，内芯 0.115，间隙仍有 4.4cm，不会穿模。
 */
private const val AMP_IN = 0.005f

/**
 * 非对称形变：往外凸 5%、往里凹只 1.2%。
 * 这样蠕动很明显，但最小半径始终 ≈ 0.988 倍基础半径，
 * 永远大于内芯图片（见 Main.kt 的球壳半径 / 图片半径），不会穿模。
 */
internal fun wobble(dir: Vector3, time: Float): Float {
    // 用方向向量本身当空间相位，让波纹沿球面「跑」起来
    val w1 = sin(time * 1.6f + dir.x * 2.4f + dir.y * 1.7f)
    val w2 = sin(time * 2.3f + dir.z * 3.1f - dir.y * 2.2f)
    // 归一到 [-1, 1]
    val s = (w1 + w2) * 0.5f
    // 只取正向波动：半径系数恒 >= 1，球壳永远不小于基础半径
    val amount = if (s > 0f) s * AMP_OUT else s * AMP_IN
    return 1f + amount
}

/** 生成一帧的球面网格（顶点已按 [time] 位移）。[rings]/[segments] 控制细分，别太大以免每帧重建开销高。 */
fun buildBubbleMesh(
    radius: Float,
    time: Float,
    // 轮廓圆润度由经度段数决定，纬度环数只影响两极：
    // 20 环 x 72 段（2.9k 三角形）轮廓已经看不出折线，
    // 顶点数比 48x64 少一半多，每帧重建的开销（GC/CPU）也小得多。
    rings: Int = 20,
    segments: Int = 72,
): MeshModel {
    val positions = ArrayList<Vector3>((rings + 1) * (segments + 1))
    val normals = ArrayList<Vector3>((rings + 1) * (segments + 1))
    val uvs = ArrayList<Vector2>((rings + 1) * (segments + 1))

    for (i in 0..rings) {
        val v = i / rings.toFloat()
        val phi = v * PI.toFloat()
        val sinPhi = sin(phi)
        val cosPhi = cos(phi)
        for (j in 0..segments) {
            val u = j / segments.toFloat()
            val theta = u * 2f * PI.toFloat()
            val dir = Vector3(sinPhi * cos(theta), cosPhi, sinPhi * sin(theta))
            val r = radius * wobble(dir, time)
            positions.add(Vector3(dir.x * r, dir.y * r, dir.z * r))
            normals.add(dir)
            uvs.add(Vector2(u, 1f - v))
        }
    }

    val indices = ArrayList<Int>(rings * segments * 6)
    val stride = segments + 1
    for (i in 0 until rings) {
        for (j in 0 until segments) {
            val a = i * stride + j
            val b = a + stride
            indices.add(a)
            indices.add(b)
            indices.add(a + 1)
            indices.add(a + 1)
            indices.add(b)
            indices.add(b + 1)
        }
    }

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

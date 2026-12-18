package com.jiarui.photosplat.stage

import com.pico.spatial.core.math.Vector3
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Stage 模块的纯数学工具。
 *
 * 这里只放**不依赖任何 UI、ECS、追踪 SDK** 的计算，
 * 方便单独阅读、单独测试，也避免把几何逻辑散落到各个 UI 文件里。
 */

/**
 * 两点之间的欧氏距离（米）。
 *
 * 用于判断"手离照片卡片有多远""粒子离目标有多远"这类距离判断。
 */
internal fun distance(a: Vector3, b: Vector3): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    val dz = a.z - b.z
    return sqrt(dx * dx + dy * dy + dz * dz)
}

/**
 * 线性插值：在 [a] 和 [b] 之间取 [t] 位置。
 *
 * [t] 不做钳制，调用方需要限幅时自己夹紧（超出 0..1 会外插）。
 */
internal fun lerp(a: Vector3, b: Vector3, t: Float): Vector3 =
    Vector3(
        a.x + (b.x - a.x) * t,
        a.y + (b.y - a.y) * t,
        a.z + (b.z - a.z) * t,
    )

/**
 * 临界阻尼缓动曲线（与 PinchDrop 的展开动画一致）。
 *
 * 形状：起步慢 → 中段快 → 收尾稳，没有回弹，
 * 适合"模型从掌心长出来"这种既要快又不能晃的动画。
 *
 * [t] 会被钳制到 0..1：
 * - [t] = 0 → 0
 * - [t] = 1 → 1
 */
internal fun revealProgress(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    val e = exp(-5f * x)
    return (1f - (1f + 5f * x) * e) / (1f - 6f * exp(-5f))
}

package com.jiarui.photosplat.stage

import androidx.compose.ui.unit.Density
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.PhysicalLengthConverter
import kotlinx.coroutines.delay

/**
 * Stage 里的模型摆放策略。
 *
 * 只负责"一个模型该摆多大、摆多远、算不算场景"这类规则，
 * 具体数学运算在 [StageMathUtils]，像素单位换算在 [pxToMeters]。
 */

/** 目标尺寸：非场景类模型统一归一化到这个大小（米）。根据比赛反馈调大，扔到空间里更有视觉冲击。 */
internal const val TARGET_SIZE = 1.8f

/** generated 模型固定放大倍率：原始 1:1 尺寸整体 ×2.9，不按包围盒归一化，保持模型间相对大小。 */
internal const val GENERATED_MODEL_SCALE = 2.9f

/**
 * 目标距离：模型近面到用户之间的距离（米）。
 * 必须大于控制面板距离(1.1m)并留出安全间隙，否则模型碰撞盒会挡在面板前面导致 UI 点不到。
 */
internal const val TARGET_DISTANCE = 1.35f

/** 场景最小距离：1:1 的场景至少离用户这么远，避免点云怼到脸上。 */
internal const val SCENE_MIN_DISTANCE = 1.6f

/** 判定为"场景"的深度阈值（米）：超过这个深度说明是 1:1 还原的房间。 */
private const val SCENE_MIN_DEPTH = 5f

/** 判定为"场景"的横向长宽比阈值。 */
private const val SCENE_MIN_ASPECT = 1.5f

/** 判定为"场景"的进深与宽度之比阈值。 */
private const val SCENE_MIN_DEPTH_RATIO = 0.4f

/** 尺寸下限：包围盒退化时用它兜底，避免除零。 */
private const val SIZE_EPSILON = 0.01f

/**
 * 模型在空间中的摆放结果。
 *
 * @param scale 归一化后的缩放
 * @param center 模型本地坐标下的包围盒中心
 * @param size 模型本地坐标下的包围盒尺寸
 * @param isScene 是否是 1:1 场景
 * @param nearUnit 基准朝向下"近面到枢轴"的距离 / 缩放，用于免包围盒重算摆放距离
 */
internal data class Placement(
    val scale: Float,
    val center: Vector3,
    val size: Vector3,
    val isScene: Boolean = false,
    val nearUnit: Float = 0f,
)

/** 头显位姿：位置 + 朝向。 */
internal data class HeadPose(val position: Vector3, val rotation: Quat)

/** 场景按 1:1 真实比例，小物件按 [TARGET_SIZE] 归一化（同 Unity 版）。 */
internal fun isScene(size: Vector3): Boolean =
    size.z > SCENE_MIN_DEPTH ||
        (size.x > SCENE_MIN_ASPECT * size.y && size.z > SCENE_MIN_DEPTH_RATIO * size.x)

/** 计算模型应该使用的缩放：场景保持 1:1，小物件统一缩到 [TARGET_SIZE]。 */
internal fun scaleFor(size: Vector3): Float {
    val maxDim = if (maxOf(size.x, size.y) > SIZE_EPSILON) maxOf(size.x, size.y) else size.z
    return if (isScene(size)) 1f else TARGET_SIZE / maxOf(SIZE_EPSILON, maxDim)
}

/** 让最近的内容落在 [TARGET_DISTANCE] 上（场景至少 [SCENE_MIN_DISTANCE]）。 */
internal fun offsetFor(center: Vector3, size: Vector3, scale: Float): Float {
    if (size.z <= 0f) return TARGET_DISTANCE
    val scene = isScene(size)
    val nearLocal = maxOf(SIZE_EPSILON, center.z - size.z * 0.5f)
    // 场景和小物件一样按"近面放到目标距离"来算偏移。
    // 以前场景用 maxOf(0f, ...) 夹了负数：当模型原点很远（例如 SHARP 偶发大尺度点云
    // 中心 z=67m、近面 7m）时偏移被钳成 0，模型停在 7m 外，切割包围盒超出 6m 射线射程，
    // 手就永远打不到点。允许负偏移才能把近面拉回 SCENE_MIN_DISTANCE。
    return if (scene) {
        SCENE_MIN_DISTANCE - scale * nearLocal
    } else {
        TARGET_DISTANCE - scale * nearLocal
    }
}

/** Compose 像素坐标换算成物理米（与 SDK Free 3D Drag 示例一致）。 */
internal fun Float.pxToMeters(density: Density, converter: PhysicalLengthConverter): Float =
    with(density) { converter.dpToLength(toDp(), LengthUnit.Meters) }

/** 等待头显位姿有效（连续 [attempts] 次采样，每次间隔 [intervalMs] 毫秒）。 */
internal suspend fun awaitHeadPose(
    attempts: Int = 40,
    intervalMs: Long = 50,
    sample: () -> HeadPose?,
): HeadPose? {
    repeat(attempts) {
        sample()?.let { return it }
        delay(intervalMs)
    }
    return null
}

package com.jiarui.photosplat.stage

import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3

/**
 * 照片卡片与控制面板的空间布局常量与几何计算。
 *
 * 只依赖 core.math 的向量/旋转类型，不碰 Compose、ECS、追踪 SDK：
 * 以后调整卡片远近、面板高低、拖动范围，只改这里即可。
 *
 * 目前尚无调用方（Step A：零调用先落地）。
 */
internal object StageLayout {

    /** 照片卡片距眼睛的水平距离（米）。 */
    const val CARD_DISTANCE = 0.9f

    /** 照片卡片相对眼睛的高度偏移（米，正值向上）。 */
    const val CARD_EYE_UP = 0.05f

    /** 控制面板距眼睛的水平距离（米）。 */
    const val PANEL_DISTANCE = 1.1f

    /** 控制面板相对眼睛的下沉量（米）；再低会压到 PICO 系统底栏。 */
    const val PANEL_EYE_DOWN = 0.38f

    /** 切割面板距眼睛的水平距离（米）。必须明显近于模型最近面（约 1m），否则会被模型挡住。 */
    const val CUT_PANEL_DISTANCE = 0.72f

    /** 切割面板相对眼睛的下沉量（米）。 */
    const val CUT_PANEL_EYE_DOWN = 0.30f

    /** 面板拖动范围：左右（米）。 */
    const val PANEL_DRAG_MIN_X = -0.9f
    const val PANEL_DRAG_MAX_X = 0.9f

    /** 面板拖动范围：上下（米）。向下最多 0.3m，避免触发系统关闭手势。 */
    const val PANEL_DRAG_MIN_Y = -0.3f
    const val PANEL_DRAG_MAX_Y = 0.7f

    /** 按眼睛位置与朝向算出照片卡片的世界坐标（沿水平朝向正前方）。 */
    fun cardPose(eye: Vector3, yaw: Float): Vector3 {
        val forward = EulerAngles(0f, yaw, 0f).toQuat()
            .rotateVector(Vector3(0f, 0f, -1f))
        return Vector3(
            eye.x + forward.x * CARD_DISTANCE,
            eye.y + CARD_EYE_UP,
            eye.z + forward.z * CARD_DISTANCE,
        )
    }

    /** 切割面板固定在眼前更近处，保证不被模型遮挡。 */
    fun applyCutPanelTransform(
        eye: Vector3,
        yaw: Float,
        distance: Float = CUT_PANEL_DISTANCE,
        apply: (position: Vector3, rotation: Quat) -> Unit,
    ) {
        val baseQ = EulerAngles(0f, yaw, 0f).toQuat()
        val forward = baseQ.rotateVector(Vector3(0f, 0f, -1f))
        val position = Vector3(
            eye.x + forward.x * distance,
            eye.y - CUT_PANEL_EYE_DOWN,
            eye.z + forward.z * distance,
        )
        apply(position, baseQ)
    }

    /** 控制面板世界坐标（锚点 eye + yaw 基准 + 拖动偏移），朝向由调用方按需计算。 */
    fun panelWorldPosition(eye: Vector3, yaw: Float, dragX: Float, dragY: Float): Vector3 {
        val baseQ = EulerAngles(0f, yaw, 0f).toQuat()
        val forward = baseQ.rotateVector(Vector3(0f, 0f, -1f))
        val right = baseQ.rotateVector(Vector3(1f, 0f, 0f))
        val up = baseQ.rotateVector(Vector3(0f, 1f, 0f))
        val dx = dragX.coerceIn(PANEL_DRAG_MIN_X, PANEL_DRAG_MAX_X)
        val dy = dragY.coerceIn(PANEL_DRAG_MIN_Y, PANEL_DRAG_MAX_Y)
        return Vector3(
            eye.x + forward.x * PANEL_DISTANCE + right.x * dx + up.x * dy,
            eye.y - PANEL_EYE_DOWN + right.y * dx + up.y * dy,
            eye.z + forward.z * PANEL_DISTANCE + right.z * dx + up.z * dy,
        )
    }

    /**
     * 计算控制面板的位置与朝向，并通过 [apply] 交给调用方写到实体上。
     *
     * 用回调而不是直接接收 Entity，是为了不引入 ECS 依赖；
     * 拖动量在这里统一夹紧到安全范围。
     */
    fun applyPanelTransform(
        eye: Vector3,
        yaw: Float,
        dragX: Float,
        dragY: Float,
        apply: (position: Vector3, rotation: Quat) -> Unit,
    ) {
        val position = panelWorldPosition(eye, yaw, dragX, dragY)
        apply(position, EulerAngles(0f, yaw, 0f).toQuat())
    }
}

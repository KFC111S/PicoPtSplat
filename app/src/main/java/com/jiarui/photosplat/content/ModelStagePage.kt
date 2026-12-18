package com.jiarui.photosplat.content

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.jiarui.photosplat.data.AppAnchor
import com.jiarui.photosplat.data.CutPublish
import com.jiarui.photosplat.data.CutSession
import com.jiarui.photosplat.data.EyeGazeProvider
import com.jiarui.photosplat.data.ImageCrop
import com.jiarui.photosplat.data.ModelSelection
import com.jiarui.photosplat.data.SharedHandTracking
import com.jiarui.photosplat.data.SharpClient
import com.jiarui.photosplat.data.SpaceMode
import com.jiarui.photosplat.data.SplatCatalog
import com.jiarui.photosplat.data.SplatBounds
import com.jiarui.photosplat.data.SplatFilter
import com.jiarui.photosplat.data.SplatModel
import com.jiarui.photosplat.data.UploadSession
import com.jiarui.photosplat.platform.exitToSharedSpace
import com.jiarui.photosplat.platform.isEmulatorDevice
import com.jiarui.photosplat.stage.CutConfirmPanel
import com.jiarui.photosplat.stage.CutGestureController
import com.jiarui.photosplat.stage.CutHost
import com.jiarui.photosplat.stage.CutPlane
import com.jiarui.photosplat.stage.CutPlaneOverlay
import com.jiarui.photosplat.stage.HeadPose
import com.jiarui.photosplat.stage.PICKUP_HINT_DEFAULT
import com.jiarui.photosplat.stage.PickupController
import com.jiarui.photosplat.stage.PickupHost
import com.jiarui.photosplat.stage.Placement
import com.jiarui.photosplat.stage.SCENE_MIN_DISTANCE
import com.jiarui.photosplat.stage.StageLayout
import com.jiarui.photosplat.stage.TARGET_DISTANCE
import com.jiarui.photosplat.stage.awaitHeadPose
import com.jiarui.photosplat.stage.createPickupAssets
import com.jiarui.photosplat.stage.isScene
import com.jiarui.photosplat.stage.offsetFor
import com.jiarui.photosplat.stage.pxToMeters
import com.jiarui.photosplat.stage.GENERATED_MODEL_SCALE
import com.jiarui.photosplat.stage.scaleFor
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.DrawOrderGroup
import com.pico.spatial.core.ecs.DrawOrderGroupComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.GaussianSplattingComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.GaussianSplattingResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTransformGesture
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PhotoSplat"
private const val PANEL_ID = "model_panel"
private const val CUT_PANEL_ID = "cut_panel"

/**
 * 切割包围盒外扩：只补高斯点自身半径那一点。
 *
 * 实测 getVisualBounds 已经和模型贴合（场景模型 raw 前表面 -1.565m，摆放规则要求的
 * 近面正好是 1.6m），所以不能按 15% 放，否则 2.14m 的半深会被推出 34cm，
 * 线看起来就浮在房间前面了。改成 2% + 5cm，既盖住边缘高斯，又几乎不推远。
 */
private const val BOUNDS_GROW = 1.15f

/**
 * 整体内缩系数：高斯点云外围有大量半透明发散点，getVisualBounds 会把它们算进来，
 * 盒子容易"虚胖"。0.8 让射线更贴近实体表面（中心不变）。
 */
private const val BOUNDS_SHRINK = 0.8f

/** 绝对余量（米）：高斯点半径一般 1~5cm，小物件也能有手感。 */
private const val BOUNDS_MARGIN = 0.02f

/**
 * 默认窗口容器（拾境工作台画廊）的 id，
 * 与 AndroidManifest.xml 里 `pico.spatial.windowcontainer.id` 的值一致。
 *
 * 打开模型时画廊被最小化了，退出时要用它把工作台恢复出来。
 */
private const val GALLERY_CONTAINER_ID = "YourPlanarWindowContainer"

@Composable
fun ModelStagePage(bundle: Bundle?) {
    DisposableEffect(Unit) {
        ModelSelection.stageOpen = true
        onDispose { ModelSelection.stageOpen = false }
    }

    // 已打开 Stage 时，画廊/上传窗口只更新 ModelSelection.bundle；
    // 这里原地重建模型，Stage 的空间原点保持不变。
    val activeBundle = ModelSelection.bundle ?: bundle
    val generatedPath = activeBundle?.getString("modelPath")
    val generatedThumb = generatedPath?.let { path ->
        val file = File(path)
        File(
            file.parentFile,
            file.nameWithoutExtension.removeSuffix("_cut") + ".jpg",
        ).takeIf { it.isFile }?.absolutePath
    }
    val model = if (!generatedPath.isNullOrBlank()) {
        SplatModel(
            id = "generated",
            title = activeBundle?.getString("modelTitle") ?: "我的重建",
            subtitle = "刚生成的高斯模型",
            assetPath = generatedPath,
            thumbAsset = "",
            gaussianCount = "—",
            fromStorage = true,
            thumbFile = generatedThumb,
        )
    } else {
        SplatCatalog.byId(activeBundle?.getString(SplatCatalog.KEY_MODEL_ID))
            ?: SplatCatalog.models.first()
    }

    key(ModelSelection.sessionId) {
        ModelStage(model)
    }
}

@Composable
private fun ModelStage(model: SplatModel) {
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val hmd = remember { HMDTrackingProvider() }
    val hands = remember { SharedHandTracking.provider }
    val context = LocalContext.current
    val density = LocalDensity.current
    val converter = LocalPhysicalLengthConverter.current

    var status by remember(model.id) { mutableStateOf("正在加载 ${model.gaussianCount} 高斯点…") }
    var zoom by remember(model.id) { mutableFloatStateOf(1f) }
    var entity by remember(model.id) { mutableStateOf<Entity?>(null) }
    var panelEntity by remember(model.id) { mutableStateOf<Entity?>(null) }
    var eye by remember(model.id) { mutableStateOf(Vector3(0f, 1.4f, 0f)) }
    var yaw by remember(model.id) { mutableFloatStateOf(0f) }
    var placement by remember(model.id) { mutableStateOf(Placement(1f, Vector3.ZERO, Vector3.ZERO)) }
    // 示例模型（tree/desk/expo，打包在 assets）统一按 tree 调好的倍数放大；
    // z 方向稍微后移，让模型近面落在控制面板(1.1m)后方，手部射线才能先选中面板，同时模型碰撞盒保留可拖动。
    val isSampleModel = !model.fromStorage
    // 2.4854703（上次）× 2.3823748（本次手势 zoom）≈ 5.92186
    val sampleScaleMul = 5.92186f
    val modelBaseOffset = remember(model.id) {
        when {
            // z=-0.26 是当时按 TARGET_DISTANCE=1.0 调的；现在 TARGET_DISTANCE=1.35，减 0.35 保持原位置不变
            model.id == "tree" -> Vector3(-0.0415f, 0.2197f, -0.26f - 0.35f)
            isSampleModel -> Vector3(0f, 0f, -0.26f)
            else -> Vector3.ZERO
        }
    }
    // 用户手势叠加量：世界位移（米）与相对基准朝向的旋转
    var userOffset by remember(model.id) { mutableStateOf(Vector3.ZERO) }
    var userRotation by remember(model.id) { mutableStateOf(Quat.identity()) }
    // 控制面板偏移（右/上，米）；默认关闭模型手势，避免误触选中模型
    var panelDragX by remember(model.id) { mutableFloatStateOf(0f) }
    var panelDragY by remember(model.id) { mutableFloatStateOf(0f) }
    // 拖动面板的目标位置：实际位置在循环里平滑跟随，避免面板移动导致指针坐标反馈抖动
    var panelTargetX by remember(model.id) { mutableFloatStateOf(0f) }
    var panelTargetY by remember(model.id) { mutableFloatStateOf(0f) }
    var revealed by remember(model.id) { mutableStateOf(false) }
    var handHint by remember(model.id) {
        mutableStateOf(PICKUP_HINT_DEFAULT)
    }
    // 刚生成的草稿在面板上有「保存」；保存后隐藏，从「我的作品」打开的本就不是草稿
    var savedToWorkbench by remember(model.id) { mutableStateOf(false) }

    // ---- 空间切割（两点式）----
    var cutMode by remember(model.id) { mutableStateOf(false) }
    // 退出切割后主面板的点击冷却，避免"退出切割"的松手打到主面板的"退出"
    var panelReady by remember(model.id) { mutableStateOf(true) }
    var cutStatus by remember(model.id) { mutableStateOf("") }
    // 切割手选择："L" 左手 / "R" 右手（默认右手），只允许选中手起笔
    var cutHand by remember(model.id) { mutableStateOf("R") }
    var cutPlane by remember(model.id) { mutableStateOf<CutPlane?>(null) }
    var cutBusy by remember(model.id) { mutableStateOf(false) }
    // 当前画面里显示的到底是不是切过的版本（_cut.ply）。
    // 不能只看 model.assetPath：Stage 内原地重载切割模型后 assetPath 仍是原始路径。
    var showingCut by remember(model.id) {
        mutableStateOf(File(model.assetPath).nameWithoutExtension.endsWith("_cut"))
    }
    // 切面两侧在用户视角里的方位名（保留上方/下方 或 左/右）
    var cutLabels by remember(model.id) { mutableStateOf("保留上方" to "保留下方") }
    var cutPanelEntity by remember(model.id) { mutableStateOf<Entity?>(null) }
    // 进入切割模式时测一次模型包围盒（Stage 空间），手部射线就打这个盒子
    var cutBoundsCenter by remember(model.id) { mutableStateOf(Vector3.ZERO) }
    var cutBoundsHalfExtent by remember(model.id) { mutableStateOf(Vector3.ZERO) }
    // SpatialView 的内容根：重新加载 _cut.ply 时要往这里挂新实体
    var stageContent by remember(model.id) { mutableStateOf<SpatialViewContent?>(null) }
    val cutOverlay = remember(model.id) { CutPlaneOverlay() }
    val eyeGaze = remember { EyeGazeProvider() }

    /** 切割面板距离：始终放在模型最近面之前，模型缩放/拖近时也不会被挡住。 */
    fun cutPanelDistanceNow(): Float {
        if (cutBoundsHalfExtent == Vector3.ZERO) return StageLayout.CUT_PANEL_DISTANCE
        val baseQ = EulerAngles(0f, yaw, 0f).toQuat()
        val fwd = baseQ.rotateVector(Vector3(0f, 0f, -1f))
        val d = cutBoundsCenter - eye
        val along = fwd.x * d.x + fwd.y * d.y + fwd.z * d.z
        val spread = abs(fwd.x) * cutBoundsHalfExtent.x +
            abs(fwd.y) * cutBoundsHalfExtent.y +
            abs(fwd.z) * cutBoundsHalfExtent.z
        val nearest = along - spread
        return (nearest - 0.12f).coerceIn(0.22f, StageLayout.CUT_PANEL_DISTANCE)
    }

    fun applyTransform() {
        val node = entity ?: return
        val transform = node.components[TransformComponent::class.java] ?: return
        val s = placement.scale * zoom
        // 模型朝向固定用锚点 yaw（用户要求：模型不要自动面朝人）。
        val baseQ = EulerAngles(0f, yaw, 0f).toQuat()
        val forward = baseQ.rotateVector(Vector3(0f, 0f, -1f))

        // 数据朝向不一定一致（生成的模型 z 为正、内置 spz 为负），
        // 先按中心 z 的符号决定是否翻转 z；SHARP PLY 是 OpenCV（y 向下），内置 spz 已是 y 向上
        val zSign = if (placement.center.z >= 0f) -1f else 1f
        val ySign = if (model.fromStorage || model.yDown) -1f else 1f
        val scaleVec = Vector3(s, s * ySign, s * zSign)
        val fullQ = (userRotation * baseQ).normalize()

        val offset = if (placement.nearUnit != 0f) {
            if (placement.isScene) {
                // 允许负偏移：放大后 s*nearUnit 会大于 SCENE_MIN_DISTANCE，
                // 夹 0 会把模型推到几米甚至几十米外，看起来就变小了。
                SCENE_MIN_DISTANCE - s * placement.nearUnit
            } else {
                TARGET_DISTANCE - s * placement.nearUnit
            }
        } else {
            offsetFor(placement.center, placement.size, s)
        }
        val basePos = Vector3(
            eye.x + forward.x * offset + modelBaseOffset.x,
            eye.y + forward.y * offset + modelBaseOffset.y,
            eye.z + forward.z * offset + modelBaseOffset.z,
        )

        // 用户旋转/缩放以模型可视中心为枢轴，避免绕拍摄原点甩动
        val pivot = Vector3(
            placement.center.x * scaleVec.x,
            placement.center.y * scaleVec.y,
            placement.center.z * scaleVec.z,
        )
        val pivotBase = baseQ.rotateVector(pivot)
        val pivotNow = fullQ.rotateVector(pivot)

        transform.setQuaternion(fullQ)
        transform.setScaleVector(scaleVec)
        transform.setPosition(
            Vector3(
                basePos.x + userOffset.x + pivotBase.x - pivotNow.x,
                basePos.y + userOffset.y + pivotBase.y - pivotNow.y,
                basePos.z + userOffset.z + pivotBase.z - pivotNow.z,
            )
        )

        // 面板位置/朝向由 StageLayout 统一计算（锚点 yaw + 拖动偏移），保持固定朝向。
        // 注意：面板底部不能压到 PICO 系统底栏，否则点击会被当成 home 手势。
        StageLayout.applyPanelTransform(eye, yaw, panelDragX, panelDragY) { position, rotation ->
            panelEntity?.components[TransformComponent::class.java]?.apply {
                setQuaternion(rotation)
                setPosition(position)
            }
        }
        // 切割模式只留切割面板，避免两个面板叠在同一处
        panelEntity?.enabled = !cutMode

        // 切割面板与模型主面板放在同一位置/朝向上（包含拖动偏移），切过去时面板不会跳位置
        StageLayout.applyPanelTransform(eye, yaw, panelDragX, panelDragY) { position, rotation ->
            cutPanelEntity?.components[TransformComponent::class.java]?.apply {
                setQuaternion(rotation)
                setPosition(position)
            }
        }
        cutPanelEntity?.enabled = cutMode
    }

    // 照片 -> 粒子 -> 张开手展开模型（仿 PinchDrop）
    val host = remember(model.id) {
        object : PickupHost {
            override val anchorEye: Vector3 get() = eye
            override val modelPlacement: Placement get() = placement
            override val modelEntity: Entity? get() = entity
            override fun reanchor(newEye: Vector3, newYaw: Float) {
                eye = newEye
                yaw = newYaw
            }
            override fun resetUserTransform() {
                zoom = 1f
                userOffset = Vector3.ZERO
                userRotation = Quat.identity()
            }
            override fun applyModelTransform() {
                applyTransform()
            }
            override fun setHint(text: String) {
                handHint = text
            }
            override fun onRevealed() {
                revealed = true
            }
        }
    }
    val controller = remember(model.id) { PickupController(hands, hmd, host, eyeGaze) }

    /** 服务端任务 id：本地文件名去掉 _cut 后缀。 */
    fun cutJobId(): String? {
        if (!model.fromStorage) {
            // 示例模型本身不是本地任务，但「美食」「上海街道」来自服务端上传，复用其服务端任务 id 即可切割
            return when (model.id) {
                "tree" -> "bb70e4d4"
                "expo" -> "6830c5dd"
                else -> null
            }
        }
        val name = File(model.assetPath).nameWithoutExtension
        return name.removeSuffix("_cut").takeIf { it.isNotBlank() }
    }

    /** 当前模型是否还是「刚生成、未保存」的草稿（有 .draft 标记）。 */
    fun isDraft(): Boolean {
        val jobId = cutJobId() ?: return false
        return File(context.filesDir, "models/$jobId.draft").isFile
    }

    /** 视线方向（Stage 空间）。眼动优先，未授权/不支持时用头显朝向兜底。 */
    fun gazeStageDir(): Vector3 {
        val eyeRay = runCatching { eyeGaze.gazeOrNull() }.getOrNull()
        var origin: Vector3
        var forward: Vector3
        if (eyeRay != null) {
            origin = eyeRay.origin
            forward = eyeRay.forward
        } else {
            val pose = runCatching { hmd.latestData.hmdPose }.getOrNull()
                ?: return Vector3(0f, 0f, -1f)
            if (pose.position == Vector3.ZERO) return Vector3(0f, 0f, -1f)
            origin = pose.position
            forward = pose.rotation.rotateVector(Vector3(0f, 0f, -1f))
        }
        val root = controller.root ?: return forward.normalize()
        // 方向也走一遍换算：root 若不是 identity，直接用全局方向会有偏差
        val a = runCatching { root.convertPositionFrom(origin, null) }.getOrNull()
            ?: return forward.normalize()
        val b = runCatching { root.convertPositionFrom(origin + forward * 0.1f, null) }.getOrNull()
            ?: return forward.normalize()
        val d = b - a
        return if (d.length() < 1e-5f) forward.normalize() else d.normalize()
    }

    /** 模型可视半径（Stage 空间，米）。 */
    fun currentModelRadius(): Float {
        val world = placement.size * (placement.scale * zoom)
        return maxOf(world.length() * 0.5f, 0.25f)
    }

    /** 模型可视中心（Stage 空间）。和 applyTransform 同一套算法：含 ySign/zSign、枢轴补偿、用户位移。 */
    fun modelCenterStageNow(): Vector3 {
        val s = placement.scale * zoom
        val baseQ = EulerAngles(0f, yaw, 0f).toQuat()
        val base = baseQ.rotateVector(Vector3(0f, 0f, -1f))
        val zSign = if (placement.center.z >= 0f) -1f else 1f
        val ySign = if (model.fromStorage || model.yDown) -1f else 1f
        val pivot = Vector3(
            placement.center.x * s,
            placement.center.y * s * ySign,
            placement.center.z * s * zSign,
        )
        val pivotBase = baseQ.rotateVector(pivot)
        // 必须和 applyTransform 完全一致：场景分支不夹 0，并包含 modelBaseOffset，
        // 否则切割包围盒会相对实际模型偏移，落点位置和其它模型对不上。
        val offset = if (placement.nearUnit != 0f) {
            if (placement.isScene) SCENE_MIN_DISTANCE - s * placement.nearUnit
            else TARGET_DISTANCE - s * placement.nearUnit
        } else {
            offsetFor(placement.center, placement.size, s)
        }
        return Vector3(
            eye.x + base.x * offset + userOffset.x + modelBaseOffset.x + pivotBase.x,
            eye.y + base.y * offset + userOffset.y + modelBaseOffset.y + pivotBase.y,
            eye.z + base.z * offset + userOffset.z + modelBaseOffset.z + pivotBase.z,
        )
    }

    val cutHost = remember(model.id) {
        object : CutHost {
            override val stageRoot: Entity? get() = controller.root
            override val modelNode: Entity? get() = entity
            override val eyeStage: Vector3 get() = eye
            override val gazeStage: Vector3 get() = gazeStageDir()
            override val modelBoundsCenter: Vector3 get() = cutBoundsCenter
            override val modelBoundsHalfExtent: Vector3 get() = cutBoundsHalfExtent
            override val panelCenterStage: Vector3
                get() = StageLayout.panelWorldPosition(eye, yaw, panelDragX, panelDragY)

            // 光球/连线只做视觉：沿「眼睛→点」视线往用户方向拉近 18cm 渲染，
            // 模型放大后高斯表面会略微凸出碰撞盒表面，不拉近会被挡；切面本身仍用原点位。
            fun displayPoint(p: Vector3): Vector3 {
                val dx = p.x - eye.x; val dy = p.y - eye.y; val dz = p.z - eye.z
                val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
                if (len < 1e-3f) return p
                val k = ((len - 0.18f) / len).coerceAtLeast(0.2f)
                return Vector3(eye.x + dx * k, eye.y + dy * k, eye.z + dz * k)
            }

            override fun onCutMark2(point: Vector3?) {
                val content = stageContent ?: return
                cutOverlay.markPoint2(content, point?.let { displayPoint(it) })
            }

            override fun onCutMark(point: Vector3?) {
                val content = stageContent ?: return
                // 只清切割线，包围盒线框要一直留着
                if (point == null) cutOverlay.hideLine() else cutOverlay.markPoint(content, displayPoint(point))
            }

            override fun onCutPlane(plane: CutPlane?) {
                cutPlane = plane
                val content = stageContent
                if (plane == null || content == null) {
                    cutOverlay.hideLine()
                } else {
                    cutLabels = com.jiarui.photosplat.stage.cutSideLabels(plane, gazeStageDir())
                    cutOverlay.showPlane(
                        content,
                        plane.copy(
                            point = displayPoint(plane.point),
                            start = displayPoint(plane.start),
                            end = displayPoint(plane.end),
                        ),
                    )
                }
            }

            override fun onCutStatus(text: String) {
                cutStatus = text
            }
        }
    }
    val cutController = remember(model.id) { CutGestureController(hands, cutHost) }

    fun enterCutMode() {
        if (cutJobId() == null) {
            status = "示例模型不支持裁切"
            return
        }
        // 进入切割保持用户当前的模型位置/缩放比例，不再复位（避免切到一半模型突然变小/跳位）
        applyTransform()
        // 包围盒直接从 placement 推：placement 用的是 2%~98% 分位数包围盒，
        // 已经剔掉几十米外的离群点。绝不能再调 getVisualBounds（会被离群点拉爆）。
        val s = abs(placement.scale * zoom)
        val halfLocal = placement.size * 0.5f
        if (placement.size.x > 0.01f) {
            cutBoundsCenter = modelCenterStageNow()
            cutBoundsHalfExtent = Vector3(
                abs(halfLocal.x) * s + BOUNDS_MARGIN,
                abs(halfLocal.y) * s + BOUNDS_MARGIN,
                abs(halfLocal.z) * s + BOUNDS_MARGIN,
            )
            Log.i(
                TAG,
                "cut bounds from placement size=${placement.size} scale=$s -> half=$cutBoundsHalfExtent",
            )
        } else {
            val r = currentModelRadius()
            cutBoundsCenter = modelCenterStageNow()
            cutBoundsHalfExtent = Vector3(r * 0.85f, r * 0.85f, r * 0.85f)
            Log.w(TAG, "cut bounds missing, fallback half=$cutBoundsHalfExtent")
        }
        cutMode = true
        cutBusy = false
        cutLabels = "保留上方" to "保留下方"
        cutController.setAllowedHand(cutHand)
        cutController.begin()
        applyTransform()
        Log.i(TAG, "cut mode bounds center=$cutBoundsCenter half=$cutBoundsHalfExtent")
    }

    fun exitCutMode() {
        cutMode = false
        cutBusy = false
        cutController.end()
        cutOverlay.hide()
        cutPlane = null
        // 退出切割后主面板会立刻出现在同一位置，点「退出切割」的那一下松手
        // 可能落到刚出现的主面板「退出」上 → 把浏览器窗口恢复出来。加 400ms 冷却。
        panelReady = false
        scope.launch {
            delay(400)
            panelReady = true
        }
        applyTransform()
    }

    // 从「生成」窗口点「切割」跳进来：模型加载好后直接展开并进入空间切割
    LaunchedEffect(entity, stageContent) {
        if (entity == null || stageContent == null) return@LaunchedEffect
        if (!ModelSelection.consumeCut()) return@LaunchedEffect
        if (!revealed) controller.showDirectly()
        delay(250)
        enterCutMode()
    }

    /** 用下载好的 _cut.ply 原地换模型：沿用旧 placement，模型不会缩放或漂移。 */
    suspend fun reloadModel(path: String) {
        val content = stageContent ?: return
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val clean = SplatFilter.ensureClean(File(path)).absolutePath
                GaussianSplattingResource(clean, LoadType.FROM_STORAGE)
            }
        }
        loaded.onFailure {
            status = "切割模型加载失败：${it.message}"
            Log.e(TAG, "reload cut failed: ${it.message}", it)
            return
        }
        val resource = loaded.getOrThrow()
        val old = entity
        val node = Entity()
        node.components[GaussianSplattingComponent::class.java] = GaussianSplattingComponent().apply {
            gaussianSplattingResource = resource
            enablePerformanceMode = false
        }
        content.addEntity(node)

        // 关键：变换直接从旧节点抄，绝不重新按新包围盒算 scale/center
        node.components[TransformComponent::class.java]?.let { t ->
            old?.components[TransformComponent::class.java]?.let { o ->
                t.setPosition(o.position)
                t.setQuaternion(o.quaternion)
                t.setScaleVector(o.scaleVector)
                Log.i(
                    TAG,
                    "cut reload kept transform pos=${o.position} scale=${o.scaleVector}",
                )
            }
        }

        // 碰撞盒沿用旧包围盒（切割只删点，局部坐标系没变）
        val collider = Entity()
        collider.components[TransformComponent::class.java] = TransformComponent().apply {
            setPosition(placement.center)
        }
        collider.components[InteractableComponent::class.java] = InteractableComponent()
        collider.components[CollisionComponent::class.java] = CollisionComponent(
            collisionShape = listOf(
                ShapeResource.createBox(
                    Vector3(
                        maxOf(placement.size.x, 0.02f),
                        maxOf(placement.size.y, 0.02f),
                        maxOf(placement.size.z, 0.02f),
                    )
                )
            ),
            physicsMaterial = PhysicsMaterialResource(),
        )
        node.addChild(collider)
        node.enabled = true

        entity = node
        old?.destroy()
        showingCut = File(path).nameWithoutExtension.endsWith("_cut")
        applyTransform()
        Log.i(TAG, "cut model reloaded: $path showingCut=$showingCut")
    }

    /** 切割完成后把结果图带回「生成」窗口当原图，继续 AI 改图。 */
    fun sendCutToEdit() {
        val jobId = cutJobId() ?: return
        val previewFile = CutSession.previewFile
            ?.takeIf { CutSession.jobId == jobId && File(it).isFile }
            ?: File(context.filesDir, "cuts/$jobId.png").takeIf { it.isFile }?.absolutePath
        if (previewFile == null) {
            Toast.makeText(context, "切割结果图还没生成好", Toast.LENGTH_SHORT).show()
            return
        }
        CutPublish.publish(previewFile)
        ModelSelection.stageOpen = false
        val exitSession = ModelSelection.sessionId
        scope.launch {
            restoreOtherWindows(navigator)
            // 确保生成窗口可见（从画廊进模型时它本来没开）
            runCatching {
                navigator.openWindowContainer(SplatCatalog.UPLOAD_CONTAINER_ID, "upload", null)
            }
            if (SpaceMode.browserOpen) {
                runCatching { navigator.closeStage() }
                delay(400)
                if (ModelSelection.sessionId == exitSession && !ModelSelection.stageOpen) {
                    runCatching {
                        navigator.openStage(
                            SplatCatalog.AMBIENT_STAGE_ID,
                            com.pico.spatial.ui.platform.containers.StageStyle.Mixed,
                        )
                    }
                    SpaceMode.enter()
                }
            } else {
                navigator.exitToSharedSpace(context)
            }
        }
    }

    /**
     * 把当前模型正式保存到工作台：清掉 .draft 标记，使其进入「我的作品」。
     * 缩略图（生成时的原图）已在生成阶段落盘到 models/<id>.jpg。
     */
    fun saveToWorkbench() {
        val path = model.assetPath
        SplatCatalog.saveToWorkbench(context, path)
        savedToWorkbench = true
        status = "已保存到工作台，可在「我的作品」再次打开"
        Toast.makeText(context, "已保存到工作台", Toast.LENGTH_SHORT).show()
        Log.i(TAG, "save to workbench: $path")
    }

    /**
     * 从看模型界面把该模型对应的图片送回「生成」窗口做 AI 改图。
     * 切割过的模型用切割预览图，否则用生成时保存的原图缩略图。
     */
    fun sendToAiEdit() {
        val jobId = cutJobId()
        var imagePath = if (showingCut && jobId != null) {
            CutSession.previewFile?.takeIf { File(it).isFile }
                ?: File(context.filesDir, "cuts/$jobId.png").takeIf { it.isFile }?.absolutePath
        } else {
            model.thumbFile?.takeIf { File(it).isFile }
        }
        // 示例模型没有本地缩略图文件：用打包在 assets 里的预览图作为 AI 改图底图
        if (imagePath == null && model.thumbAsset.isNotBlank()) {
            val bmp = runCatching {
                context.assets.open(model.thumbAsset).use(BitmapFactory::decodeStream)
            }.getOrNull()
            if (bmp != null) {
                val out = File(context.cacheDir, "example_${model.id}.jpg")
                runCatching {
                    out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                }
                if (out.isFile) imagePath = out.absolutePath
            }
        }
        Log.i(TAG, "sendToAiEdit showingCut=$showingCut jobId=$jobId thumb=${model.thumbFile} imagePath=$imagePath")
        if (imagePath == null) {
            Toast.makeText(context, "没有可用的改图底图", Toast.LENGTH_SHORT).show()
            return
        }
        // 直接把图片写进 UploadSession，保证生成窗口一开就有原图，不依赖跨窗口 effect 时序。
        // 切割预览图带大片黑边，先裁掉让内容填满。
        val directBmp = runCatching { BitmapFactory.decodeFile(imagePath) }.getOrNull()
        if (directBmp != null) {
            val cropped = ImageCrop.cropDarkBorders(directBmp)
            UploadSession.set(cropped, File(imagePath).name)
            Log.i(TAG, "sendToAiEdit direct UploadSession set ${cropped.width}x${cropped.height} (from ${directBmp.width}x${directBmp.height})")
        } else {
            Log.i(TAG, "sendToAiEdit direct decode FAILED, fall back to CutPublish")
        }
        CutPublish.publish(imagePath)
        ModelSelection.stageOpen = false
        val exitSession = ModelSelection.sessionId
        scope.launch {
            restoreOtherWindows(navigator)
            runCatching {
                navigator.openWindowContainer(SplatCatalog.UPLOAD_CONTAINER_ID, "upload", null)
            }
            if (SpaceMode.browserOpen) {
                runCatching { navigator.closeStage() }
                delay(400)
                if (ModelSelection.sessionId == exitSession && !ModelSelection.stageOpen) {
                    runCatching {
                        navigator.openStage(
                            SplatCatalog.AMBIENT_STAGE_ID,
                            com.pico.spatial.ui.platform.containers.StageStyle.Mixed,
                        )
                    }
                    SpaceMode.enter()
                }
            } else {
                navigator.exitToSharedSpace(context)
            }
        }
    }

    /** 撤销服务端所有裁切，并把本地原始模型重新加载回来。 */
    fun undoCut() {
        if (cutBusy) return
        val jobId = cutJobId() ?: return
        cutBusy = true
        cutStatus = "撤销切割…"
        scope.launch {
            val reset = withContext(Dispatchers.IO) { SharpClient.resetCut(jobId) }
            if (reset.isFailure) {
                cutStatus = "撤销失败：${reset.exceptionOrNull()?.message}"
                cutBusy = false
                return@launch
            }
            val orig = File(context.filesDir, "models/$jobId.ply")
            if (!orig.isFile) {
                cutStatus = "本地没有原始模型文件，无法恢复"
                cutBusy = false
                return@launch
            }
            reloadModel(orig.absolutePath)
            cutBusy = false
            exitCutMode()
            status = "已恢复完整模型，可以重新切割"
        }
    }

    fun applyCut(keepPositive: Boolean) {
        if (cutBusy) return
        val jobId = cutJobId() ?: return
        val plane = cutController.plane
        val (pm, nm) = if (plane == null && isEmulatorDevice()) {
            // 模拟器不支持手势画线：直接以模型中心自动生成水平切线，两个保留按钮即可测试
            val ySign = if (model.fromStorage || model.yDown) -1f else 1f
            Log.i(TAG, "emulator auto cut plane center=${placement.center} normalY=$ySign")
            placement.center to Vector3(0f, ySign, 0f)
        } else {
            if (plane == null) {
                Toast.makeText(context, "请先在模型上画一条切割线", Toast.LENGTH_SHORT).show()
                cutStatus = "请先在模型上画一条切割线"
                return
            }
            val span = (plane.end - plane.start).length()
            if (!span.isFinite() || span < 0.05f) {
                Toast.makeText(context, "两点太近，请重新画线", Toast.LENGTH_SHORT).show()
                cutStatus = "两点太近，请重新画线"
                Log.w(TAG, "cut rejected: span=$span p0=${plane.start} p1=${plane.end}")
                return
            }
            val local = cutController.toModelSpace()
            if (local == null) {
                cutStatus = "切面换算失败，重新画一次"
                return
            }
            val (p, n) = local
            if (!p.isFinite() || !n.isFinite() || n.length() < 1e-4f) {
                Toast.makeText(context, "切面数据异常，请重新画线", Toast.LENGTH_SHORT).show()
                cutStatus = "切面数据异常，请重新画线"
                Log.w(TAG, "cut rejected: point=$p normal=$n len=${n.length()}")
                return
            }
            p to n
        }
        cutBusy = true
        cutStatus = "切割中…"
        scope.launch {
            val cut = withContext(Dispatchers.IO) {
                // 如果用户是从画廊重新打开了原始模型（showingCut=false），但服务端任务还记着
                // 上一次的 cut_path，服务端会拿切过的残模型来算这一刀，坐标系对不上，
                // 结果不是误报“几乎删光模型”就是切错。先 reset 服务端裁切状态，从原模型开始切。
                if (!showingCut) {
                    val reset = SharpClient.resetCut(jobId)
                    if (reset.isFailure) {
                        Log.w(TAG, "pre-cut reset failed: ${reset.exceptionOrNull()?.message}")
                    }
                }
                SharpClient.cut(
                    jobId,
                    listOf(pm.x, pm.y, pm.z),
                    listOf(nm.x, nm.y, nm.z),
                    keepPositive,
                )
            }
            if (cut.isFailure) {
                cutStatus = "切割失败：${cut.exceptionOrNull()?.message}"
                cutBusy = false
                return@launch
            }
            val dest = File(context.filesDir, "models/${jobId}_cut.ply")
            val download = withContext(Dispatchers.IO) { SharpClient.downloadCut(jobId, dest) }
            if (download.isFailure) {
                cutStatus = "下载切割模型失败：${download.exceptionOrNull()?.message}"
                cutBusy = false
                return@launch
            }
            // 切割结果底图：优先在「原图」上按切面切一刀（保持原图像素，只把切掉的一侧涂黑），
            // 而不是用 3D 模型缩略图/渲染图；原图不存在或拿不到相机参数时才回退服务端渲染预览。
            val cutsDir = File(context.filesDir, "cuts").apply { mkdirs() }
            val previewFile = File(cutsDir, "$jobId.png")
            val originalFile = File(context.filesDir, "models/$jobId.jpg")
            val fPxStatus = withContext(Dispatchers.IO) {
                runCatching { SharpClient.statusBody(jobId).getOrNull() }
                    .getOrNull()
                    ?.let { body -> runCatching { JSONObject(body).optDouble("f_px", 0.0).toFloat() }.getOrNull() }
                    ?: 0f
            }
            val srcBmp = if (originalFile.isFile) {
                withContext(Dispatchers.IO) { BitmapFactory.decodeFile(originalFile.absolutePath) }
            } else null
            // 老任务 meta 里 f_px 是 0：服务端统一按 f_px = 1.2 * 图像宽度 生成，按这个兜底
            val fPx = when {
                fPxStatus > 1f -> fPxStatus
                srcBmp != null -> srcBmp.width * 1.2f
                else -> 0f
            }
            if (srcBmp != null && fPx > 1f) {
                val cutBmp = withContext(Dispatchers.IO) {
                    makeCutOriginalPreview(srcBmp, fPx, pm, nm, keepPositive, placement.center.z)
                }
                withContext(Dispatchers.IO) {
                    previewFile.outputStream().use { cutBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                Log.i(
                    TAG,
                    "cut preview from original image job=$jobId f_px=$fPx size=${srcBmp.width}x${srcBmp.height} plane=(${pm.x},${pm.y},${pm.z}) n=(${nm.x},${nm.y},${nm.z}) keepPositive=$keepPositive",
                )
            } else {
                Log.i(TAG, "cut preview fallback to server render job=$jobId original=${originalFile.isFile} fPx=$fPx")
                withContext(Dispatchers.IO) { SharpClient.downloadPreview(jobId, previewFile) }
            }
            CutSession.update(
                jobId = jobId,
                originalPath = File(context.filesDir, "models/$jobId.ply").absolutePath,
                cutModelPath = dest.absolutePath,
                previewFile = previewFile.absolutePath,
                title = model.title,
            )
            reloadModel(dest.absolutePath)
            exitCutMode()
            status = "切割完成，保留 ${cut.getOrNull() ?: 0} 个高斯点"
            Log.i(TAG, "cut applied keepPositive=$keepPositive gaussians=${cut.getOrNull()}")
        }
    }

    DisposableEffect(Unit) {
        hmd.start()
        val startResult = SharedHandTracking.acquire()
        val eyeOk = eyeGaze.start()
        Log.i(TAG, "hands start=$startResult support=${hands.supportState.value} eye=$eyeOk")
        onDispose {
            hmd.stop()
            SharedHandTracking.release()
            eyeGaze.stop()
            // 先断开高斯资源引用，再销毁实体：退出模型时把大块点云/GPU 资源尽早释放，
            // 避免连续查看多个模型后内存越积越多导致卡顿。
            entity?.components[GaussianSplattingComponent::class.java]?.let { splat ->
                runCatching { splat.gaussianSplattingResource = null }
            }
            entity?.destroy()
            entity = null
            // 面板也是我们自己加的实体，不销毁会留在 Stage 里挡住下一个模型
            panelEntity?.destroy()
            panelEntity = null
            controller.dispose()
            cutController.end()
            cutOverlay.destroy()
        }
    }

    // 照片卡片阶段：把画廊/浏览器/生成工作台都收起来，避免挡住卡片；
    // 退出模型（onExit）时再统一恢复。
    LaunchedEffect(model.id) {
        // Stage 注册有延迟，single-shot 900ms 经常还没开好；
        // 改成重试，直到画廊真的收起来为止（最多约 3 秒）。
        delay(700)
        var hidden = false
        var tries = 0
        while (!hidden && tries < 8) {
            hidden = hideOtherWindows(navigator)
            if (!hidden) {
                delay(350)
                tries++
            }
        }
        Log.i(TAG, "hide windows done hidden=$hidden tries=$tries")
    }

    LaunchedEffect(model.id) {
        while (true) {
            controller.tick()
            cutController.tick()
            // 面板平滑跟随拖动目标，阻尼掉指针坐标反馈造成的左右抖动
            val pdx = panelTargetX - panelDragX
            val pdy = panelTargetY - panelDragY
            if (abs(pdx) > 0.0005f || abs(pdy) > 0.0005f) {
                panelDragX += pdx * 0.25f
                panelDragY += pdy * 0.25f
                applyTransform()
            }
            delay(16)
        }
    }

    SpatialView(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(entity, revealed, cutMode) {
                // 切割模式下不接管模型手势，否则捏合会被当成拖动
                if (!revealed || cutMode) return@pointerInput
                val target = entity ?: return@pointerInput
                detectSpatialTransformGesture(
                    context = context,
                    targetedToEntity = TargetEntity.hit(target),
                    onTransformBegin = { Log.i(TAG, "gesture begin") },
                    onTransformEnd = {
                        Log.i(TAG, "gesture end offset=$userOffset zoom=$zoom rot=$userRotation")
                    },
                ) { value ->
                    var changed = false

                    val scaling = value.scaleValue.isFinite() && value.scaleValue != 1f
                    if (scaling) {
                        // 双手缩放帧只做缩放，忽略同时上报的 dragAmount：
                        // 两指往中间挤时 drag.z 会把模型往用户方向拉，看起来像"飞过来变大"。
                        // tree 最小可缩回到 1 倍原始尺寸；desk/expo 原始包围盒本身是 8~17m 甚至更大的场景，
                        // 缩到 1 倍仍然很大，所以给更小下限让它们能缩到很小；最大倍率不变（2.5）
                        val minZoom = when {
                            model.id == "tree" -> 1f / sampleScaleMul
                            !model.fromStorage -> 0.005f
                            else -> 0.2f
                        }
                        zoom = (zoom * value.scaleValue).coerceIn(minZoom, 2.5f)
                        changed = true
                    } else {
                        // 单手拖拽只做上下左右（x/y）移动，不再叠加 z 深度，避免模型被拖到面前
                        val drag = value.dragAmount
                        if (drag.x != 0f || drag.y != 0f) {
                            userOffset = Vector3(
                                userOffset.x + drag.x.pxToMeters(density, converter),
                                userOffset.y - drag.y.pxToMeters(density, converter),
                                userOffset.z,
                            )
                            changed = true
                        }
                    }
                    // 按需求：模型允许拖动/缩放，但不做旋转
                    if (changed) applyTransform()
                }
            },
        attachments = {
            AttachmentPanel(id = PANEL_ID) {
                StagePanel(
                    title = model.title,
                    subtitle = model.subtitle,
                    gaussianCount = model.gaussianCount,
                    revealed = revealed,
                    handHint = handHint,
                    status = status,
                    // 示例模型也显示切割 / AI 改图入口，面板与生成模型保持一致
                    canCut = true,
                    canAiEdit = !cutMode,
                    onAiEdit = { sendToAiEdit() },
                    canSave = model.fromStorage && !savedToWorkbench && isDraft(),
                    onSave = { saveToWorkbench() },
                    onZoomIn = {
                        zoom = (zoom * 1.25f).coerceAtMost(2.5f)
                        applyTransform()
                    },
                    onZoomOut = {
                        zoom = (zoom / 1.25f).coerceAtLeast(0.2f)
                        applyTransform()
                    },
                    // 空间切割：不再跳去「生成」窗口的 2D 画布，直接在当前空间里两点定面
                    onCut = { enterCutMode() },
                    onExit = {
                        ModelSelection.stageOpen = false
                        val exitSession = ModelSelection.sessionId
                        scope.launch {
                            // 先把之前隐藏的窗口恢复出来，再关闭 Stage：
                            // SDK 规定 restoreWindowContainer 只有在 Stage 还开着时才生效，
                            // 顺序反了会抛 "There is no stage open"，窗口就回不来了。
                            restoreOtherWindows(navigator)
                            val restored = navigator.restoreWindowContainer(GALLERY_CONTAINER_ID)
                            Log.i(TAG, "restore gallery window=$restored")
                            if (SpaceMode.browserOpen) {
                                // 浏览器还开着本来就需要 Full Space。这里不能走 exitToSharedSpace：
                                // 它会空等最多 3 秒才返回，期间用户点开另一个模型的话，
                                // 随后的 openStage(AMBIENT) 会和新 ModelStage 撞车，
                                // SDK 报 "find stage onCreated > 1" 并把 ModelStage 直接关掉（表现为闪退）。
                                runCatching { navigator.closeStage() }
                                delay(400)
                                // 等待期间用户已经选了新模型就把 Stage 让给新模型
                                if (ModelSelection.sessionId == exitSession && !ModelSelection.stageOpen) {
                                    runCatching {
                                        navigator.openStage(
                                            SplatCatalog.AMBIENT_STAGE_ID,
                                            com.pico.spatial.ui.platform.containers.StageStyle.Mixed,
                                        )
                                    }
                                    SpaceMode.enter()
                                    Log.i(TAG, "browser still open → re-enter full space for OK gesture")
                                } else {
                                    Log.i(
                                        TAG,
                                        "skip re-open ambient: model switched session=" +
                                            "${ModelSelection.sessionId} exit=$exitSession",
                                    )
                                }
                            } else {
                                // 看完模型先回到共享空间，否则 PICO 系统 UI 一直是隐藏的
                                navigator.exitToSharedSpace(context)
                            }
                        }
                    },
                    onShowDirectly = { controller.showDirectly() },
                    hidden = cutMode || !panelReady,
                    onPanelDrag = { dx, dy ->
                        panelTargetX = (panelTargetX + dx).coerceIn(-0.9f, 0.9f)
                        // 往下最多 0.3m：再低会压到 PICO 系统底栏，
                        // 点击面板会被系统当成 home/关闭手势，app 直接回桌面
                        panelTargetY = (panelTargetY + dy).coerceIn(-0.3f, 0.7f)
                    },
                )
            }

            AttachmentPanel(id = CUT_PANEL_ID) {
                CutConfirmPanel(
                    status = cutStatus,
                    busy = cutBusy,
                    keepLabel = cutLabels.first,
                    otherLabel = cutLabels.second,
                    // 只认"当前加载的这个模型是不是 _cut 版本"。
                    // 之前查本地 <id>_cut.ply 是否存在，导致上次切过、这次打开原图也报警。
                    alreadyCut = showingCut,
                    selectedHand = cutHand,
                    onSelectHand = { side ->
                        cutHand = side
                        cutController.setAllowedHand(side)
                        cutOverlay.hideLine()
                        cutPlane = null
                    },
                    onKeep = { applyCut(true) },
                    onOther = { applyCut(false) },
                    onUndoCut = { undoCut() },
                    onRedraw = {
                        cutController.redraw()
                        cutOverlay.hideLine()
                        cutPlane = null
                    },
                    onCancel = {
                        // 取消 = 清空本次 P0/P1 并退出切割模式；下次点「切割」重新开始。
                        cutController.reset()
                        exitCutMode()
                    },
                )
            }
        },
        initial = { content, attachments ->
            Log.i(TAG, "${model.id} stage initial start")
            // 重新加载 _cut.ply 时要往同一个内容根挂新实体
            stageContent = content

            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    // 本地生成的模型先过滤掉镜头前的黑色高斯层，避免两块"黑板"挡住模型
                    val path = if (model.fromStorage) {
                        runCatching { SplatFilter.ensureClean(File(model.assetPath)).absolutePath }
                            .getOrDefault(model.assetPath)
                    } else {
                        model.assetPath
                    }
                    GaussianSplattingResource(
                        path,
                        if (model.fromStorage) LoadType.FROM_STORAGE else LoadType.FROM_ASSETS,
                    )
                }
            }

            loaded.onFailure {
                Log.e(TAG, "${model.id} resource failed: ${it.message}", it)
                status = "加载失败：${it.message}"
            }

            val thumb = withContext(Dispatchers.IO) { loadThumbBitmap(context, model) }

            loaded.onSuccess { resource ->
                val node = Entity()
                val splat = GaussianSplattingComponent()
                splat.gaussianSplattingResource = resource
                // 性能模式在相机/模型快速移动时会有画面差异（闪烁），关掉用标准渲染
                splat.enablePerformanceMode = false
                node.components[GaussianSplattingComponent::class.java] = splat
                content.addEntity(node)

                // Stage 的原点/朝向是"打开 Stage 那一刻"的头位；用户转头后再打开，
                // 照片和模型会跟着新朝向走。这里换算回应用刚启动时的头位，
                // 保证每次都在应用一开始的位置出现。
                // 默认窗口就在应用启动位置（用户前方约 1.75m）。
                // 把窗口中心从窗口坐标空间换算到 Stage 坐标空间，
                // 沿窗口法线往用户方向退 1.75m 就是应用启动时的站位。
                val windowRoot = AppAnchor.windowRoot
                val stageRoot = controller.root ?: Entity().also {
                    content.addEntity(it)
                    controller.root = it
                }
                var anchored = false
                if (windowRoot != null) {
                    runCatching {
                        val winPos = stageRoot.convertPositionFrom(Vector3.ZERO, windowRoot)
                        val winQ = stageRoot.convertRotationFrom(Quat.identity(), windowRoot)
                        // 用"从用户指向窗口"的水平方向作为应用启动朝向，
                        // 照片/模型放在这个方向上，不再做 1.75m 后退（窗口距离不一定准）
                        val len = sqrt(winPos.x * winPos.x + winPos.z * winPos.z)
                        if (len > 0.05f) {
                            val dx = winPos.x / len
                            val dz = winPos.z / len
                            eye = Vector3(0f, 1.1f, 0f)
                            // baseQ.forward = (0,0,-1)，让它转到 (dx,0,dz)
                            yaw = kotlin.math.atan2(-dx, -dz)
                            anchored = true
                            Log.i(
                                TAG,
                                "anchor from window win=$winPos dir=($dx,$dz) yaw=$yaw",
                            )
                        }
                    }.onFailure {
                        Log.w(TAG, "window anchor failed: ${it.message}")
                    }
                }
                if (!anchored) {
                    eye = Vector3(0f, 1.1f, 0f)
                    yaw = 0f
                }
                Log.i(TAG, "${model.id} anchor eye=$eye yaw=$yaw")

                val bounds = runCatching { node.getVisualBounds(null) }.getOrNull()
                // getVisualBounds 会被几十米外的离群高斯拉爆（实测 22×25×122m），
                // 改用 2%~98% 分位数算"看得见的那坨点"，摆放和碰撞盒都用它。
                // 打开的是切过的 _cut 模型时：摆放/缩放按原始模型包围盒算，
                // 保证切后剩下的部分保持和原模型一致的大小比例，而不是被重新放大到 TARGET_SIZE。
                val cutSourceFile = File(model.assetPath)
                val cutSourceName = cutSourceFile.nameWithoutExtension
                val isCutAsset = cutSourceName.endsWith("_cut")
                val placementSourceFile = if (model.fromStorage && isCutAsset) {
                    val jobId = cutSourceName.removeSuffix("_cut")
                    File(context.filesDir, "models/$jobId.ply")
                        .takeIf { it.isFile } ?: cutSourceFile
                } else {
                    cutSourceFile
                }
                val robust = withContext(Dispatchers.IO) {
                    val f = if (model.fromStorage) {
                        runCatching { SplatFilter.ensureClean(placementSourceFile) }
                            .getOrDefault(placementSourceFile)
                    } else {
                        placementSourceFile
                    }
                    runCatching { SplatBounds.compute(f) }.getOrNull()
                }
                val size: Vector3
                val center: Vector3
                if (robust != null) {
                    size = Vector3(
                        robust[3] - robust[0],
                        robust[4] - robust[1],
                        robust[5] - robust[2],
                    )
                    center = Vector3(
                        (robust[0] + robust[3]) * 0.5f,
                        (robust[1] + robust[4]) * 0.5f,
                        (robust[2] + robust[5]) * 0.5f,
                    )
                    Log.i(TAG, "robust size=$size center=$center raw=${bounds?.size}")
                } else {
                    size = bounds?.size ?: Vector3.ZERO
                    center = bounds?.center ?: Vector3.ZERO
                }
                // 扁平模型（如整页网页截图）把 100 万点堆在薄平面上，标准渲染 overdraw
                // 爆表会卡死；这类模型强制开性能模式，正常立体模型维持标准渲染避免闪烁。
                // 阈值 0.25：区分本次卡死的截图模型(≈0.17)与正常的立体场景(≈0.29)。
                val flatness = size.z / maxOf(size.x, size.y, 0.001f)
                val isFlat = flatness < 0.25f && size.x > 0f && size.y > 0f
                splat.enablePerformanceMode = isFlat
                Log.i(TAG, "$model.id flatness=$flatness isFlat=$isFlat perfMode=$isFlat size=$size")
                // generated 模型固定等比放大 GENERATED_MODEL_SCALE 倍（原始 1:1 ×2.9，不归一化）；
                // 其余模型（内置示例）按 tree 调好的倍数等比放大。
                val isGeneratedModel = model.id == "generated" || model.id.startsWith("gen:")
                val scale = model.scaleOverride ?: if (isGeneratedModel) {
                    GENERATED_MODEL_SCALE
                } else {
                    scaleFor(size) * sampleScaleMul
                }
                val scene = isScene(size)

                // 可交互：碰撞盒挂在可视中心上，作为模型的子实体。
                // 根实体是高斯渲染体本身，手势命中后按 TargetEntity.hit(root) 归属到模型。
                val collider = Entity()
                collider.components[TransformComponent::class.java] = TransformComponent().apply {
                    setPosition(center)
                }
                collider.components[InteractableComponent::class.java] = InteractableComponent()
                collider.components[CollisionComponent::class.java] = CollisionComponent(
                    collisionShape = listOf(
                        ShapeResource.createBox(
                            Vector3(
                                maxOf(size.x, 0.02f),
                                maxOf(size.y, 0.02f),
                                maxOf(size.z, 0.02f),
                            )
                        )
                    ),
                    physicsMaterial = PhysicsMaterialResource(),
                )
                node.addChild(collider)

                // 用基准朝向测一次"近面距离/缩放"，之后缩放与手势不再逐帧求包围盒
                val baseQ = EulerAngles(0f, yaw, 0f).toQuat()
                val forward = baseQ.rotateVector(Vector3(0f, 0f, -1f))
                val zSign = if (center.z >= 0f) -1f else 1f
                val ySign = if (model.fromStorage || model.yDown) -1f else 1f
                node.components[TransformComponent::class.java]?.apply {
                    setQuaternion(baseQ)
                    setScaleVector(Vector3(scale, scale * ySign, scale * zSign))
                    setPosition(eye)
                }
                val placed = runCatching { node.getVisualBounds(null) }.getOrNull()
                // 用分位数包围盒时直接让 offsetFor 按几何公式算，避免被虚胖的 bounds 带偏
                val nearUnit = if (robust != null) 0f else placed?.let { b ->
                    val along = forward.x * (b.center.x - eye.x) +
                        forward.y * (b.center.y - eye.y) +
                        forward.z * (b.center.z - eye.z)
                    val spread = kotlin.math.abs(forward.x) * b.halfExtent.x +
                        kotlin.math.abs(forward.y) * b.halfExtent.y +
                        kotlin.math.abs(forward.z) * b.halfExtent.z
                    (along - spread) / scale
                }?.takeIf { it.isFinite() } ?: 0f

                placement = Placement(scale, center, size, scene, nearUnit)
                entity = node
                applyTransform()
                // 先不显示模型：等用户捏住照片、张开手后再展开
                node.enabled = revealed
                status = ""
                Log.i(
                    TAG,
                    "${model.id} mounted scale=$scale size=$size center=$center nearUnit=$nearUnit",
                )

                // 手部关节是全局坐标，转成 SpatialView 内容坐标再用
                if (controller.root == null) {
                    val root = Entity()
                    content.addEntity(root)
                    controller.root = root
                }

                if (thumb == null) {
                    // 没有缩略图（老模型/示例缺图）时退回直接显示
                    node.enabled = true
                    controller.revealWithoutAssets()
                }

                if (thumb != null && !controller.hasCard) {
                    // 卡片位置由 StageLayout 统一计算（距离/高度常量集中在那里）
                    val cardPos = StageLayout.cardPose(eye, yaw)
                    val assets = createPickupAssets(thumb, cardPos, yaw)
                    // 让照片卡片渲染在控制面板之上（order 小的后画、显示在前）
                    val bubbleOrder = DrawOrderGroup.create()
                    assets.cardBack.components[DrawOrderGroupComponent::class.java] =
                        DrawOrderGroupComponent(bubbleOrder, 1)
                    assets.card.components[DrawOrderGroupComponent::class.java] =
                        DrawOrderGroupComponent(bubbleOrder, 2)
                    panelEntity?.components[DrawOrderGroupComponent::class.java] =
                        DrawOrderGroupComponent(bubbleOrder, 3)
                    content.addEntity(assets.cardBack)
                    content.addEntity(assets.card)
                    assets.particles.forEach { content.addEntity(it) }
                    controller.attachCard(assets)
                }
            }

            panelEntity = attachments.entity(PANEL_ID)
            panelEntity?.let { content.addEntity(it) }

            cutPanelEntity = attachments.entity(CUT_PANEL_ID)
            cutPanelEntity?.let {
                it.enabled = false
                content.addEntity(it)
            }

            // 切割覆盖层的实体必须在 initial 里就创建好：
            // 实测运行时 addEntity 的实体不会被渲染，只有 initial 里加的才显示
            cutOverlay.prepare(content)

            // 面板的位置/朝向/启用状态统一在 applyTransform 里计算
            applyTransform()
        },
        update = { _, _ -> },
    )
}


/** 卡片阶段隐藏其它窗口（窗口层永远盖在 3D 之上，不收起会挡住照片卡片）。 */
/**
 * 在原图（SHARP 输入相机坐标）上按切面切一刀：把被切掉的一侧像素涂黑，保留侧保持原图像素。
 * 模型本地坐标即 OpenCV 相机坐标：u = w/2 + f*x/z, v = h/2 + f*y/z。
 * 用切点深度 z=pm.z 近似表面深度，逐像素判断所在切面侧。
 */
private fun makeCutOriginalPreview(
    src: Bitmap,
    fPx: Float,
    point: Vector3,
    normal: Vector3,
    keepPositive: Boolean,
    modelCenterZ: Float,
): Bitmap {
    val w = src.width
    val h = src.height
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(w * h)
    src.getPixels(px, 0, w, 0, 0, w, h)
    val cx = (w - 1) * 0.5f
    val cy = (h - 1) * 0.5f
    // 用模型可视中心的深度近似表面深度，比用切点深度更贴近实际成像平面
    val z0 = when {
        modelCenterZ > 0.05f -> modelCenterZ
        point.z > 0.05f -> point.z
        else -> 1.0f
    }
    val ax = z0 / fPx * normal.x
    val ay = z0 / fPx * normal.y
    val az = z0 * normal.z
    val baseX = -cx * ax - cy * ay + az - Vector3.dot(point, normal)
    for (y in 0 until h) {
        val row = y * w
        var s = baseX + y * ay
        for (x in 0 until w) {
            val keep = if (keepPositive) s >= 0f else s <= 0f
            if (!keep) px[row + x] = 255 shl 24 // 0xFF000000 黑色
            s += ax
        }
    }
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out
}

private fun hideOtherWindows(navigator: com.pico.spatial.ui.platform.containers.SpatialNavigator): Boolean {
    var galleryHidden = false
    listOf(
        SplatCatalog.BROWSER_CONTAINER_ID,
        SplatCatalog.UPLOAD_CONTAINER_ID,
        GALLERY_CONTAINER_ID,
    ).forEach { id ->
        // 浏览器窗口里的视频是 SurfaceView：只 minimize 的话 surface 仍可能留在空间里，
        // 上下黑边会像两块黑板挡在模型前面。浏览器直接 close，退出时再重新打开。
        //
        // 但 closeWindowContainer 对“本来就没开”的窗口也会成功返回，之前无条件记进隐藏列表，
        // 导致每次退出模型都凭空弹出一个浏览器。这里必须先确认浏览器确实开着。
        val ok = if (id == SplatCatalog.BROWSER_CONTAINER_ID) {
            if (SpaceMode.browserOpen) {
                runCatching { navigator.closeWindowContainer(id); true }.getOrElse { false }
            } else {
                false
            }
        } else {
            runCatching { navigator.minimizeWindowContainer(id) }.getOrElse { false }
        }
        // 只有真正隐藏成功的才记下来，退出时恢复它
        if (ok) SpaceMode.rememberHidden(id)
        if (ok && id == GALLERY_CONTAINER_ID) galleryHidden = true
        Log.i(TAG, "hide window $id = $ok")
    }
    // 去掉了无参 minimizeWindowContainer()：Stage 没注册时它收的是"当前窗口"，
    // 也就是画廊自己，卡片会整页消失。画廊已经按 id 收过一次。
    return galleryHidden
}

/** 退出模型时把之前隐藏的窗口恢复回去。 */
private fun restoreOtherWindows(navigator: com.pico.spatial.ui.platform.containers.SpatialNavigator) {
    SpaceMode.takeHidden().forEach { id ->
        val restored = runCatching { navigator.restoreWindowContainer(id) }.getOrElse { false }
        if (!restored) {
            // 窗口在 Stage 里被关掉了，restore 无效，直接重新打开
            runCatching { navigator.openWindowContainer(id, null, null) }
        }
        Log.i(TAG, "restore window $id restored=$restored")
    }
}

/** 读取模型缩略图作为拾取用的照片卡片（本地生成模型用 jpg，内置模型用 assets）。 */
private fun loadThumbBitmap(context: android.content.Context, model: SplatModel): Bitmap? {
    val file = model.thumbFile
    if (file != null) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        return BitmapFactory.decodeFile(
            file,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }
    if (model.thumbAsset.isBlank()) return null
    return runCatching {
        context.assets.open(model.thumbAsset).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}


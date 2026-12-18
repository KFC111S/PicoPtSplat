package com.jiarui.photosplat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiarui.photosplat.content.BrowserPage
import com.jiarui.photosplat.content.GalleryPage
import com.jiarui.photosplat.content.ModelStagePage
import com.jiarui.photosplat.content.UploadPage
import com.jiarui.photosplat.data.BubbleController
import com.jiarui.photosplat.data.EyeGazeProvider
import com.jiarui.photosplat.data.SfxPlayer
import com.jiarui.photosplat.data.SplatCatalog
import com.jiarui.photosplat.stage.HeadPose
import com.jiarui.photosplat.stage.awaitHeadPose
import com.jiarui.photosplat.stage.buildBubbleMesh
import com.jiarui.photosplat.stage.buildFlatDisc
import com.jiarui.photosplat.platform.BrowserContainerActivity
import com.jiarui.photosplat.platform.UploadContainerActivity
import com.pico.spatial.core.ecs.DrawOrderGroup
import com.pico.spatial.core.ecs.DrawOrderGroupComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val AMBIENT_BUBBLE_PANEL_ID = "browser_bubble"
private const val AMBIENT_BUBBLE_BAR_ID = "browser_bubble_bar"

/** 气泡用真实 3D 玻璃球（球壳 + 平面贴图）；出问题改 false 切回 2D 伪玻璃。 */
private const val USE_3D_GLASS = true

/** 图片贴在压扁的球面（透镜）上，边缘会有拉伸/弯曲；false 退回平面贴图。 */
private const val USE_LENS_IMAGE = true

/**
 * 整体放大倍数。球壳/圆盘/薄雾的半径、胶囊栏偏移、贴边距离都按它换算。
 *
 * 没有用 TransformComponent 的 setScale：球壳和圆盘网格每 2 帧用半径常量重建
 * （replaceWithMeshModel），缩放常量就是最稳的等价做法，也不会被动画循环重置。
 */
private const val BUBBLE_SCALE = 2f

/** 球壳基础半径（米，已按 BUBBLE_SCALE 放大）。 */
private const val SHELL_RADIUS = 0.16f * BUBBLE_SCALE

/**
 * 内芯圆盘半径（米，已按 BUBBLE_SCALE 放大）。取球壳的 0.15/0.16 —— 比球略小一圈，
 * 图片铺满整个气泡的正面，只留一圈很薄的玻璃边（和参考图一致）。
 */
private const val IMAGE_DISC_RADIUS = 0.137f * BUBBLE_SCALE

/**
 * 图片相对球心的 Z 偏移（米）。
 *
 * 碗口在 z=0、与球心同面，网格原点与球心重合；碗体往后凹，
 * 面片每帧朝眼睛旋转，投影始终保持在泡泡正中心，所以这里保持 0。
 */
private const val IMAGE_DISC_OFFSET = 0f

/** 碗口半径（米）：0.30 略小于玻璃内壁 0.32，边缘刚好贴上去。 */
private const val IMAGE_DOME_RADIUS = 0.30f

/** 碗深（米）：中心凹进球心后方 0.26，形成"往里看"的纵深感。 */
private const val IMAGE_BOWL_DEPTH = 0.16f

/** 图片内芯不透明度：略低于 1，让画面透出一点玻璃/环境，不再像实心贴纸。 */
private const val IMAGE_OPACITY = 0.85f


/** 球内薄雾球半径：略小于外壳，刚好贴在内壁内侧。 */
private const val HAZE_RADIUS = 0.155f * BUBBLE_SCALE

/** 气泡相对眼睛的正前方距离（米）与右移量（米）：落在视线右前方，不挡住窗口中心。 */
private const val BUBBLE_DISTANCE = 0.85f
private const val BUBBLE_RIGHT = 0.32f * BUBBLE_SCALE

/** 气泡中心到浏览器窗口右边缘的水平距离（米）：0.32 球半径 + 0.48 间隙。 */
private const val BUBBLE_WINDOW_GAP = 0.5f

/** 气泡相对窗口面前移的距离（米），避免与窗口面共面导致闪面。 */
private const val BUBBLE_WINDOW_NUDGE = 0.02f

/** 胶囊栏额外绕自身 Y 的翻转补偿：面板反面朝用户时改 180f（文字会镜像时用）。 */
private const val BAR_FACE_EXTRA_YAW = 0f

/** 凝视命中半径（米）：球壳 0.32 + 6cm 容差。 */
private const val GAZE_RADIUS = 0.38f

/** 滞回系数：已激活状态用更大的半径退出判定，避免视线扫过边缘时反复起停。 */
private const val GAZE_HYSTERESIS = 1.15f

/** 连续注视多久才激活悬停（毫秒）。 */
private const val GAZE_DELAY_MS = 150L

/** 悬停音量淡入淡出时长（毫秒）。 */
private const val GAZE_FADE_MS = 100f

/** 胶囊栏相对气泡中心的偏移（米）：下移一点、略微靠近用户。 */
private const val BAR_DROP = 0.23f * BUBBLE_SCALE
private const val BAR_FORWARD = 0.04f * BUBBLE_SCALE

/** 截图贴到球面前要做旋转/镜像：球面 UV 和平面图坐标系不一致，先在这里摆正。 */
// 内芯现在是自己生成的圆盘网格（UV 是常规 u→右、v→上），不需要再旋转
private const val TEXTURE_ROTATE_DEG = 0f
private const val TEXTURE_MIRROR_X = false
// 圆盘网格的 v = 0.5 + y/(2r)，v 随 +y 增大；实测不翻转（false）时画面才是正向。
// 之前置 true 会造成上下颠倒（LookAt 之后已由世界 Y 锁住上方向）。
private const val TEXTURE_FLIP_Y = false

/**
 * 球体内部的贴图：先裁成居中正圆，再按需要旋转 / 水平镜像，
 * 修正球面 UV 导致的 90° 旋转和镜像。
 */
private fun prepareBubbleTexture(
    src: android.graphics.Bitmap,
    feather: Boolean = true,
): android.graphics.Bitmap {
    // 整张截图都放进泡泡：不再裁掉左右/上下，直接把整幅图压进 512×512，
    // 鱼眼会把四周卷起来，所以内容会完整保留。
    val outW = 512
    val outH = 512
    val masked = android.graphics.Bitmap.createBitmap(
        outW, outH, android.graphics.Bitmap.Config.ARGB_8888,
    )
    android.graphics.Canvas(masked).drawBitmap(
        src,
        android.graphics.Rect(0, 0, src.width, src.height),
        android.graphics.Rect(0, 0, outW, outH),
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG),
    )
    val w = masked.width
    val h = masked.height
    val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    val matrix = android.graphics.Matrix()
    if (TEXTURE_ROTATE_DEG != 0f) matrix.postRotate(TEXTURE_ROTATE_DEG, w / 2f, h / 2f)
    if (TEXTURE_MIRROR_X) matrix.postScale(-1f, 1f, w / 2f, h / 2f)
    // 上下颠倒：UV 原点差异，做一次垂直翻转
    if (TEXTURE_FLIP_Y) matrix.postScale(1f, -1f, w / 2f, h / 2f)
    canvas.drawBitmap(
        masked,
        matrix,
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG),
    )

    // 2D 鱼眼：直接在像素层面做反向映射，中心保持原样、越靠边拉伸越夸张
    val warped = fisheyeWarp(out)

    if (feather) {
        val fw = warped.width
        val fh = warped.height
        val featherR = fw * 0.5f
        val featherPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                fw / 2f, fh / 2f, featherR,
                // 半球边缘是斜的，UV 上 28% 的羽化投影后只剩很细一圈，看起来还是硬边；
                // 从 60% 就开始缓降，投影到球面上才是真正柔和的过渡
                intArrayOf(
                    0xFFFFFFFF.toInt(),
                    0xFFFFFFFF.toInt(),
                    0xDCFFFFFF.toInt(),
                    0x8CFFFFFF.toInt(),
                    0x32FFFFFF,
                    0x00FFFFFF,
                ),
                floatArrayOf(0f, 0.60f, 0.75f, 0.88f, 0.96f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        }
        android.graphics.Canvas(warped).drawCircle(fw / 2f, fh / 2f, featherR, featherPaint)
    }

    return warped
}

/**
 * 2D 鱼眼反向映射（Inverse Mapping）。
 *
 * 对输出正方形里的每个像素，按归一化半径 r 找到源图采样半径：
 *   r_src = r + r² - r³   （r'(0)=1 中心不变形；r'(1)=0 边缘极致拉伸）
 * 输出圆外直接置透明，所以贴到圆形网格上刚好填满、不会露边。
 */
private fun fisheyeWarp(src: android.graphics.Bitmap): android.graphics.Bitmap {
    val w = src.width
    val h = src.height
    val cx = (w - 1) * 0.5f
    val cy = (h - 1) * 0.5f
    val rad = minOf(cx, cy).coerceAtLeast(1f)
    val srcPx = IntArray(w * h)
    src.getPixels(srcPx, 0, w, 0, 0, w, h)
    val outPx = IntArray(w * h)
    val centerPx = srcPx[(cy.toInt().coerceIn(0, h - 1)) * w + cx.toInt().coerceIn(0, w - 1)]

    for (y in 0 until h) {
        val ny = (y - cy) / rad
        val ny2 = ny * ny
        val row = y * w
        for (x in 0 until w) {
            val nx = (x - cx) / rad
            val r = kotlin.math.sqrt(nx * nx + ny2)
            if (r > 1f) {
                outPx[row + x] = 0
                continue
            }
            if (r < 1e-5f) {
                outPx[row + x] = centerPx
                continue
            }
            // 纯鱼眼：中心斜率 1（保持原样），边缘斜率 → 0（四周极度拉伸拉长）
            val rs = r + r * r - r * r * r
            // 强加上下拉伸：纵向采样半径再乘一个随半径增大的收缩系数，
            // 中心 r=0 时系数=1（不变形），越靠上下两端纵向放大越狠
            val vBoost = 1f - 0.35f * r * r
            val fx = cx + (nx / r) * rs * rad
            val fy = cy + (ny / r) * rs * vBoost * rad
            outPx[row + x] = bilinearSample(srcPx, w, h, fx, fy)
        }
    }

    val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    out.setPixels(outPx, 0, w, 0, 0, w, h)
    return out
}

/** 双线性采样，避免鱼眼边缘出现明显锯齿/马赛克。 */
private fun bilinearSample(px: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
    val x0 = kotlin.math.floor(fx).toInt().coerceIn(0, w - 1)
    val y0 = kotlin.math.floor(fy).toInt().coerceIn(0, h - 1)
    val x1 = (x0 + 1).coerceAtMost(w - 1)
    val y1 = (y0 + 1).coerceAtMost(h - 1)
    val tx = (fx - x0).coerceIn(0f, 1f)
    val ty = (fy - y0).coerceIn(0f, 1f)
    val c00 = px[y0 * w + x0]
    val c10 = px[y0 * w + x1]
    val c01 = px[y1 * w + x0]
    val c11 = px[y1 * w + x1]
    val w00 = (1f - tx) * (1f - ty)
    val w10 = tx * (1f - ty)
    val w01 = (1f - tx) * ty
    val w11 = tx * ty
    val a = ((c00 ushr 24) and 0xFF) * w00 + ((c10 ushr 24) and 0xFF) * w10 +
        ((c01 ushr 24) and 0xFF) * w01 + ((c11 ushr 24) and 0xFF) * w11
    val r = ((c00 ushr 16) and 0xFF) * w00 + ((c10 ushr 16) and 0xFF) * w10 +
        ((c01 ushr 16) and 0xFF) * w01 + ((c11 ushr 16) and 0xFF) * w11
    val g = ((c00 ushr 8) and 0xFF) * w00 + ((c10 ushr 8) and 0xFF) * w10 +
        ((c01 ushr 8) and 0xFF) * w01 + ((c11 ushr 8) and 0xFF) * w11
    val b = (c00 and 0xFF) * w00 + (c10 and 0xFF) * w10 +
        (c01 and 0xFF) * w01 + (c11 and 0xFF) * w11
    return (a.toInt().coerceIn(0, 255) shl 24) or
        (r.toInt().coerceIn(0, 255) shl 16) or
        (g.toInt().coerceIn(0, 255) shl 8) or
        b.toInt().coerceIn(0, 255)
}

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        // 默认窗口：画廊页面。
        DefaultWindowContainer {
            PicoTheme {
                GalleryPage()
            }
        }

        // 浏览器窗口：PC 版网页 + OK 手势截帧。
        WindowContainer(
            id = SplatCatalog.BROWSER_CONTAINER_ID,
            form = Form.Planar,
            defaultSize = WindowContainerSize(1.3f, 0.85f, 1.3f, LengthUnit.Meters),
            targetActivity = BrowserContainerActivity::class.java,
        ) {
            PicoTheme {
                BrowserPage()
            }
        }

        // 上传/生成窗口：照片 -> SHARP 重建 -> 模型 Stage。
        WindowContainer(
            id = SplatCatalog.UPLOAD_CONTAINER_ID,
            form = Form.Planar,
            defaultSize = WindowContainerSize(1.2f, 0.9f, 1.2f, LengthUnit.Meters),
            targetActivity = UploadContainerActivity::class.java,
        ) {
            PicoTheme {
                UploadPage()
            }
        }

        // 空白 Stage：浏览器打开时进入 Full Space，手部追踪（OK 手势）才有数据。
        // 这里同时挂载浏览器截图后的气泡面板：Stage 无边界，
        // 面板才能真正浮在浏览器窗口旁边的空间里（WindowContainer 内的 3D 内容会被裁掉）。
        Stage(id = SplatCatalog.AMBIENT_STAGE_ID) {
            PicoTheme {
                AmbientBubbleStage()
            }
        }

        // 模型查看 Stage：无边界，模型直接悬浮在空间里。
        Stage(id = SplatCatalog.STAGE_ID) {
            PicoTheme {
                ModelStagePage(bundle)
            }
        }
    }

/**
 * AMBIENT Stage 里的空间气泡面板。
 *
 * 面板内容是浏览器 OK 手势截到的画面 + 「生成」按钮；
 * 位置跟着头显走（视线右前方），显示与否由 [BrowserBubbleState] 决定。
 */
/**
 * 图片面片的世界朝向（LookAt）：法线 +Z 指向 eye，上方向对齐世界 Y。
 * 用四元数直接从正交基构造，避免欧拉角在父级 yaw/pitch 复合后产生面内倾斜。
 */
private fun lookAtQuat(center: Vector3, eye: Vector3): Quat? {
    var zx = eye.x - center.x
    var zy = eye.y - center.y
    var zz = eye.z - center.z
    val zLen = kotlin.math.sqrt(zx * zx + zy * zy + zz * zz)
    if (zLen < 0.001f) return null
    zx /= zLen; zy /= zLen; zz /= zLen

    // x = normalize(up × z)，up = (0,1,0) → (zz, 0, -zx)
    var xx = zz
    var xy = 0f
    var xz = -zx
    val xLen = kotlin.math.sqrt(xx * xx + xz * xz)
    if (xLen < 0.001f) {
        // 眼睛正在气泡正上方/正下方：任取一个水平右向量兜底
        xx = 1f; xz = 0f
    } else {
        xx /= xLen; xz /= xLen
    }
    // y = z × x（保证正交且右手）
    val yx = zy * xz - zz * xy
    val yy = zz * xx - zx * xz
    val yz = zx * xy - zy * xx

    // 基矩阵转四元数（列向量分别是 x/y/z 轴）
    val m00 = xx; val m01 = yx; val m02 = zx
    val m10 = xy; val m11 = yy; val m12 = zy
    val m20 = xz; val m21 = yz; val m22 = zz
    val tr = m00 + m11 + m22
    return if (tr > 0f) {
        val s = kotlin.math.sqrt(tr + 1f) * 2f
        Quat((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
    } else if (m00 > m11 && m00 > m22) {
        val s = kotlin.math.sqrt(1f + m00 - m11 - m22) * 2f
        Quat(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
    } else if (m11 > m22) {
        val s = kotlin.math.sqrt(1f + m11 - m00 - m22) * 2f
        Quat((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
    } else {
        val s = kotlin.math.sqrt(1f + m22 - m00 - m11) * 2f
        Quat((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
    }.normalize()
}

@Composable
private fun AmbientBubbleStage() {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    // 头显追踪：气泡要贴到「当前」视线右前方，而不是打开 Stage 那一刻的头位
    val hmd = remember { HMDTrackingProvider() }
    // 气泡的基准位置/朝向（动画循环只在这上面叠加漂浮偏移）
    var basePos by remember { mutableStateOf(Vector3(0.95f, 1.15f, -1.2f)) }
    var baseYaw by remember { mutableFloatStateOf(-38f) }
    // Stage 空间的根实体：把浏览器窗口锚点换算到 Stage 坐标时作为起点
    var stageRoot by remember { mutableStateOf<Entity?>(null) }

    /**
     * 胶囊栏位置：在气泡的局部坐标系里取「正下方 + 稍微靠用户」，
     * 再按气泡当前朝向旋转回世界坐标。球怎么转，栏都跟着转到球的正下方。
     */
    fun barBaseFor(base: Vector3, q: Quat): Vector3 {
        val local = q.rotateVector(Vector3(0f, -BAR_DROP, BAR_FORWARD))
        return Vector3(base.x + local.x, base.y + local.y, base.z + local.z)
    }

    // 音效只初始化一次（assets/audio_config.json → res/raw），退出 Stage 时释放 SoundPool
    LaunchedEffect(Unit) { SfxPlayer.init(context) }
    DisposableEffect(Unit) {
        hmd.start()
        onDispose {
            hmd.stop()
            // 不再 release 音效池：模型 Stage 的拾取音效还要用，池子跟进程一起活
        }
    }

    // 眼动数据通道：只负责启动/停止 + 低频打点验证，暂不参与气泡的注视判定
    val eyeGaze = remember { EyeGazeProvider() }
    LaunchedEffect(Unit) {
        eyeGaze.start()
        while (true) {
            delay(2000)
            val ray = eyeGaze.gazeOrNull()
            android.util.Log.i(
                "EyeTracking",
                if (ray != null) {
                    "src=eye origin=%.2f,%.2f,%.2f".format(ray.origin.x, ray.origin.y, ray.origin.z)
                } else {
                    "src=hmd (eye tracking unavailable)"
                },
            )
        }
    }
    DisposableEffect(Unit) {
        onDispose { eyeGaze.stop() }
    }

    /** 气泡点击：先播音效再走原有生成流程（炸开动画期间忽略重复点击）。 */
    fun onBubbleClick() {
        if (BubbleController.state.generating || BubbleController.burstStartMs != null) return
        SfxPlayer.play("bubble_pop")
        BubbleController.onGenerateClicked(scope, context, navigator)
    }

    // 面板固定 300x300dp（正圆），随 BUBBLE_SCALE 一起放大后换算成像素传给 AttachmentPanel
    val bubbleSizePx = with(density) { (300.dp * BUBBLE_SCALE).roundToPx() }
    // 3D 模式下隐形点击热区比球大一圈，方便点到（同样按倍数放大，否则球边上一半点不到）
    val hitSizePx = with(density) { (360.dp * BUBBLE_SCALE).roundToPx() }
    val barWidthPx = with(density) { (300.dp * BUBBLE_SCALE).roundToPx() }
    val barHeightPx = with(density) { (64.dp * BUBBLE_SCALE).roundToPx() }

    var panelEntity by remember { mutableStateOf<Entity?>(null) }
    var barEntity by remember { mutableStateOf<Entity?>(null) }
    // 3D 玻璃球的根实体（球壳 + 贴图平面都挂在它下面）
    var glassRoot by remember { mutableStateOf<Entity?>(null) }
    // 图片面片实体：只给它自己设绕 X 的局部俯仰，别动球壳/薄雾/胶囊栏
    var imageEntity by remember { mutableStateOf<Entity?>(null) }
    // 鱼眼贴图是否已经算完：没算完前不显示面片，避免先闪一块白色
    var imageTextureReady by remember { mutableStateOf(false) }
    // 三个透明材质的引用：炸开时按进度做淡出（不持有就无法改 opacity）
    var glassShellMaterial by remember { mutableStateOf<PhysicallyBasedMaterial?>(null) }
    var glassHazeMaterial by remember { mutableStateOf<PhysicallyBasedMaterial?>(null) }
    // 炸开进度 0..1，供 2D 面板（胶囊栏/热区）的 graphicsLayer 使用
    var burstP by remember { mutableFloatStateOf(0f) }
    // 贴图平面的材质，截图更新时换纹理
    var glassPlaneMaterial by remember { mutableStateOf<UnlitMaterial?>(null) }
    // 球壳网格：每帧 replaceWithMeshModel 做顶点级蠕动
    var bubbleShellMesh by remember { mutableStateOf<MeshResource?>(null) }
    // 球壳/薄雾实体：蠕动改成缩放它们（每帧只写 Transform），不再重建网格
    var glassShellEntity by remember { mutableStateOf<Entity?>(null) }
    var glassHazeEntity by remember { mutableStateOf<Entity?>(null) }
    // 内芯圆盘网格：同样每帧重建，边缘跟着外壳一起被「拉伸」
    var bubbleImageMesh by remember { mutableStateOf<MeshResource?>(null) }
    // UI 只读逻辑层状态，不持有任何业务状态
    val bubble = BubbleController.state

    SpatialView(
        modifier = Modifier.fillMaxSize(),
        attachments = {
            if (!USE_3D_GLASS) {
            // 兜底：2D 伪玻璃球（出问题时把 USE_3D_GLASS 改成 false 即可切回）
            AttachmentPanel(
                id = AMBIENT_BUBBLE_PANEL_ID,
                size = androidx.compose.ui.unit.IntSize(bubbleSizePx, bubbleSizePx),
            ) {
                // 尺寸锁死在最外层 300dp 的 Box 上；所有特效（含 border）都在内层 fillMaxSize，
                // 这样边框/渐变/描边都不可能把面板撑大，实体位置也就不会漂。
                Box(modifier = Modifier.size(300.dp * BUBBLE_SCALE)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.1f))
                            .border(
                                width = 1.5.dp,
                                brush = Brush.linearGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.8f),
                                        Color.Transparent,
                                        Color.White.copy(alpha = 0.3f),
                                    ),
                                ),
                                shape = CircleShape,
                            )
                            .clickable {
                                onBubbleClick()
                            },
                    ) {
                    bubble.bitmap?.let { bitmap ->
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    // 球面顶部反光（灵魂高光）：左上角径向渐变
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(Color.White.copy(alpha = 0.6f), Color.Transparent),
                                    center = Offset(80f, 80f),
                                    radius = 200f,
                                ),
                            ),
                    )
                    // 底部暗角：增加体积感，也给将来放文字/按钮留位置
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.4f)),
                                    startY = 300f,
                                ),
                            ),
                    )
                    }   // 内层球体
                }       // 外层固定尺寸 Box
            }           // AttachmentPanel
            } else {
                // 3D 模式：视觉是 3D 玻璃球，这里只叠两层 2D：
                // ① 球边缘的菲涅尔亮环（SDK 的 PBR 没有 IOR 参数，用渐变环模拟）
                // ② 球下方悬浮的胶囊操作栏
                AttachmentPanel(
                    id = AMBIENT_BUBBLE_PANEL_ID,
                    size = androidx.compose.ui.unit.IntSize(hitSizePx, hitSizePx),
                ) {
                    // 纯透明点击热区：不画任何弧线/描边，视觉全部交给 3D 球体
                    Box(
                        modifier = Modifier
                            .size(300.dp * BUBBLE_SCALE)
                            // 炸开：热区跟着放大并淡出（看不见，但保证动画期间点击区域同步）
                            .graphicsLayer {
                                val s = 1f + 2.2f * burstP
                                scaleX = s
                                scaleY = s
                                alpha = 1f - burstP
                            }
                            .clip(CircleShape)
                            .clickable {
                                onBubbleClick()
                            },
                    )
                }
                AttachmentPanel(
                    id = AMBIENT_BUBBLE_BAR_ID,
                    size = androidx.compose.ui.unit.IntSize(barWidthPx, barHeightPx),
                ) {
                    Box(
                        modifier = Modifier
                            .size(300.dp * BUBBLE_SCALE, 64.dp * BUBBLE_SCALE)
                            // 炸开：胶囊栏跟着放大并淡出
                            .graphicsLayer {
                                val s = 1f + 2.2f * burstP
                                scaleX = s
                                scaleY = s
                                alpha = 1f - burstP
                            }
                            .clip(RoundedCornerShape(32.dp * BUBBLE_SCALE))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .clickable {
                                onBubbleClick()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("点击生成", fontSize = (20f * BUBBLE_SCALE).sp, color = Color.White)
                    }
                }
            }
        },
        initial = { content, attachments ->
            // Stage 空间的根实体：浏览器窗口锚点 → Stage 坐标的换算起点
            val spaceRoot = Entity()
            content.addEntity(spaceRoot)
            stageRoot = spaceRoot

            val entity = attachments.entity(AMBIENT_BUBBLE_PANEL_ID)
            panelEntity = entity
            entity?.let { content.addEntity(it) }
            // 使用者右前方。Stage 原点在地面，y 必须给视线高度（约 1.3m），
            // 之前给 y=0 实际摆在了右脚前方的地板上，所以看不见。
            entity?.components[TransformComponent::class.java]?.apply {
                // 位置/朝向由 basePos、baseYaw 决定（截图后按当前头位重新计算），
                // 这里只是给一个初始值，动画循环每帧会覆写成最新的基准 + 漂浮偏移。
                setPosition(basePos)
                setQuaternion(EulerAngles(0f, baseYaw, 0f).toQuat())
            }
            entity?.enabled = false
            android.util.Log.i("PhotoSplat", "ambient bubble panel entity=$entity")

            if (USE_3D_GLASS) {
                // 底部胶囊栏：和球同一个朝向，往下挪一点、稍微靠近用户
                val bar = attachments.entity(AMBIENT_BUBBLE_BAR_ID)
                barEntity = bar
                bar?.let { content.addEntity(it) }
                bar?.components[TransformComponent::class.java]?.apply {
                    val q = EulerAngles(0f, baseYaw, 0f).toQuat()
                    setPosition(barBaseFor(basePos, q))
                    setQuaternion(q)
                }
                bar?.enabled = false

                // 玻璃壳 + 平面贴图：外壳给真实高光/环境反射，平面保证图片不变形
                val root = Entity()
                root.components[TransformComponent::class.java]?.apply {
                    setPosition(basePos)
                    setQuaternion(EulerAngles(0f, baseYaw, 0f).toQuat())
                }

                val drawOrderGroup = DrawOrderGroup.create()
                val glassMaterial = PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT).apply {
                    setOpacity(0.22f)
                    setRoughness(0.05f)
                    setMetallic(0f)
                    // 半透明层不写深度，否则会把后面同样半透明的图片挡掉
                    setDepthWrite(false)
                }
                // 球壳用可重建顶点的网格：每帧按噪声位移顶点，做真正的表面蠕动
                glassShellMaterial = glassMaterial
                // 球壳网格只建一次（高细分静态网格）：原来的"每 2 帧重建顶点"是掉帧主因，
                // 蠕动感改由每帧的轻微非等比缩放实现，代价几乎为零。
                val shellMesh = MeshResource.createWithMeshModel(
                    buildBubbleMesh(SHELL_RADIUS, 0f, rings = 48, segments = 96),
                    null,
                    "bubble_shell",
                )
                bubbleShellMesh = shellMesh
                val shell = Entity()
                shell.components[ModelComponent::class.java] =
                    ModelComponent(shellMesh, glassMaterial)
                root.addChild(shell)
                glassShellEntity = shell

                // 内芯缩到 0.18m，绝对方角不露出球外；
                // 贴图带圆形 alpha 遮罩 + TRANSPARENT 混合，图片边缘自然融进球里
                // 用 Unlit：不受场景光照衰减影响，球内画面保持原亮度
                // 内芯半透明：透过图片能看到球壳的反光和背后的环境，更像「浸在玻璃里」。
                // 圆形是几何裁剪出来的，不需要 alpha 遮罩，所以不会出现黑边；
                // 渲染顺序由 DrawOrderGroup 固定，也不会和球壳互相插队。
                // 图片本体保持 Unlit：亮度稳定，不会因为场景光照变暗
                val planeMaterial = UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                    setBaseColor(Color4(1f, 1f, 1f, 1f))
                    setOpacity(IMAGE_OPACITY)
                    setDepthWrite(false)
                }
                glassPlaneMaterial = planeMaterial
                // 内芯：纯平圆盘（z=0），铺满气泡正面，UV 按包围方形映射，画面不拉伸；
                // 网格会在主循环里按同样的波形重建，让图片边缘跟着球壳一起蠕动
                val imageMesh = MeshResource.createWithMeshModel(
                    // 饱满半球鼓包：中心 z=+0.30（贴近玻璃前端），边缘 z=0 回到赤道
                    buildFlatDisc(
                        radius = IMAGE_DOME_RADIUS,
                        segments = 128,
                        rings = 40,
                        time = 0f,
                        wobbleScale = 0f,
                        edgeStretch = 1f,
                        bulge = 0f,
                        capRadius = IMAGE_DOME_RADIUS,
                    ),
                    null,
                    "bubble_image_disc",
                )
                bubbleImageMesh = imageMesh
                val plane = Entity()
                // 面片朝向由动画循环用 lookAt 四元数每帧写入（不依赖欧拉角）
                // 图片是玻璃球根节点(root)的子节点，只在球局部坐标系里沿 +Z 前移，
                // 不参与任何每帧朝向计算：球怎么动，图片就跟着怎么动，两者永远是一个刚体。
                plane.components[TransformComponent::class.java] = TransformComponent().apply {
                    setQuaternion(Quat.identity())
                    setPosition(Vector3(0f, 0f, IMAGE_DISC_OFFSET))
                }
                plane.components[ModelComponent::class.java] =
                    ModelComponent(imageMesh, planeMaterial)
                // 同一个 draw order group：order 小的后画、显示在前面。
                // 球壳 order=1（在前），内芯 order=2（在后），顺序固定，不受距离排序影响。
                plane.components[DrawOrderGroupComponent::class.java] =
                    DrawOrderGroupComponent(drawOrderGroup, 4)
                shell.components[DrawOrderGroupComponent::class.java] =
                    DrawOrderGroupComponent(drawOrderGroup, 1)

                imageEntity = plane
                // 贴图还没生成时先隐藏，等 LaunchedEffect 算完鱼眼再显示
                plane.enabled = imageTextureReady
                root.addChild(plane)

                // 球内薄雾：贴着外壳内壁的半透明白球，盖在图片前面，
                // 让画面像「隔着一层介质」而不是实心贴纸
                val hazeMaterial = PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT).apply {
                    setBaseColor(Color4(1f, 1f, 1f, 1f))
                    setOpacity(0.15f)
                    setRoughness(0.5f)
                    setMetallic(0f)
                    setDepthWrite(false)
                }
                val haze = Entity()
                haze.components[ModelComponent::class.java] =
                    ModelComponent(MeshResource.createSphere(HAZE_RADIUS), hazeMaterial)
                haze.components[DrawOrderGroupComponent::class.java] =
                    DrawOrderGroupComponent(drawOrderGroup, 3)
                glassHazeMaterial = hazeMaterial
                root.addChild(haze)
                glassHazeEntity = haze

                root.enabled = false
                content.addEntity(root)
                glassRoot = root
                android.util.Log.i("PhotoSplat", "3d glass root=$root")
            }
        },
    )

    // 截图更新时换纹理
    LaunchedEffect(bubble.bitmap) {
        val bmp = bubble.bitmap ?: return@LaunchedEffect
        // 圆形鱼眼盘：边缘做 alpha 羽化，画面自然融进玻璃，不再是一圈硬边
        val masked = withContext(Dispatchers.Default) { prepareBubbleTexture(bmp, feather = true) }
        glassPlaneMaterial?.setBaseColorTexture(TextureResource.create(masked))
        // 贴图就绪后再显示面片，杜绝"先白后图"
        imageTextureReady = true
        imageEntity?.enabled = true
    }

    /**
     * 优先把气泡贴到浏览器窗口右边缘（方案 B）：
     * edge 是窗口右边缘中点（BrowserPage 的 CenterEnd 锚点），right 是窗口右向量。
     * 返回 false 表示没有锚点或换算失败，调用方回退到「视线右前方」。
     */
    suspend fun anchorToBrowser(): Boolean {
        val spaceRoot = stageRoot ?: return false
        val winRoot = BubbleController.browserWindowRoot ?: return false
        val winQ = spaceRoot.convertRotationFrom(Quat.identity(), winRoot)
        val edge = spaceRoot.convertPositionFrom(Vector3.ZERO, winRoot)
        val right = winQ.rotateVector(Vector3(1f, 0f, 0f))
        val base = Vector3(
            edge.x + right.x * BUBBLE_WINDOW_GAP,
            edge.y,
            edge.z + right.z * BUBBLE_WINDOW_GAP,
        )
        val eye = runCatching { hmd.latestData.hmdPose }.getOrNull()
            ?.takeIf { it.position != Vector3.ZERO }?.position
        // 正面法线是 +Z：绕 Y 用 atan2(dx,dz) 对准用户的水平方向
        val yaw = if (eye != null) {
            kotlin.math.atan2(eye.x - base.x, eye.z - base.z)
        } else {
            winQ.toEulerAngles().yaw
        }
        // 沿气泡正前方（指向用户）前移一点，避免与窗口共面导致闪面
        val forward = EulerAngles(0f, yaw, 0f).toQuat().rotateVector(Vector3(0f, 0f, -1f))
        basePos = Vector3(
            base.x + forward.x * BUBBLE_WINDOW_NUDGE,
            base.y,
            base.z + forward.z * BUBBLE_WINDOW_NUDGE,
        )
        baseYaw = yaw
        return true
    }

    /** 保底定位：当前视线右前方（没有浏览器锚点时用）。 */
    suspend fun anchorToHead() {
        val pose = awaitHeadPose {
            runCatching { hmd.latestData.hmdPose }.getOrNull()?.let { p ->
                if (p.position == Vector3.ZERO) null else HeadPose(p.position, p.rotation)
            }
        } ?: return
        val headYaw = pose.rotation.toEulerAngles().yaw
        val headQ = EulerAngles(0f, headYaw, 0f).toQuat()
        val forward = headQ.rotateVector(Vector3(0f, 0f, -1f))
        val right = headQ.rotateVector(Vector3(1f, 0f, 0f))
        val eye = pose.position
        val pos = Vector3(
            eye.x + forward.x * BUBBLE_DISTANCE + right.x * BUBBLE_RIGHT,
            eye.y,
            eye.z + forward.z * BUBBLE_DISTANCE + right.z * BUBBLE_RIGHT,
        )
        basePos = pos
        // 与 anchorToBrowser 同一约定：正面法线 +Z 指向用户
        baseYaw = kotlin.math.atan2(eye.x - pos.x, eye.z - pos.z)
    }

    // 截图后每 250ms 重算一次：拖动/缩放浏览器窗口时气泡跟着走。
    LaunchedEffect(bubble.visible) {
        if (!BubbleController.state.visible) return@LaunchedEffect
        var mode = ""
        var tick = 0
        while (BubbleController.state.visible) {
            val anchored = runCatching { anchorToBrowser() }.getOrElse { e ->
                android.util.Log.w("BubbleAnim", "browser anchor failed: ${e.message}")
                false
            }
            if (!anchored) anchorToHead()
            val next = if (anchored) "browser" else "fallback-head"
            if (next != mode) {
                mode = next
                android.util.Log.i("BubbleAnim", "anchor=$mode pos=%s yaw=%.1f".format(basePos, baseYaw))
            } else if (anchored && tick % 4 == 0) {
                android.util.Log.i("BubbleAnim", "anchor=browser pos=%s".format(basePos))
            }
            tick++
            delay(250)
        }
    }

    // 显隐 + 失重漂浮：玻璃球、热区、胶囊栏同步做轻微正弦起伏
    LaunchedEffect(Unit) {
        var frame = 0
        // 必须用「相对时间」：currentTimeMillis 已经是 1.7e9 秒的量级，
        // 转 Float 后精度只剩几十秒，每帧的增量会被浮点直接吃掉（动效看起来是静止的）
        val startMs = System.currentTimeMillis()
        android.util.Log.i("BubbleAnim", "anim loop started")
        // 凝视状态：只在这个协程内使用，不需要 Compose state（避免每帧重组）
        var gazeSinceMs = 0L
        var gazeActive = false
        var hoverVolume = 0f
        // 帧率诊断：每 2 秒打一次，确认动画循环没有被重建开销拖慢
        var fpsAt = System.currentTimeMillis()
        var fpsFrames = 0
        while (true) {
            // 炸开动画期间实体必须保持 enabled，动画播完（endBurst）才真正隐藏
            val burstStart = BubbleController.burstStartMs
            val visible = BubbleController.state.visible || burstStart != null
            panelEntity?.enabled = visible
            barEntity?.enabled = visible
            glassRoot?.enabled = visible

            // 打断点：炸开或隐藏时立即静音 + 重置凝视，避免「球炸了还在响」
            val hoverAllowed = BubbleController.state.visible && burstStart == null
            if (!hoverAllowed) {
                gazeSinceMs = 0L
                if (gazeActive) {
                    gazeActive = false
                    android.util.Log.i("Gaze", "idle (burst/hidden)")
                }
                if (hoverVolume != 0f) {
                    hoverVolume = 0f
                    SfxPlayer.setLoopVolume(0f)
                }
            }

            if (visible) {
                val time = (System.currentTimeMillis() - startMs) / 1000f
                // 炸开进度：0.22 秒内从 0 → 1（没在炸时恒为 0，尺寸/透明度保持基准）
                val burstPNow = if (burstStart != null) {
                    ((System.currentTimeMillis() - burstStart) / 220f).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val burstScale = 1f + 2.2f * burstPNow   // 1 → 3.2 倍
                val fade = 1f - burstPNow                 // 1 → 0
                if (burstP != burstPNow) burstP = burstPNow

                // 凝视判定：优先眼动射线，取不到则降级用 HMD 朝向
                if (hoverAllowed) {
                    val eyeRay = eyeGaze.gazeOrNull()
                    val hmdSample = runCatching { hmd.latestData.hmdPose }.getOrNull()
                    var ox = 0f; var oy = 0f; var oz = 0f
                    var fx = 0f; var fy = 0f; var fz = 0f
                    val hasRay = if (eyeRay != null) {
                        ox = eyeRay.origin.x; oy = eyeRay.origin.y; oz = eyeRay.origin.z
                        fx = eyeRay.forward.x; fy = eyeRay.forward.y; fz = eyeRay.forward.z
                        true
                    } else if (hmdSample != null && hmdSample.position != Vector3.ZERO) {
                        val fwd = hmdSample.rotation.rotateVector(Vector3(0f, 0f, -1f))
                        ox = hmdSample.position.x; oy = hmdSample.position.y; oz = hmdSample.position.z
                        fx = fwd.x; fy = fwd.y; fz = fwd.z
                        true
                    } else {
                        false
                    }

                    var hit = false
                    if (hasRay) {
                        // 球-射线：t 为球心在射线上的投影距离，d² 为垂距平方
                        // 用基准位置（漂浮摆动只有 1cm，不影响判定）
                        val cx = basePos.x - ox
                        val cy = basePos.y - oy
                        val cz = basePos.z - oz
                        val t = fx * cx + fy * cy + fz * cz
                        if (t > 0f) {
                            val d2 = cx * cx + cy * cy + cz * cz - t * t
                            val radius = if (gazeActive) GAZE_RADIUS * GAZE_HYSTERESIS else GAZE_RADIUS
                            hit = d2 <= radius * radius
                        }
                    }

                    val nowMs = System.currentTimeMillis()
                    if (hit) {
                        if (gazeSinceMs == 0L) gazeSinceMs = nowMs
                        if (!gazeActive && nowMs - gazeSinceMs >= GAZE_DELAY_MS) {
                            gazeActive = true
                            SfxPlayer.startLoop("hover_loop")
                            android.util.Log.i("Gaze", "active after ${nowMs - gazeSinceMs}ms")
                        }
                    } else {
                        gazeSinceMs = 0L
                        if (gazeActive) {
                            gazeActive = false
                            android.util.Log.i("Gaze", "idle")
                        }
                    }

                    // 音量 100ms 线性淡入/淡出（16ms 一帧，约 6 帧）
                    val target = if (gazeActive) 1f else 0f
                    val step = 16f / GAZE_FADE_MS
                    hoverVolume = if (hoverVolume < target) {
                        minOf(target, hoverVolume + step)
                    } else {
                        maxOf(target, hoverVolume - step)
                    }
                    SfxPlayer.setLoopVolume(hoverVolume)
                }
                // 上下 2cm、左右 8mm、相位错开，形成很慢的 8 字漂浮
                // 位移只留很小的一点（原来上下 5cm 像电梯，不是泡泡的感觉）
                val dy = kotlin.math.sin(time * 1.1f) * 0.012f
                val dx = kotlin.math.sin(time * 0.83f) * 0.006f
                // 只保留绕 Y 的轻微摆动；不做 roll 侧倾
                val yaw = baseYaw + kotlin.math.sin(time * 1.4f) * 2.5f
                val quat = EulerAngles(0f, yaw, 0f).toQuat()
                // 基准由截图时的头位决定（basePos/baseYaw），这里每帧只读不写，只叠漂浮偏移
                val glassBase = basePos
                // 胶囊栏在气泡局部坐标系里取正下方，跟着球一起转
                val barBase = barBaseFor(basePos, quat)

                // 蠕动不再每帧重建顶点（那是掉帧的主因：30fps 的 CPU 重建 + 大量临时对象）。
                // 改成给球壳/薄雾写一个很轻的非等比缩放：三轴各自不同相位的正弦，
                // 仍然是"被气流推着鼓动"的肥皂泡感，但每帧只写 Transform，几乎不耗 CPU。
                val bw1 = 1f + 0.014f * kotlin.math.sin(time * 1.3f)
                val bw2 = 1f + 0.014f * kotlin.math.sin(time * 1.7f + 1.1f)
                val bw3 = 1f + 0.014f * kotlin.math.sin(time * 1.1f + 2.3f)
                runCatching {
                    glassShellEntity?.components[TransformComponent::class.java]?.apply {
                        setScaleVector(
                            Vector3(bw1 * burstScale, bw2 * burstScale, bw3 * burstScale),
                        )
                    }
                    glassHazeEntity?.components[TransformComponent::class.java]?.apply {
                        setScaleVector(
                            Vector3(bw1 * burstScale, bw2 * burstScale, bw3 * burstScale),
                        )
                    }
                    // 图片只跟炸开缩放，不参加蠕动，避免画面被拉伸变形。
                    // 必须每帧都写回 burstScale（包括 1f）：否则炸开中途截图、泡泡被复用，
                    // 图片会一直停留在放大后的 3.2 倍状态。
                    imageEntity?.components[TransformComponent::class.java]?.apply {
                        setScaleVector(Vector3(burstScale, burstScale, burstScale))
                    }
                }.onFailure {
                    android.util.Log.e("PhotoSplat", "bubble scale failed", it)
                }

                // 炸开时三个材质一起淡出（不炸时 fade=1，等于写回基准值）
                runCatching {
                    glassShellMaterial?.setOpacity(0.22f * fade)
                    glassPlaneMaterial?.setOpacity(IMAGE_OPACITY * fade)
                    glassHazeMaterial?.setOpacity(0.15f * fade)
                }.onFailure {
                    android.util.Log.e("PhotoSplat", "bubble fade failed", it)
                }
                // 进度到 1 就收尾：endBurst 会把 visible 置 false，下一帧整组隐藏
                if (burstStart != null && burstPNow >= 1f) BubbleController.endBurst()

                // 加异常保护：循环里一旦抛异常，协程会被静默取消，球就「死」住了
                runCatching {
                    glassRoot?.components[TransformComponent::class.java]?.apply {
                        setPosition(Vector3(glassBase.x + dx, glassBase.y + dy, glassBase.z))
                        setQuaternion(quat)
                    }
                }.onFailure {
                    android.util.Log.e("PhotoSplat", "bubble anim failed", it)
                }
                // 图片面片：位置固定为球局部 (0,0,OFFSET)（创建时设好，运行期永不再改），
                // 每帧只更新"局部朝向"让它正对眼睛。
                // 位置跟着父节点走 → 不会和球壳反向跑；朝向单独算 → 侧看时不会变成斜椭圆。
                val eyeNow = runCatching { hmd.latestData.hmdPose.position }.getOrNull()
                var imgWorldQuat: Quat? = null
                if (eyeNow != null && eyeNow != Vector3.ZERO) {
                    val want = lookAtQuat(glassBase, eyeNow)
                    if (want != null) {
                        val qImg = quat.conjugate().normalize() * want
                        runCatching {
                            imageEntity?.components[TransformComponent::class.java]?.apply {
                                setQuaternion(qImg)
                            }
                        }.onFailure {
                            android.util.Log.e("PhotoSplat", "bubble image orient failed", it)
                        }
                        imgWorldQuat = quat.normalize() * qImg
                    }
                }

                // 诊断：图片朝向 + 圆盘相对球心偏了多少，每秒打一次
                if (frame % 60 == 0 && eyeNow != null && imgWorldQuat != null) {
                    val n = imgWorldQuat.rotateVector(Vector3(0f, 0f, 1f))
                    val tx = eyeNow.x - glassBase.x
                    val ty = eyeNow.y - glassBase.y
                    val tz = eyeNow.z - glassBase.z
                    val len = kotlin.math.sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-4f)
                    val dot = (n.x * tx + n.y * ty + n.z * tz) / len
                    val p = imageEntity?.components[TransformComponent::class.java]?.position
                    val off = if (p != null) {
                        "%.3f,%.3f,%.3f".format(
                            p.x - glassBase.x, p.y - glassBase.y, p.z - glassBase.z,
                        )
                    } else {
                        "?"
                    }
                    android.util.Log.i(
                        "PhotoSplat",
                        "bubble image dot=%.3f yaw=%.1f dist=%.2f discWorldOffset=$off".format(dot, yaw, len),
                    )
                }
                runCatching {
                    panelEntity?.components[TransformComponent::class.java]?.apply {
                        setPosition(Vector3(glassBase.x + dx, glassBase.y + dy, glassBase.z))
                        setQuaternion(quat)
                    }
                }.onFailure {
                    android.util.Log.e("PhotoSplat", "bubble panel anim failed", it)
                }
                barEntity?.components[TransformComponent::class.java]?.apply {
                    val barPos = Vector3(barBase.x + dx, barBase.y + dy, barBase.z)
                    setPosition(barPos)
                    // 胶囊栏也做 LookAt：面板正面对着眼睛，否则从上方俯视时像贴在斜面上
                    val barLook = if (eyeNow != null && eyeNow != Vector3.ZERO) {
                        lookAtQuat(barPos, eyeNow)
                    } else {
                        null
                    }
                    val barQ = barLook ?: quat
                    setQuaternion(
                        if (BAR_FACE_EXTRA_YAW == 0f) barQ
                        else barQ * EulerAngles(0f, BAR_FACE_EXTRA_YAW, 0f).toQuat(),
                    )
                }
                // 每 10 帧（约 0.16 秒）打一次采样，确认每一帧都在改 Transform
                frame++
                if (frame % 30 == 0) {
                    android.util.Log.i(
                        "BubbleAnim",
                        "y=${"%.4f".format(glassBase.y + dy)} yaw=${"%.2f".format(yaw)}",
                    )
                }
            }
            fpsFrames++
            val fpsNow = System.currentTimeMillis()
            if (fpsNow - fpsAt >= 2000) {
                android.util.Log.i(
                    "PhotoSplat",
                    "bubble fps=%.1f".format(fpsFrames * 1000f / (fpsNow - fpsAt)),
                )
                fpsAt = fpsNow
                fpsFrames = 0
            }
            delay(16)
        }
    }
}

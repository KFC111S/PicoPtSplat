package com.jiarui.photosplat.stage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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
import kotlin.math.sqrt

/** 拾取气泡的球壳半径（米），与浏览器气泡视觉比例一致。 */
internal const val PICKUP_BUBBLE_SHELL_RADIUS = 0.15f

/** 拾取气泡内芯照片圆盘的半径（米），略小于球壳，留一圈玻璃边。 */
internal const val PICKUP_BUBBLE_PHOTO_RADIUS = 0.14f

/** 内芯照片不透明度。 */
private const val PHOTO_OPACITY = 0.85f

/** 球壳不透明度。 */
private const val SHELL_OPACITY = 0.22f

/** 拾取气泡的命中半尺寸 = 视觉球壳半径 * 0.97（命中体积不超过视觉气泡）。 */
private const val HIT_SCALE = 0.97f

/**
 * 进入模型前预览用的独立气泡视觉：半透明球壳 + 内芯照片圆盘。
 *
 * 实体、材质完全独立创建，不复用 Main.kt 的 AmbientBubbleStage / BubbleController。
 * 所有几何字段都与渲染使用的中心/旋转同源，供 PickupController 做拾取命中。
 */
internal class PickupBubbleVisual(
    /** 内芯照片实体（对应 PickupAssets.card）。 */
    val photo: Entity,
    /** 半透明球壳实体（对应 PickupAssets.cardBack）。 */
    val shell: Entity,
    val center: Vector3,
    val halfW: Float,
    val halfH: Float,
    val hitHalfDepth: Float,
    val right: Vector3,
    val up: Vector3,
    val normal: Vector3,
    private val shellMaterial: PhysicallyBasedMaterial,
    private val photoMaterial: UnlitMaterial,
) {
    private val entities: List<Entity> = listOf(shell, photo)

    fun show() {
        entities.forEach { it.enabled = true }
    }

    fun hide() {
        entities.forEach { it.enabled = false }
    }

    fun dispose() {
        entities.forEach { runCatching { it.destroy() } }
    }

    /** 捏合炸开：整体放大 + 材质淡出（与浏览器气泡的 burst 一致）。 */
    fun setBurst(scale: Float, fade: Float) {
        val s = Vector3(scale, scale, scale)
        entities.forEach { it.components[TransformComponent::class.java]?.setScaleVector(s) }
        shellMaterial.setOpacity(SHELL_OPACITY * fade)
        photoMaterial.setOpacity(PHOTO_OPACITY * fade)
    }

    /** 取消拾取时恢复纯视觉状态（缩放/透明度还原）。 */
    fun resetBurst() {
        entities.forEach { it.components[TransformComponent::class.java]?.setScaleVector(Vector3(1f, 1f, 1f)) }
        shellMaterial.setOpacity(SHELL_OPACITY)
        photoMaterial.setOpacity(PHOTO_OPACITY)
    }

    companion object {
        /**
         * 按缩略图、气泡中心与水平朝向创建气泡。朝向与老卡片保持一致：局部 +Z 为正面法线。
         */
        fun create(thumb: Bitmap, center: Vector3, yaw: Float): PickupBubbleVisual {
            val q: Quat = EulerAngles(0f, yaw, 0f).toQuat()
            val right = q.rotateVector(Vector3(1f, 0f, 0f))
            val up = q.rotateVector(Vector3(0f, 1f, 0f))
            val normal = q.rotateVector(Vector3(0f, 0f, 1f))

            // 半透明球壳：真实高光/环境反射，不写深度避免挡住内芯照片
            val shellMaterial = PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT).apply {
                setOpacity(SHELL_OPACITY)
                setRoughness(0.05f)
                setMetallic(0f)
                setDepthWrite(false)
            }
            val shellMesh = MeshResource.createWithMeshModel(
                buildBubbleMesh(PICKUP_BUBBLE_SHELL_RADIUS, 0f, rings = 48, segments = 96),
                null,
                "pickup_bubble_shell",
            )
            val shell = Entity()
            shell.components[TransformComponent::class.java] = TransformComponent().apply {
                setPosition(center)
                setQuaternion(q)
            }
            shell.components[ModelComponent::class.java] = ModelComponent(shellMesh, shellMaterial)

            // 内芯照片：铺在球壳内壁的球面帽（鼓包朝 +Z），圆形几何裁剪无黑边
            val photoMaterial = UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                setBaseColor(Color4(1f, 1f, 1f, 1f))
                setOpacity(PHOTO_OPACITY)
                setDepthWrite(false)
                setBaseColorTexture(TextureResource.create(prepareBubbleTexture(thumb)))
            }
            val photoMesh = MeshResource.createWithMeshModel(
                buildFlatDisc(
                    radius = PICKUP_BUBBLE_PHOTO_RADIUS,
                    segments = 128,
                    rings = 40,
                    time = 0f,
                    wobbleScale = 0f,
                    edgeStretch = 1f,
                    bulge = 0f,
                    capRadius = PICKUP_BUBBLE_PHOTO_RADIUS,
                ),
                null,
                "pickup_bubble_photo",
            )
            val photo = Entity()
            photo.components[TransformComponent::class.java] = TransformComponent().apply {
                setPosition(center)
                setQuaternion(q)
            }
            photo.components[ModelComponent::class.java] = ModelComponent(photoMesh, photoMaterial)

            val hitHalf = PICKUP_BUBBLE_SHELL_RADIUS * HIT_SCALE
            return PickupBubbleVisual(
                photo = photo,
                shell = shell,
                center = center,
                halfW = hitHalf,
                halfH = hitHalf,
                hitHalfDepth = hitHalf,
                right = right,
                up = up,
                normal = normal,
                shellMaterial = shellMaterial,
                photoMaterial = photoMaterial,
            )
        }
    }
}

/**
 * 内芯照片贴图预处理：与浏览器气泡一致的 2D 鱼眼扭曲 + 圆形羽化，
 * 让画面中心保持原样、越靠边越被球面拉伸，并柔和融进球壳。
 */
private fun prepareBubbleTexture(src: Bitmap): Bitmap {
    val size = 512
    val scaled = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    Canvas(scaled).drawBitmap(
        src,
        Rect(0, 0, src.width, src.height),
        Rect(0, 0, size, size),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )
    val warped = fisheyeWarp(scaled)
    val featherR = size * 0.5f
    val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            size / 2f, size / 2f, featherR,
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFFFFFFF.toInt(),
                0xDCFFFFFF.toInt(),
                0x8CFFFFFF.toInt(),
                0x32FFFFFF,
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.60f, 0.75f, 0.88f, 0.96f, 1f),
            Shader.TileMode.CLAMP,
        )
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    Canvas(warped).drawCircle(size / 2f, size / 2f, featherR, featherPaint)
    return warped
}

/** 2D 鱼眼反向映射：r_src = r + r² - r³，纵向再乘 vBoost 加强上下拉伸。 */
private fun fisheyeWarp(src: Bitmap): Bitmap {
    val w = src.width
    val h = src.height
    val cx = (w - 1) * 0.5f
    val cy = (h - 1) * 0.5f
    val rad = minOf(cx, cy).coerceAtLeast(1f)
    val srcPx = IntArray(w * h)
    src.getPixels(srcPx, 0, w, 0, 0, w, h)
    val outPx = IntArray(w * h)
    val centerPx = srcPx[cy.toInt().coerceIn(0, h - 1) * w + cx.toInt().coerceIn(0, w - 1)]
    for (y in 0 until h) {
        val ny = (y - cy) / rad
        val ny2 = ny * ny
        val row = y * w
        for (x in 0 until w) {
            val nx = (x - cx) / rad
            val r = sqrt(nx * nx + ny2)
            if (r > 1f) {
                outPx[row + x] = 0
                continue
            }
            if (r < 1e-5f) {
                outPx[row + x] = centerPx
                continue
            }
            val rs = r + r * r - r * r * r
            val vBoost = 1f - 0.35f * r * r
            val fx = cx + (nx / r) * rs * rad
            val fy = cy + (ny / r) * rs * vBoost * rad
            outPx[row + x] = bilinearSample(srcPx, w, h, fx, fy)
        }
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(outPx, 0, w, 0, 0, w, h)
    return out
}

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

/** 内芯球面帽在局部坐标 (x, y) 处的前表面 z 值，供粒子起点贴合照片表面。 */
internal fun pickupPhotoSurfaceZ(x: Float, y: Float): Float {
    val r2 = PICKUP_BUBBLE_PHOTO_RADIUS * PICKUP_BUBBLE_PHOTO_RADIUS - (x * x + y * y)
    return sqrt(r2.coerceAtLeast(0f))
}

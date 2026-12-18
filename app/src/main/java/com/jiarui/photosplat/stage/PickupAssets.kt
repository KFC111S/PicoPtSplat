package com.jiarui.photosplat.stage

import android.graphics.Bitmap
import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.MeshInstancesResource
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

private const val TAG = "PhotoSplat"

/** 照片上的一颗粒子：初始位置在照片平面，飞到掌心附近。 */
internal class PhotoDot(
    val bucket: Int,
    val id: String,
    val start: Vector3,
    val scatter: Vector3,
    val delay: Float,
    var resIndex: Int = -1,
)

/** 拾取用的照片气泡 + 粒子资源。实体由调用方 addEntity，销毁也由调用方负责。 */
internal class PickupAssets(
    val card: Entity,
    val cardBack: Entity,
    val particles: List<Entity>,
    val resources: List<MeshInstancesResource>,
    val dots: List<PhotoDot>,
    val cardCenter: Vector3,
    val cardHalfW: Float,
    val cardHalfH: Float,
    val cardRight: Vector3,
    val cardUp: Vector3,
    val cardNormal: Vector3,
    val bubble: PickupBubbleVisual? = null,
)

/**
 * 按照片缩略图生成拾取气泡（半透明球壳 + 内芯照片圆盘）和 ~400 个取色像素点。
 * 气泡视觉由 [PickupBubbleVisual] 独立创建；card 为内芯照片实体，cardBack 为球壳实体。
 */
internal fun createPickupAssets(
    thumb: Bitmap,
    cardPos: Vector3,
    yaw: Float,
): PickupAssets {
    val aspect = thumb.width.toFloat() / maxOf(1, thumb.height)
    val bubble = PickupBubbleVisual.create(thumb, cardPos, yaw)
    val card = bubble.photo
    val cardBack = bubble.shell
    val right = bubble.right
    val up = bubble.up
    val normal = bubble.normal

    // 照片按网格采样成像素点，按 8 个颜色桶实例化渲染；只取内芯照片圆盘范围内
    val radius = PICKUP_BUBBLE_PHOTO_RADIUS
    val discRadius = radius * 0.94f
    val rows = sqrt(240f / aspect).roundToInt().coerceIn(10, 26)
    val cols = (rows * aspect).roundToInt().coerceIn(10, 36)
    val sums = FloatArray(8 * 3)
    val counts = IntArray(8)
    val dots = ArrayList<PhotoDot>(rows * cols)
    for (row in 0 until rows) {
        for (col in 0 until cols) {
            val u = (col + 0.5f) / cols
            val v = (row + 0.5f) / rows
            val lx = (u - 0.5f) * 2f * radius
            val ly = (0.5f - v) * 2f * radius
            if (lx * lx + ly * ly > discRadius * discRadius) continue
            val px = (u * (thumb.width - 1)).toInt()
            val py = (v * (thumb.height - 1)).toInt()
            val c = thumb.getPixel(px, py)
            val rf = android.graphics.Color.red(c) / 255f
            val gf = android.graphics.Color.green(c) / 255f
            val bf = android.graphics.Color.blue(c) / 255f
            // 2x2x2 = 8 个颜色桶，draw call 更少
            val bucket = (rf * 1.999f).toInt() * 4 +
                (gf * 1.999f).toInt() * 2 +
                (bf * 1.999f).toInt()
            sums[bucket * 3] += rf
            sums[bucket * 3 + 1] += gf
            sums[bucket * 3 + 2] += bf
            counts[bucket]++
            // 粒子起点贴在球面帽前表面上（与内芯照片网格同形）
            val lz = pickupPhotoSurfaceZ(lx, ly)
            val start = Vector3(
                cardPos.x + right.x * lx + up.x * ly + normal.x * lz,
                cardPos.y + right.y * lx + up.y * ly + normal.y * lz,
                cardPos.z + right.z * lx + up.z * ly + normal.z * lz,
            )
            dots += PhotoDot(
                bucket = bucket,
                id = "p${dots.size}",
                start = start,
                scatter = Vector3(
                    Random.nextFloat() * 0.05f - 0.025f,
                    Random.nextFloat() * 0.05f - 0.025f,
                    Random.nextFloat() * 0.05f - 0.025f,
                ),
                delay = Random.nextFloat() * 0.35f,
            )
        }
    }

    // 小方块当像素点：2.4mm，三角形数远少于球体
    val dotMesh = MeshResource.createBox(Vector3(0.0024f))
    val resources = ArrayList<MeshInstancesResource>()
    val particles = ArrayList<Entity>()
    for (b in 0 until 8) {
        if (counts[b] == 0) continue
        val resIndex = resources.size
        val members = dots.filter { it.bucket == b }
        members.forEach { it.resIndex = resIndex }
        val list = members.map {
            MeshInstancesResource.Instance(
                it.id,
                com.pico.spatial.core.math.Transform(it.start, EulerAngles(0f, 0f, 0f), Vector3(1f, 1f, 1f)),
            )
        }
        val res = MeshInstancesResource.create("dots$b", list)
        val n = counts[b].toFloat()
        val mat = UnlitMaterial.create().apply {
            setBaseColor(
                Color4(
                    0.25f + 0.75f * sums[b * 3] / n,
                    0.25f + 0.75f * sums[b * 3 + 1] / n,
                    0.25f + 0.75f * sums[b * 3 + 2] / n,
                    1f,
                )
            )
        }
        val e = ModelEntity(dotMesh, mat)
        e.components[ModelComponent::class.java]!!.meshInstances = res
        e.enabled = false
        particles += e
        resources += res
    }

    Log.i(TAG, "pickup bubble ready ${thumb.width}x${thumb.height} dots=${dots.size}")
    return PickupAssets(
        card = card,
        cardBack = cardBack,
        particles = particles,
        resources = resources,
        dots = dots,
        cardCenter = bubble.center,
        cardHalfW = bubble.halfW,
        cardHalfH = bubble.halfH,
        cardRight = right,
        cardUp = up,
        cardNormal = normal,
        bubble = bubble,
    )
}

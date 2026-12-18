package com.jiarui.photosplat.stage

import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// 复用球壳的蠕动波形，保证图片和外壳同步变形

/**
 * 纯平圆盘网格（z 恒为 0），用来承载内芯图片。
 *
 * 为什么不用 createPlane + 圆形 alpha 遮罩：
 * 带 alpha 就需要透明混合，圆外又是 (0,0,0,0) 的预乘黑，边缘必出黑圈。
 * 直接做成圆形几何 + 不透明材质，既没有黑边，也不需要任何像素处理。
 *
 * UV 按「包围正方形」映射：u = 0.5 + x/(2r)，v = 0.5 + y/(2r)，
 * 所以方形截图裁成圆形，画面不拉伸、不扭曲。
 */
/**
 * 圆形鱼眼（Fisheye）碗形透镜。
 *
 * 几何（浅碗，中心最远、边缘贴玻璃）：
 *   ρ = R·s,  z = -depth·(1 - s²),  s ∈ [0, 1]
 *   x = ρ·cosψ,  y = ρ·sinψ
 * s=0 时正中心 (0,0,-depth)：离用户最远；
 * s=1 时 ρ=R、z=0：边缘贴住玻璃轮廓。
 *
 * UV（径向鱼眼重映射，参考工业全景图的圆形鱼眼）：
 *   r_uv = sin(s · π/2)
 *   u = 0.5 + cosψ · 0.5 · r_uv
 *   v = 0.5 + sinψ · 0.5 · r_uv
 * 中心 s→0 时 r_uv≈s，画面基本不变形；
 * 越往外 dr_uv/ds = (π/2)cos(sπ/2) 越小，边缘贴图采样范围被极度压缩，
 * 同样的几何区域铺更多像素 → 四周被横向/纵向强烈拉伸、直线弯成弧线。
 *
 * 三角形双向绕序，法线朝用户（+Z），贴图是"碗内壁"。
 */
fun buildBowlLens(
    radius: Float,
    depth: Float,
    segments: Int = 128,
    rings: Int = 32,
): MeshModel {
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    for (j in 0..rings) {
        val s = j / rings.toFloat()
        val rho = radius * s
        // 中间凹陷：s=0 时 z=-depth（正中心最深、离用户最远），s=1 时 z=0（外圈贴玻璃）
        val z = -depth * (1f - s * s)
        // 鱼眼 UV 半径：中心斜率恰好为 1（正中心 1:1 不变形），边缘斜率趋于 0（四周极度拉伸）
        // r(s) = s + s² - s³，r'(0)=1，r'(1)=0
        val rUv = s + s * s - s * s * s
        // 纵向额外拉伸只加在中段：中心/边缘都不受影响，避免中间被拉
        val rUvV = rUv - 0.24f * sin(PI.toFloat() * s) * sin(PI.toFloat() * s)
        // 只采样纹理中心 60%（UV 0.2~0.8）：裁掉原图四周，中间画面放大填满圆球
        val uvZoom = 0.60f
        for (i in 0..segments) {
            val psi = 2f * PI.toFloat() * i / segments
            val cx = cos(psi)
            val sy = sin(psi)
            val x = rho * cx
            val y = rho * sy
            positions.add(Vector3(x, y, z))

            // 径向鱼眼 + 中心裁切：只取原图中心，画面填满圆球
            val u = 0.5f + cx * 0.5f * rUv * uvZoom
            val v = 0.5f + sy * 0.5f * rUvV * uvZoom
            uvs.add(Vector2(u.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))

            // 法线朝用户，碗内壁可见
            normals.add(Vector3(0f, 0f, 1f))
        }
    }

    val stride = segments + 1
    val indices = ArrayList<Int>(rings * segments * 6 * 2)
    for (j in 0 until rings) {
        for (i in 0 until segments) {
            val a = j * stride + i
            val b = a + 1
            val c = a + stride
            val d = c + 1
            indices.add(a); indices.add(b); indices.add(c)
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(d); indices.add(c)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    android.util.Log.i(
        "PhotoSplat",
        "fisheye bowl: verts=${positions.size} tris=${indices.size / 3} R=$radius depth=$depth",
    )

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

/**
 * 全景球（上下极点收缩版）：把矩形图按经纬度铺在**前半球内壁**上。
 *
 * 经纬度：
 *   x = R·cosβ·sinλ
 *   y = R·sinβ
 *   z = R·cosβ·cosλ        λ ∈ [-90°, +90°]，β ∈ [-90°, +90°]
 *
 * UV：
 *   u = 0.5 + λ/π                     横向铺满 ±90°
 *   v = 0.5 + 0.5·sinβ                纵向按 sin 分布 —— 赤道附近采样密集（画面被撑开），
 *                                     越靠近两极 dV/dβ → 0，整幅图的上/下边被挤成一个点，
 *                                     形成"被卷进球里"的横向挤压
 *
 * 几何本身是球面，配合上面的 v 分布，看起来就是 360° 全景被硬塞进小球：
 * 中间开阔、上下极收拢、左右贴到轮廓。
 *
 * 只生成前半球（面向观察者那半边），避免前后两层半透明面叠混；三角形双向绕序。
 */
fun buildPanoBall(
    radius: Float,
    segments: Int = 128,
    rings: Int = 64,
    /** >1 时极点挤压更狠（v = 0.5 + 0.5·sinβ 的 β 再做一次幂） */
    poleSqueeze: Float = 1.6f,
): MeshModel {
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    for (j in 0..rings) {
        val beta = (Math.PI / 2.0) * (j.toDouble() / rings * 2.0 - 1.0)
        val sinB = sin(beta.toFloat())
        val cosB = cos(beta.toFloat())
        // 把 sinβ 再抬幂，让赤道附近的贴图进一步撑开、两极更早收敛
        val shaped = (Math.signum(sinB) * Math.pow(
            kotlin.math.abs(sinB).toDouble(), poleSqueeze.toDouble(),
        )).toFloat()
        val v = 0.5f + 0.5f * shaped
        for (i in 0..segments) {
            val lambda = (Math.PI / 2.0) * (i.toDouble() / segments * 2.0 - 1.0)
            val sinL = sin(lambda.toFloat())
            val cosL = cos(lambda.toFloat())
            val dx = cosB * sinL
            val dy = sinB
            val dz = cosB * cosL
            positions.add(Vector3(dx * radius, dy * radius, dz * radius))
            normals.add(Vector3(-dx, -dy, -dz))
            uvs.add(Vector2(i / segments.toFloat(), v))
        }
    }

    val stride = segments + 1
    val indices = ArrayList<Int>(rings * segments * 6 * 2)
    for (j in 0 until rings) {
        for (i in 0 until segments) {
            val a = j * stride + i
            val b = a + 1
            val c = a + stride
            val d = c + 1
            indices.add(a); indices.add(b); indices.add(c)
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(d); indices.add(c)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    android.util.Log.i(
        "PhotoSplat",
        "pano ball: verts=${positions.size} tris=${indices.size / 3} R=$radius squeeze=$poleSqueeze",
    )

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

/**
 * 全景"展开"透镜：中间接近平、靠近轮廓急剧向后卷。
 *
 * 几何：半径 ρ 的环上 z = depth · (1 - s³)，s = ρ/radius。
 *   s=0 时 z=depth（正对视线），s=1 时 z=0（落在球体轮廓上）。
 *   s³ 让中心区域几乎是平的，越靠边斜率越陡 —— 视觉上就是"边缘被强行拽向后方"。
 *
 * UV：等距鱼眼 + 指数放大
 *   uvR = 0.5 · s^uvPower
 *   u = 0.5 + cosψ·uvR, v = 0.5 + sinψ·uvR
 *   uvPower > 1 时中心采样半径增长慢（中间清晰、被放大），
 *   边缘采样半径迅速逼近 0.5（四周内容被强烈压缩、拉长），
 *   正是全景图/鱼眼镜头那种"球展开"的畸变。
 */
fun buildSkyLens(
    radius: Float,
    depth: Float,
    uvPower: Float = 1.9f,
    segments: Int = 128,
    rings: Int = 28,
): MeshModel {
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    positions.add(Vector3(0f, 0f, depth))
    normals.add(Vector3(0f, 0f, -1f))
    uvs.add(Vector2(0.5f, 0.5f))

    for (j in 1..rings) {
        val s = j / rings.toFloat()
        val rho = radius * s
        val z = depth * (1f - s * s * s)
        val uvR = 0.5f * Math.pow(s.toDouble(), uvPower.toDouble()).toFloat()
        for (i in 0 until segments) {
            val psi = 2f * PI.toFloat() * i / segments
            val cp = cos(psi)
            val sp = sin(psi)
            positions.add(Vector3(rho * cp, rho * sp, z))
            normals.add(Vector3(0f, 0f, -1f))
            uvs.add(Vector2(0.5f + cp * uvR, 0.5f + sp * uvR))
        }
    }

    val indices = ArrayList<Int>(segments * rings * 6)
    for (i in 0 until segments) {
        val a = 1 + i
        val b = 1 + (i + 1) % segments
        indices.add(0); indices.add(a); indices.add(b)
    }
    for (j in 0 until rings - 1) {
        val ra = 1 + j * segments
        val rb = 1 + (j + 1) * segments
        for (i in 0 until segments) {
            val i2 = (i + 1) % segments
            val a = ra + i
            val b = ra + i2
            val c = rb + i
            val d = rb + i2
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    android.util.Log.i(
        "PhotoSplat",
        "sky lens: verts=${positions.size} tris=${indices.size / 3} R=$radius depth=$depth uvPower=$uvPower",
    )

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

/**
 * 天空球内壁：只生成**远侧半球**（z ≤ 0，即隔着玻璃看到的那面墙）。
 *
 * 参数化用经纬度（经度 λ 从正后方 -Z 量起，纬度 β 从赤道量起）：
 *   x = R·cosβ·sinλ
 *   y = R·sinβ
 *   z = -R·cosβ·cosλ
 * λ ∈ [-90°, +90°] 覆盖远侧半球，β ∈ [-90°, +90°] 覆盖顶部到底部。
 *
 * UV：
 *   u = 0.5 + λ/π   → 正后方（λ=0）是图片中心，左右边缘正好落在球的左右轮廓
 *   v = 0.5 + β/π   → 图片顶部在天顶
 *
 * 这样从球外看进去：画面中心在球心正后方，四边向球轮廓弯折压缩，
 * 既不会前后两层叠混，也不会左右镜像。
 */
fun buildSkyBackHalf(
    radius: Float,
    segments: Int = 96,
    rings: Int = 48,
    /** true = 朝向观察者的近侧半球（像 HDR 球预览那样直接看到画面）；false = 远侧内壁。 */
    nearHalf: Boolean = true,
): MeshModel {
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    for (j in 0..rings) {
        val beta = (Math.PI / 2.0) * (j.toDouble() / rings * 2.0 - 1.0)
        val sinB = sin(beta.toFloat())
        val cosB = cos(beta.toFloat())
        val v = 0.5f + j / rings.toFloat() - 0.5f
        for (i in 0..segments) {
            val lambda = (Math.PI / 2.0) * (i.toDouble() / segments * 2.0 - 1.0)
            val sinL = sin(lambda.toFloat())
            val cosL = cos(lambda.toFloat())
            val dx = cosB * sinL
            val dy = sinB
            val dz = (if (nearHalf) 1f else -1f) * cosB * cosL
            positions.add(Vector3(dx * radius, dy * radius, dz * radius))
            // 法线朝球心
            normals.add(Vector3(-dx, -dy, -dz))
            uvs.add(Vector2(i / segments.toFloat(), v))
        }
    }

    val stride = segments + 1
    val indices = ArrayList<Int>(rings * segments * 6 * 2)
    for (j in 0 until rings) {
        for (i in 0 until segments) {
            val a = j * stride + i
            val b = a + 1
            val c = a + stride
            val d = c + 1
            // 双向绕序：无论引擎怎么背面剔除，内壁都能看见
            indices.add(a); indices.add(b); indices.add(c)
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(d); indices.add(c)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    android.util.Log.i(
        "PhotoSplat",
        "sky half: near=$nearHalf verts=${positions.size} tris=${indices.size / 3} radius=$radius",
    )

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

/**
 * 全景天空球（equirectangular / 360x180）：整张 2:1 图片贴在内球面上，
 * 效果等同于把 HDR 环境图塞进玻璃球——水平 360°、垂直 180° 全包。
 *
 * UV：u = 0.5 + φ/2π（φ=0 时正对视线，图片中心在前方）
 *     v = 1 - θ/π（图片顶部在天顶）
 *
 * 三角形按**两种绕序各生成一遍**：这个引擎的半透明材质是否背面剔除不确定，
 * 双向都提交可保证从球外看进去时内壁一定可见（多余的那一半被剔除，代价可忽略）。
 */
fun buildEquirectSkySphere(
    radius: Float,
    segments: Int = 96,
    rings: Int = 48,
): MeshModel {
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    for (j in 0..rings) {
        val theta = PI.toFloat() * j / rings
        val sinT = sin(theta)
        val cosT = cos(theta)
        val v = 1f - j / rings.toFloat()
        for (i in 0..segments) {
            val phi = 2f * PI.toFloat() * i / segments
            val dx = sinT * sin(phi)
            val dy = cosT
            val dz = sinT * cos(phi)
            positions.add(Vector3(dx * radius, dy * radius, dz * radius))
            normals.add(Vector3(-dx, -dy, -dz))
            uvs.add(Vector2(0.5f + i / segments.toFloat(), v))
        }
    }

    val stride = segments + 1
    val indices = ArrayList<Int>(rings * segments * 6 * 2)
    for (j in 0 until rings) {
        for (i in 0 until segments) {
            val a = j * stride + i
            val b = a + 1
            val c = a + stride
            val d = c + 1
            // 双向绕序：保证无论引擎怎么剔除，内壁都能看见
            indices.add(a); indices.add(b); indices.add(c)
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(d); indices.add(c)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

/**
 * 鱼眼天空球网格：图片像全景图一样贴在一个大视场角的球冠内壁上。
 *
 * 参数化（方位角 ψ + 极角 θ），顶点落在半径 [radius] 的球面上：
 *   x = R·sinθ·cosψ, y = R·sinθ·sinψ, z = R·cosθ
 * θ 从 0（正对视线）线性涨到 [halfAngleDeg]，配合等距鱼眼 UV：
 *   uvR = 0.5 · θ/θmax
 * 画面中心不变形，越靠边采样半径涨得越快，边缘顺着球面极度向后弯折拉伸。
 *
 * 法线朝球心（-dir），贴图是内表面。
 */
fun buildFisheyeDome(
    radius: Float,
    halfAngleDeg: Float = 85f,
    segments: Int = 96,
    rings: Int = 20,
): MeshModel {
    val half = Math.toRadians(halfAngleDeg.toDouble()).toFloat()
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    // 中心顶点（θ=0，正对视线）
    positions.add(Vector3(0f, 0f, radius))
    normals.add(Vector3(0f, 0f, -1f))
    uvs.add(Vector2(0.5f, 0.5f))

    for (j in 1..rings) {
        val s = j / rings.toFloat()
        val theta = half * s
        val sinT = sin(theta)
        val cosT = cos(theta)
        val uvR = 0.5f * s
        for (i in 0 until segments) {
            val psi = 2f * PI.toFloat() * i / segments
            val cp = cos(psi)
            val sp = sin(psi)
            val dx = sinT * cp
            val dy = sinT * sp
            val dz = cosT
            positions.add(Vector3(dx * radius, dy * radius, dz * radius))
            normals.add(Vector3(-dx, -dy, -dz))
            uvs.add(Vector2(0.5f + cp * uvR, 0.5f + sp * uvR))
        }
    }

    val indices = ArrayList<Int>(segments * rings * 6)
    for (i in 0 until segments) {
        val a = 1 + i
        val b = 1 + (i + 1) % segments
        indices.add(0); indices.add(a); indices.add(b)
    }
    for (j in 0 until rings - 1) {
        val ra = 1 + j * segments
        val rb = 1 + (j + 1) * segments
        for (i in 0 until segments) {
            val i2 = (i + 1) % segments
            val a = ra + i
            val b = ra + i2
            val c = rb + i
            val d = rb + i2
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}

fun buildFlatDisc(
    radius: Float,
    segments: Int = 48,
    rings: Int = 8,
    time: Float = 0f,
    wobbleScale: Float = 0.9f,
    /**
     * 球面放大（水中折射感）：UV 半径 = 0.5 * s^edgeStretch。
     * 指数 > 1 时，靠近中心的一段几何只采样很小的贴图范围 → 中心被放大；
     * 到边缘采样半径迅速逼近 0.5 → 边缘内容被压缩变小（像透过玻璃球看）。
     * 1.0 = 不变形，1.3~1.5 比较自然。实测 0.7 会变成"凹透镜"，画面朝中心收缩成漏斗。
     */
    edgeStretch: Float = 1.35f,
    /**
     * 外凸量（米）：z = bulge * (1 - s²)，中心最靠前、边缘退回 0。
     * 平盘贴在球心看起来是"陷进去的圆窗"，加一点外凸才像玻璃球里的透镜。
     */
    bulge: Float = 0f,
    /**
     * 非 0 时改为球面帽：顶点落在以球心为圆心、半径 capRadius 的球面上。
     * 图片就直接贴着球内壁弯曲，边缘明显向后退，不再是"平面相框"。
     */
    capRadius: Float = 0f,
): MeshModel {
    val positions = ArrayList<Vector3>()
    val normals = ArrayList<Vector3>()
    val uvs = ArrayList<Vector2>()

    // 球面帽时中心要抬到 capRadius（半球顶点），否则中心会塌回 z=0
    positions.add(Vector3(0f, 0f, if (capRadius > 0f) capRadius else 0f))
    normals.add(Vector3(0f, 0f, 1f))
    uvs.add(Vector2(0.5f, 0.5f))

    for (i in 1..rings) {
        val rr = radius * i / rings
        for (j in 0 until segments) {
            val a = 2f * PI.toFloat() * j / segments
            val ca = cos(a)
            val sa = sin(a)
            // 让圆盘边缘跟着球壳一起蠕动：半径按方向做同样的波形扰动，
            // 视觉上就是图片被玻璃「拉着」变形，而不是一张硬圆片
            val factor = 1f + (wobble(Vector3(ca, sa, 0f), time) - 1f) * wobbleScale
            val x = rr * ca * factor
            val y = rr * sa * factor
            val s = i.toFloat() / rings
            val z = if (capRadius > 0f) {
                // 球面帽：z = sqrt(R² - ρ²)，ρ 是顶点到轴的半径
                val rho2 = (x * x + y * y).coerceAtMost(capRadius * capRadius * 0.999f)
                sqrt(capRadius * capRadius - rho2)
            } else {
                // 平盘的外凸模式：中心(z=bulge) 最靠前，边缘(z=0)
                bulge * (1f - s * s)
            }
            positions.add(Vector3(x, y, z))
            if (capRadius > 0f) {
                // 球面帽用径向法线，PBR 高光才会顺着鼓包弯
                val len = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-4f)
                normals.add(Vector3(x / len, y / len, z / len))
            } else {
                normals.add(Vector3(0f, 0f, 1f))
            }
            // 放大映射：几何半径 s∈[0,1] → 贴图半径 s^edgeStretch * 0.5
            val uvR = 0.5f * Math.pow(s.toDouble(), edgeStretch.toDouble()).toFloat()
            uvs.add(Vector2(0.5f + ca * uvR, 0.5f + sa * uvR))
        }
    }

    val indices = ArrayList<Int>(segments * rings * 6)
    for (j in 0 until segments) {
        val a = 1 + j
        val b = 1 + (j + 1) % segments
        indices.add(0); indices.add(a); indices.add(b)
    }
    for (i in 0 until rings - 1) {
        val ra = 1 + i * segments
        val rb = 1 + (i + 1) * segments
        for (j in 0 until segments) {
            val jn = (j + 1) % segments
            val a = ra + j
            val b = ra + jn
            val c = rb + j
            val d = rb + jn
            indices.add(a); indices.add(c); indices.add(b)
            indices.add(b); indices.add(c); indices.add(d)
        }
    }

    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    )
}
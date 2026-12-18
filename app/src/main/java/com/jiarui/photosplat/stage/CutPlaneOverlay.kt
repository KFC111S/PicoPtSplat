package com.jiarui.photosplat.stage

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.jiarui.photosplat.platform.isEmulatorDevice
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import kotlin.math.abs
import kotlin.math.acos

private const val TAG = "PhotoSplat"

/**
 * 切割可视化：光球 + 发光线，全部用**同一套**已验证能显示的配方
 * （ModelEntity + 1m 立方 mesh + Unlit ADD 材质，只改 scale/quat/position）。
 *
 * - 切割线：两端 2cm 光球 + 中间一条 8mm 亮线
 * - 包围盒：8 个顶点 + 12 条 5cm 粗的发光棱，同样用画线的配方拼出来
 */
internal class CutPlaneOverlay {
    private var content: SpatialViewContent? = null
    private var markA: Entity? = null
    private var markAPosition: Vector3? = null
    private var lineShownLogged = false
    private var markB: Entity? = null
    private var edge: Entity? = null

    private val boxMesh by lazy { MeshResource.createBox(Vector3(1f, 1f, 1f)) }

    /** 起点：绿色，和终点的青色区分开，避免"到底在动哪个点"看不出来。 */
    private val markMaterial by lazy {
        UnlitMaterial.create().apply {
            setBaseColor(Color4(0.3f, 1f, 0.45f, 1f))
            setCullingMode(MaterialCullingMode.NONE)
            setBlendingMode(BlendingMode.ADD)
            setDepthWrite(false)
        }
    }

    /** 终点：青色。 */
    private val markMaterial2 by lazy {
        UnlitMaterial.create().apply {
            setBaseColor(Color4(0.25f, 0.95f, 1f, 1f))
            setCullingMode(MaterialCullingMode.NONE)
            setBlendingMode(BlendingMode.ADD)
            setDepthWrite(false)
        }
    }

    private val edgeMaterial by lazy {
        UnlitMaterial.create().apply {
            setBaseColor(Color4(0.25f, 0.95f, 1f, 1f))
            setCullingMode(MaterialCullingMode.NONE)
            setBlendingMode(BlendingMode.ADD)
            setDepthWrite(false)
        }
    }

    fun prepare(host: SpatialViewContent) {
        ensure(host)
        Log.i(TAG, "overlay prepared")
    }

    /** 起点 / 起点候选：只放起点光球。 */
    fun markPoint(host: SpatialViewContent, point: Vector3?) {
        ensure(host)
        markAPosition = point
        markA?.let { e ->
            e.enabled = point != null
            if (point != null) e.transform().apply {
                setPosition(point)
                setScaleVector(Vector3(MARK_SIZE, MARK_SIZE, MARK_SIZE))
            }
        }
        markB?.enabled = false
        edge?.enabled = false
        if (point != null) {
            Log.i(TAG, "cut overlay markPoint p=(${fmt(point)})")
        }
    }

    /** 终点的实时候选点：第二个光球 + 起点到候选点的实时连线，不动已记录的起点。 */
    fun markPoint2(host: SpatialViewContent, point: Vector3?) {
        ensure(host)
        markB?.let { e ->
            e.enabled = point != null
            if (point != null) e.transform().apply {
                setPosition(point)
                setScaleVector(Vector3(MARK_SIZE, MARK_SIZE, MARK_SIZE))
            }
        }
        val a = markAPosition
        val b = point
        // 起点光球保持可见（防止其它路径调用 hideLine 后只剩终点/连线）
        if (a != null) markA?.enabled = true
        val len = if (a != null && b != null) distance(a, b) else 0f
        edge?.let { e ->
            if (a == null || b == null || len < 0.04f) {
                e.enabled = false
            } else {
                e.enabled = true
                e.transform().apply {
                    setPosition((a + b) * 0.5f)
                    setQuaternion(quatFromTo(RIGHT, (b - a).normalize()))
                    setScaleVector(Vector3(len, LINE_THICKNESS, LINE_THICKNESS))
                }
                if (!lineShownLogged) {
                    lineShownLogged = true
                    Log.i(TAG, "cut overlay line on len=${fmtLen(len)}")
                }
            }
        }
    }

    /** 第二次捏合：两个光球 + 一条发光直线。 */
    fun showPlane(host: SpatialViewContent, plane: CutPlane) {
        ensure(host)
        markA?.let { e ->
            e.enabled = true
            e.transform().apply {
                setPosition(plane.start)
                setScaleVector(Vector3(MARK_SIZE, MARK_SIZE, MARK_SIZE))
            }
        }
        markB?.let { e ->
            e.enabled = true
            e.transform().apply {
                setPosition(plane.end)
                setScaleVector(Vector3(MARK_SIZE, MARK_SIZE, MARK_SIZE))
            }
        }
        val len = distance(plane.start, plane.end).coerceAtLeast(0.05f)
        edge?.let { e ->
            e.enabled = true
            e.transform().apply {
                setPosition((plane.start + plane.end) * 0.5f)
                setQuaternion(quatFromTo(RIGHT, plane.dir))
                setScaleVector(Vector3(len, LINE_THICKNESS, LINE_THICKNESS))
            }
        }
    }

    fun hideLine() {
        markA?.enabled = false
        markB?.enabled = false
        edge?.enabled = false
        lineShownLogged = false
    }

    private fun fmtLen(v: Float): String = "%.3f".format(v)

    private fun fmt(v: Vector3): String =
        "%.3f,%.3f,%.3f".format(v.x, v.y, v.z)

    fun hide() {
        hideLine()
    }

    fun destroy() {
        runCatching { markA?.destroy() }
        runCatching { markB?.destroy() }
        runCatching { edge?.destroy() }
        markA = null
        markB = null
        edge = null
        content = null
    }

    private fun ensure(host: SpatialViewContent) {
        content = host
        if (markA == null) {
            markA = ModelEntity(boxMesh, markMaterial).also {
                host.addEntity(it)
                it.enabled = false
            }
        }
        if (markB == null) {
            markB = ModelEntity(boxMesh, markMaterial2).also {
                host.addEntity(it)
                it.enabled = false
            }
        }
        if (edge == null) {
            edge = ModelEntity(boxMesh, edgeMaterial).also {
                host.addEntity(it)
                it.enabled = false
            }
        }
    }

    private fun Entity.transform(): TransformComponent =
        components[TransformComponent::class.java] ?: TransformComponent().also {
            components[TransformComponent::class.java] = it
        }

    private companion object {
        const val LINE_THICKNESS = 0.008f
        const val MARK_SIZE = 0.020f

        val RIGHT = Vector3(1f, 0f, 0f)
    }
}

/**
 * 从 [from] 转到 [to] 的最短旋转。
 *
 * SDK 没有提供 fromToRotation，这里用轴角构造：
 * 轴 = cross(from, to)，角 = acos(dot)。两个极端情况（同向/反向）单独处理。
 */
internal fun quatFromTo(from: Vector3, to: Vector3): Quat {
    val a = from.normalize()
    val b = to.normalize()
    val d = Vector3.dot(a, b).coerceIn(-1f, 1f)
    if (d > 0.9999f) return Quat.identity()
    if (d < -0.9999f) {
        val axis = if (abs(a.x) < 0.9f) Vector3.cross(a, Vector3(1f, 0f, 0f))
        else Vector3.cross(a, Vector3(0f, 1f, 0f))
        return Quat(axis.normalize(), (Math.PI).toFloat())
    }
    return Quat(Vector3.cross(a, b).normalize(), acos(d))
}

/**
 * 切面两侧在用户视角里的方位名。
 *
 * 因为切面包含视线方向，眼睛近似落在平面内，"靠近/远离我"退化了，
 * 能区分的是"线的上方/下方"或"左/右"。返回 (正方向一侧, 反方向一侧)。
 */
internal fun cutSideLabels(plane: CutPlane, gaze: Vector3): Pair<String, String> {
    val up = Vector3(0f, 1f, 0f)
    var right = Vector3.cross(gaze, up)
    if (right.length() < 0.2f) right = Vector3(1f, 0f, 0f)
    right = right.normalize()
    return if (abs(Vector3.dot(plane.normal, up)) >= abs(Vector3.dot(plane.normal, right))) {
        if (Vector3.dot(plane.normal, up) >= 0f) "保留上方" to "保留下方"
        else "保留下方" to "保留上方"
    } else {
        if (Vector3.dot(plane.normal, right) >= 0f) "保留右侧" to "保留左侧"
        else "保留左侧" to "保留右侧"
    }
}

/** 切割确认面板：保留哪一侧 + 撤销 + 取消。 */
@androidx.compose.runtime.Composable
internal fun CutConfirmPanel(
    status: String,
    busy: Boolean,
    keepLabel: String,
    otherLabel: String,
    alreadyCut: Boolean,
    selectedHand: String,
    onSelectHand: (String) -> Unit,
    onKeep: () -> Unit,
    onOther: () -> Unit,
    onUndoCut: () -> Unit,
    onRedraw: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .background(Color(0xE017171B), RoundedCornerShape(24.dp))
            .padding(horizontal = 26.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("确认切割", fontSize = 30.sp, color = Color.White)
        Text(status, fontSize = 20.sp, color = Color.White)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HandSelectButton(
                label = "左手切割",
                selected = selectedHand == "L",
                onClick = { if (!busy) onSelectHand("L") },
            )
            HandSelectButton(
                label = "右手切割",
                selected = selectedHand == "R",
                onClick = { if (!busy) onSelectHand("R") },
            )
        }
        if (isEmulatorDevice()) {
            Text(
                "模拟器：直接点下面两个按钮，自动从中间切线",
                fontSize = 16.sp,
                color = Color.White,
            )
        }
        if (alreadyCut) {
            Text(
                "⚠ 模型已经切过，再切可能没有效果",
                fontSize = 16.sp,
                color = Color.White,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { if (!busy) onKeep() }) { Text(keepLabel, fontSize = 20.sp, color = Color.White) }
            Button(onClick = { if (!busy) onOther() }) { Text(otherLabel, fontSize = 20.sp, color = Color.White) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (alreadyCut) {
                Button(onClick = { if (!busy) onUndoCut() }) { Text("撤销切割", fontSize = 20.sp, color = Color.White) }
            }
            Button(onClick = { if (!busy) onRedraw() }) { Text("重新画线", fontSize = 20.sp, color = Color.White) }
            Button(onClick = { if (!busy) onCancel() }) { Text("取消", fontSize = 20.sp, color = Color.White) }
        }
    }
}

/** 切割手选择按钮：选中时绿色高亮。 */
@androidx.compose.runtime.Composable
private fun HandSelectButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Color(0xFF2E9E5B) else Color(0x33FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            if (selected) "✓ $label" else label,
            fontSize = 20.sp,
            color = Color.White,
        )
    }
}

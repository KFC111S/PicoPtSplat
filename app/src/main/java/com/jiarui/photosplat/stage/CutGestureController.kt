package com.jiarui.photosplat.stage

import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandAim
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingData
import com.pico.spatial.tracking.hand.HandTrackingProvider
import kotlin.math.abs

private const val TAG = "PhotoSplat"

internal enum class CutPhase { WAIT_RELEASE, IDLE, DRAWING, PREVIEW }

/**
 * 两点定出来的切割平面，所有向量都在 **Stage 内容空间**（root 局部空间）。
 *
 * [normal] = cross(dir, gaze)：平面同时包含笔画方向和视线方向，
 * 从用户眼睛看过去切面正好退化成那条线，所以没有视差。
 * 平面是无限大的，[point] 的深度不影响切割结果。
 */
internal data class CutPlane(
    val point: Vector3,
    val normal: Vector3,
    val dir: Vector3,
    val start: Vector3,
    val end: Vector3,
)

/** 切割手势控制器向页面要的东西，以及回写的结果。 */
internal interface CutHost {
    val stageRoot: Entity?
    val modelNode: Entity?
    val eyeStage: Vector3
    val gazeStage: Vector3
    val modelBoundsCenter: Vector3
    val modelBoundsHalfExtent: Vector3
    val panelCenterStage: Vector3

    fun onCutMark(point: Vector3?)
    fun onCutMark2(point: Vector3?)
    fun onCutPlane(plane: CutPlane?)
    fun onCutStatus(text: String)
}

/**
 * 切割画线手势：捏合 → 按住拖动 → 松手落点（只允许一只手画，左右手不互抢）。
 *
 * - 起笔：任一只手 gap < 1.5cm（比较严格，防误触）+ 手在模型附近（射线命中或到包围盒 < 0.5m），
 *   立刻锁 P0，并锁定这只手；
 * - 拖动：只用锁定手的射线更新 P1（射线打空时退化为视线平面交点继续跟手）；另一只手忽略；
 * - 松手：锁定手 gap 连续 5 帧 > 3.5cm 才确认；锁定手短暂丢失时保持上一点、不推进松手计时；
 * - 线长 ≥ 10cm 生成 [CutPlane]，太短取消并提示。
 *
 * 切面计算（makePlane / toModelSpace）保持不变。
 */
internal class CutGestureController(
    private val hands: HandTrackingProvider,
    private val host: CutHost,
) {
    var plane: CutPlane? = null
        private set

    var active: Boolean = false
        private set

    var phase: CutPhase = CutPhase.IDLE
        private set

    /** 允许用于切割的手："R" 右手 / "L" 左手（由面板按钮选择，只允许这一只手起笔）。 */
    var allowedSide: String = "R"
        private set

    /** 切换切割手：会清掉当前未完成/已预览的线并等待手指松开后重新起笔。 */
    fun setAllowedHand(side: String) {
        val s = if (side == "L") "L" else "R"
        if (allowedSide == s) return
        allowedSide = s
        if (active) {
            resetInternal()
            enterWaitRelease()
            host.onCutStatus(if (s == "L") "左手切割 · 按住模型上一点，拖到另一点后松手" else "右手切割 · 按住模型上一点，拖到另一点后松手")
        }
        Log.i(TAG, "cut allowed hand=$allowedSide")
    }

    private var p0: Vector3? = null
    private var p1: Vector3? = null
    private var dragging = false
    /** 正在画线的手："R" / "L"；null = 尚未起笔。 */
    private var activeSide: String? = null
    /** 起笔时冻结的画线平面（法线 + 平面上一点）：整条线都在这一张平面上。 */
    private var drawNormal: Vector3? = null
    private var drawPlaneOrigin: Vector3? = null
    /** P0 的世界 z：拖动时 P1 固定同一 z，只改 x/y。 */
    private var drawZ: Float? = null
    private var releaseFrames = 0
    /** 起笔闸门：进入切割模式/重新画线后必须先确认手指松开，才允许第一次捏合锁 P0。 */
    private var armed = false
    /** 连续检测到手指已松开的帧数。 */
    private var waitReleaseFrames = 0
    /** 进入等待松手状态的时刻：仅在手没被追踪到（拿不到 gap）时才用超时兜底。 */
    private var waitStartMs = 0L
    private var lastTickLog = 0L
    private var lastP1Log = 0L
    private var lastLoggedP1: Vector3? = null
    private var lastTracking: Boolean? = null
    private var lastPressedLog: Boolean? = null

    fun begin() {
        active = true
        resetInternal()
        enterWaitRelease()
        host.onCutStatus(if (allowedSide == "L") "左手切割 · 按住模型上一点，拖到另一点后松手" else "右手切割 · 按住模型上一点，拖到另一点后松手")
        Log.i(TAG, "cut arm begin hand=$allowedSide")
    }

    fun end() {
        if (active) Log.i(TAG, "cut cancel reason=end")
        active = false
        resetInternal()
    }

    /** 清空本次取点与预览；不动 [active]。 */
    fun reset() {
        Log.i(TAG, "cut cancel reason=reset")
        resetInternal()
        host.onCutStatus("已取消，请重新按住拖动")
    }

    /** 重新画线：清掉当前线和光球，留在切割模式里等手指松开后再重新按捏拖动。 */
    fun redraw() {
        Log.i(TAG, "cut cancel reason=redraw")
        resetInternal()
        enterWaitRelease()
        host.onCutStatus("按住模型上一点，拖到另一点后松手")
    }

    /** 点「切割」/「重新画线」/切换手后延迟 0.8s 才允许起笔：给手指从按钮上松开的时间。 */
    private fun enterWaitRelease() {
        armed = false
        waitReleaseFrames = 0
        waitStartMs = System.currentTimeMillis()
        phase = CutPhase.WAIT_RELEASE
        Log.i(TAG, "cut wait delay 800ms hand=$allowedSide")
    }

    private fun resetInternal() {
        p0 = null
        p1 = null
        dragging = false
        activeSide = null
        drawNormal = null
        drawPlaneOrigin = null
        drawZ = null
        plane = null
        phase = CutPhase.IDLE
        armed = false
        waitReleaseFrames = 0
        releaseFrames = 0
        lastLoggedP1 = null
        host.onCutMark(null)
        host.onCutMark2(null)
        host.onCutPlane(null)
    }

    /** 把切面换算到模型局部坐标系（不变）。 */
    fun toModelSpace(): Pair<Vector3, Vector3>? {
        val p = plane ?: return null
        val node = host.modelNode ?: return null
        val root = host.stageRoot ?: return null
        val pm = node.convertPositionFrom(p.point, root)
        val shifted = node.convertPositionFrom(p.point + p.normal * 0.01f, root)
        val nm = (shifted - pm).normalize()
        if (!nm.isFinite() || nm.length() < 1e-4f) return null
        return pm to nm
    }

    fun tick() {
        if (!active || plane != null) return
        val root = host.stageRoot ?: return
        val data = runCatching { hands.latestData }.getOrNull()
        val now = System.currentTimeMillis()

        // 防误触：点完按钮后等 0.8s 再允许起笔，让手指从按钮上松开
        if (!armed) {
            if (now - waitStartMs >= ARM_DELAY_MS) {
                armed = true
                phase = CutPhase.IDLE
                val hand = if (allowedSide == "L") data?.left else data?.right
                val gap = if (hand != null && hand.get(HandJoint.Index.WRIST).position.length() > 1e-3f) {
                    distance(
                        hand.get(HandJoint.Index.THUMB_TIP).position,
                        hand.get(HandJoint.Index.INDEX_TIP).position,
                    )
                } else -1f
                Log.i(
                    TAG,
                    "cut armed pinch=-1.00 gap=${"%.3f".format(gap)} src=delay hand=$allowedSide",
                )
                host.onCutStatus("按住模型上一点，拖到另一点后松手")
            }
            if (!armed) return
        }

        if (dragging) {
            // ---- 拖动中：只认起笔那只手，另一只手不参与 ----
            val sample = activeSide?.let { side -> sampleOf(data, root, side) }
            if (sample == null) {
                Log.i(TAG, "cut tick phase=$phase tracking=false active=$activeSide")
                return
            }
            // 松手判定统一按指间距
            val pinching = sample.gap < RELEASE_GAP_METERS
            val flatHit = drawPlanePoint(sample)
            logTick(now, tracking = true, pinch = pinching, gap = sample.gap, hit = flatHit != null)

            if (pinching) {
                releaseFrames = 0
                val a = p0
                if (a != null) {
                    // 始终取视线垂直平面上的交点：P0/P1 同深度，线看起来是平的
                    // 打空时保持上一个 P1，绝不改变深度
                    val p = flatHit ?: p1 ?: a
                    p1 = p
                    host.onCutMark2(p)
                    if (distance(a, p) >= MIN_SPAN_METERS) {
                        makePlane(a, p)?.let { host.onCutPlane(it) }
                    }
                    val moved = lastLoggedP1 == null || distance(lastLoggedP1!!, p) >= 0.01f
                    if (moved && now - lastP1Log >= 80L) {
                        lastP1Log = now
                        lastLoggedP1 = p
                        Log.i(TAG, "cut P1=(${fmt(p)}) len=${"%.3f".format(distance(a, p))}")
                    }
                }
            } else {
                releaseFrames++
                if (releaseFrames >= RELEASE_FRAMES) {
                    dragging = false
                    activeSide = null
                    val a = p0
                    val b = p1
                    val span = if (a != null && b != null) distance(a, b) else 0f
                    if (a != null && b != null && span >= MIN_SPAN_METERS) {
                        Log.i(TAG, "cut released len=${"%.3f".format(span)} P0=(${fmt(a)}) P1=(${fmt(b)})")
                        buildPlane(a, b)
                    } else {
                        Log.i(TAG, "cut cancel reason=short len=${"%.3f".format(span)} P0=$a P1=$b")
                        p0 = null
                        p1 = null
                        phase = CutPhase.IDLE
                        host.onCutMark(null)
                        host.onCutMark2(null)
                        host.onCutPlane(null)
                        host.onCutStatus("拖动距离太短，重新按住拖动")
                    }
                }
            }
            return
        }

        // ---- 未起笔：找一只捏紧的手起笔，锁定它；pinchValue 可用优先用 pinchValue ----
        // 只取当前选中的那只手，另一只手完全不参与起笔
        val right = if (allowedSide == "R") sampleOf(data, root, "R") else null
        val left = if (allowedSide == "L") sampleOf(data, root, "L") else null
        // 只用更紧的指间距判定起笔，避免面板按钮那一下轻捏就落点
        fun isPinchingStart(h: HandSample): Boolean = h.gap < PINCH_START_METERS
        val candidates = listOfNotNull(
            right?.takeIf { isPinchingStart(it) }?.let { "R" to it },
            left?.takeIf { isPinchingStart(it) }?.let { "L" to it },
        )
        val chosen = candidates.minByOrNull { it.second.gap }
        val anyTracked = right != null || left != null
        val anyPinch = chosen != null
        logTick(
            now,
            tracking = anyTracked,
            pinch = anyPinch,
            gap = listOfNotNull(right, left).minOfOrNull { it.gap } ?: -1f,
            pv = listOfNotNull(right, left).maxOfOrNull { it.pinchValue } ?: -1f,
            hit = chosen != null,
        )
        if (chosen == null) return

        val (side, hand) = chosen
        val reject = gate(hand)
        if (reject != null) {
            Log.i(TAG, "cut P0 blocked reason=$reject pinch=(${fmt(hand.pinch)}) panel=(${fmt(host.panelCenterStage)})")
            host.onCutStatus(reject)
            return
        }
        // 起笔点必须真正落在模型上：优先取手部射线与模型包围盒的实际交点。
        // 不能再用「垂直视线的近面平面」投影作 P0 —— 视线一倾斜，那个平面会漂到
        // 模型前方（实测 z=-0.672 vs 模型近面 -0.909），线就画在人和模型中间了。
        // 射线打空、但捏合点离模型很近时，用捏合点夹到盒面上的最近点兜底。
        // 射线精确命中盒 → 直接用命中点；射线只是“指着附近”没打中盒时，
        // 只要射线到盒距离 < 0.5m 或捏合点离盒 < 0.5m，也立刻锁 P0（取夹到盒面上的最近点）。
        // 否则手在胸前稍偏一点就要等射线恰好穿过盒，体感是“捏了没反应、第一点延迟”。
        // 命中模型附近即可落 P0：射线命中包围盒 / 射线离盒很近 / 掌心在盒外扩 0.5m 内，任一满足即可。
        val boxHit = intersect(hand.origin, hand.dir)
        val rayClosest = closestPointOnRayToBox(hand.origin, hand.dir)
        val rayNear = distancePointToBox(rayClosest) < NEAR_BOX_METERS
        val palmNear = distancePointToBox(hand.palm) < NEAR_BOX_METERS
        val pinchNear = distancePointToBox(hand.pinch) < NEAR_BOX_METERS
        val nearHit = when {
            boxHit != null -> boxHit
            rayNear -> nearestOnBox(rayClosest)
            palmNear -> nearestOnBox(hand.palm)
            pinchNear -> nearestOnBox(hand.pinch)
            else -> {
                // 包围盒无效/手在附近但都在范围外时，退化为射线在视线平面上的投影点
                val gaze = host.gazeStage
                val denom = Vector3.dot(hand.dir, gaze)
                if (abs(denom) > 1e-3f) {
                    val t = Vector3.dot(host.modelBoundsCenter - hand.origin, gaze) / denom
                    if (t.isFinite() && t > 0.05f) hand.origin + hand.dir * t else null
                } else {
                    null
                }
            }
        }
        if (nearHit == null) {
            Log.i(
                TAG,
                "cut P0 miss pinch=(${fmt(hand.pinch)}) pinchDist=${"%.3f".format(distancePointToBox(hand.pinch))} palmDist=${"%.3f".format(distancePointToBox(hand.palm))} rayDist=${"%.3f".format(distancePointToBox(rayClosest))}",
            )
            host.onCutStatus("把手挪到模型附近再捏")
            return
        }
        val hitSrc = when {
            boxHit != null -> "box-hit"
            rayNear || palmNear || pinchNear -> "near-palm"
            else -> "fallback"
        }
        // 起笔点离眼睛超过「当前切割操作面板」的距离时，沿同一条手部射线把落点
        // 拉回面板距离的垂直视线平面；面板在哪儿，落点就在那儿。屏幕指向不变，
        // 切割平面仍由「线方向 + 视线」决定，不影响切面结果。
        val eye = host.eyeStage
        val panelDist = distance(eye, host.panelCenterStage).coerceIn(0.6f, 3.0f)
        val rawDist = distance(eye, nearHit)
        val lockedHit: Vector3
        var lockedSrc = hitSrc
        if (rawDist > panelDist) {
            val gaze = host.gazeStage
            val target = Vector3(
                eye.x + gaze.x * panelDist,
                eye.y + gaze.y * panelDist,
                eye.z + gaze.z * panelDist,
            )
            val denom = Vector3.dot(hand.dir, gaze)
            val pulled = if (abs(denom) > 1e-3f) {
                val t = Vector3.dot(target - hand.origin, gaze) / denom
                if (t.isFinite() && t > 0.05f) hand.origin + hand.dir * t else null
            } else null
            lockedHit = pulled ?: (hand.pinch + gaze * Vector3.dot(target - hand.pinch, gaze))
            lockedSrc = "${hitSrc}-pulled"
        } else {
            lockedHit = nearHit
        }
        val nearHitFinal = lockedHit
        // 画线平面直接锚定在 P0 上：之后 P1 只沿屏幕 x/y 动，前后深度（沿视线轴）永远和 P0 一致
        drawPlaneOrigin = nearHitFinal
        drawZ = nearHitFinal.z
        p0 = nearHitFinal
        p1 = nearHitFinal
        dragging = true
        activeSide = side
        releaseFrames = 0
        lastLoggedP1 = nearHitFinal
        phase = CutPhase.DRAWING
        host.onCutPlane(null)
        host.onCutMark(nearHitFinal)
        host.onCutMark2(nearHitFinal)
        host.onCutStatus("按住拖动到终点，松手生成切割线")
        Log.i(
            TAG,
            "cut P0 locked=(${fmt(nearHitFinal)}) src=$lockedSrc side=$side gap=${"%.3f".format(hand.gap)} pv=${"%.2f".format(hand.pinchValue)}",
        )
    }

    // ------------------------------------------------------------------ 内部

    private fun logTick(
        now: Long,
        tracking: Boolean,
        pinch: Boolean,
        gap: Float,
        pv: Float = -1f,
        hit: Boolean,
    ) {
        val trackingChanged = lastTracking != tracking
        val pinchChanged = lastPressedLog != pinch
        if (trackingChanged || pinchChanged || now - lastTickLog >= 200L) {
            lastTickLog = now
            lastTracking = tracking
            lastPressedLog = pinch
            Log.i(
                TAG,
                "cut tick phase=$phase pinch=$pinch gap=${"%.3f".format(gap)} pv=${"%.2f".format(pv)} hit=$hit tracking=$tracking",
            )
        }
    }

    private fun fmt(v: Vector3): String =
        "%.3f,%.3f,%.3f".format(v.x, v.y, v.z)

    private fun makePlane(a: Vector3, b: Vector3): CutPlane? {
        val dir = (b - a).normalize()
        val gaze = host.gazeStage
        val raw = Vector3.cross(dir, gaze)
        var n = raw
        if (dir.length() < 0.2f || n.length() < DEGENERATE) {
            n = gaze
        }
        if (n.length() < 1e-5f) return null
        return CutPlane(point = a, normal = n.normalize(), dir = dir, start = a, end = b)
    }

    private fun buildPlane(a: Vector3, b: Vector3) {
        val p = makePlane(a, b)
        if (p == null) {
            Log.i(TAG, "cut cancel short len=0 reason=degenerate")
            p0 = null
            p1 = null
            phase = CutPhase.IDLE
            host.onCutMark(null)
            host.onCutMark2(null)
            host.onCutPlane(null)
            host.onCutStatus("这一刀方向不确定，换个位置再拖一次")
            return
        }
        plane = p
        phase = CutPhase.PREVIEW
        host.onCutPlane(p)
        host.onCutStatus("直线已生成 · 选择保留哪一侧")
        Log.i(TAG, "cut plane P0=(${fmt(a)}) P1=(${fmt(b)}) dir=(${fmt(p.dir)}) normal=(${fmt(p.normal)})")
    }

    /**
     * 射线上离模型包围盒最近的点：到凸集的距离沿直线是凸函数，三分法求极小即可。
     * 用于射线没精确穿过盒、但指着模型附近时，把 P0 落到盒面最近点上。
     */
    private fun closestPointOnRayToBox(origin: Vector3, dir: Vector3): Vector3 {
        val c = host.modelBoundsCenter
        val h = host.modelBoundsHalfExtent
        val reach = kotlin.math.sqrt(h.x * h.x + h.y * h.y + h.z * h.z)
        val tCenter = Vector3.dot(c - origin, dir)
        var lo = maxOf(0f, tCenter - reach)
        var hi = maxOf(0f, tCenter + reach)
        if (hi <= lo) return origin + dir * lo
        repeat(24) {
            val third = (hi - lo) / 3f
            val m1 = lo + third
            val m2 = hi - third
            if (distancePointToBox(origin + dir * m1) < distancePointToBox(origin + dir * m2)) {
                hi = m2
            } else {
                lo = m1
            }
        }
        return origin + dir * ((lo + hi) * 0.5f)
    }

    private fun intersect(origin: Vector3, dir: Vector3): Vector3? {
        val c = host.modelBoundsCenter
        val h = host.modelBoundsHalfExtent
        if (h.x <= 1e-4f || h.y <= 1e-4f || h.z <= 1e-4f) return null
        if (abs(origin.x - c.x) <= h.x &&
            abs(origin.y - c.y) <= h.y &&
            abs(origin.z - c.z) <= h.z
        ) return clampToBox(origin)

        var tMin = 0.02f
        var tMax = Float.MAX_VALUE
        for (axis in 0..2) {
            val o = when (axis) { 0 -> origin.x; 1 -> origin.y; else -> origin.z }
            val d = when (axis) { 0 -> dir.x; 1 -> dir.y; else -> dir.z }
            val cc = when (axis) { 0 -> c.x; 1 -> c.y; else -> c.z }
            val hh = when (axis) { 0 -> h.x; 1 -> h.y; else -> h.z }
            if (abs(d) < 1e-6f) {
                if (abs(o - cc) > hh) return null
            } else {
                var t1 = (cc - hh - o) / d
                var t2 = (cc + hh - o) / d
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return null
            }
        }
        return origin + dir * tMin
    }

    /**
     * 把手的射线打到「过模型最近面、垂直视线」的平面上。
     * 所有落点都在同一张面向用户的平面里（深度一致），画出来的线、光球就是平的，不会前后立体错位；
     * 射线打空/手拖出模型边缘时也能继续跟手。
     */
    private fun drawPlanePoint(hand: HandSample): Vector3? {
        // P0 锁定后：P1 直接固定在世界 z = P0.z 的平面上，只随射线改 x/y，前后轴永远一致
        val z = drawZ
        if (z != null) {
            if (abs(hand.dir.z) < 0.02f) return null
            val t = (z - hand.origin.z) / hand.dir.z
            if (!t.isFinite() || t <= 0.02f) return null
            return hand.origin + hand.dir * t
        }
        // 起笔 P0 时还没有 z：先投到起笔瞬间冻结的视线垂直平面（过模型最近面）
        val n = drawNormal ?: return null
        val planePoint = drawPlaneOrigin ?: return null
        val denom = Vector3.dot(hand.dir, n)
        if (abs(denom) < 1e-4f) return null
        val t = Vector3.dot(planePoint - hand.origin, n) / denom
        if (!t.isFinite() || t <= 0.02f) return null
        return hand.origin + hand.dir * t
    }

    private fun clampToBox(p: Vector3): Vector3 {
        val c = host.modelBoundsCenter
        val h = host.modelBoundsHalfExtent
        return Vector3(
            p.x.coerceIn(c.x - h.x, c.x + h.x),
            p.y.coerceIn(c.y - h.y, c.y + h.y),
            p.z.coerceIn(c.z - h.z, c.z + h.z),
        )
    }

    private fun nearestOnBox(p: Vector3): Vector3? {
        val h = host.modelBoundsHalfExtent
        if (h.x <= 1e-4f || h.y <= 1e-4f || h.z <= 1e-4f) return null
        return clampToBox(p)
    }

    private fun distancePointToBox(p: Vector3): Float {
        val c = host.modelBoundsCenter
        val h = host.modelBoundsHalfExtent
        val dx = maxOf(abs(p.x - c.x) - h.x, 0f)
        val dy = maxOf(abs(p.y - c.y) - h.y, 0f)
        val dz = maxOf(abs(p.z - c.z) - h.z, 0f)
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun gate(s: HandSample): String? {
        if (distance(s.pinch, host.panelCenterStage) < PANEL_EXCLUDE_METERS) {
            return "别在面板上捏，手往模型那边挪一点"
        }
        if (distance(s.pinch, host.eyeStage) < 0.12f) return "离眼睛太近，往前伸一点"
        return null
    }

    private class HandSample(
        val origin: Vector3,
        val dir: Vector3,
        val pinch: Vector3,
        val palm: Vector3,
        val gap: Float,
        /** SDK 捏合强度 0..1；数据未就绪时为 -1（退回指间距判定）。 */
        val pinchValue: Float,
    )

    /** 按左右手取一只被追踪的手及其射线；该手没被追踪到或取不到射线时返回 null。 */
    private fun sampleOf(data: HandTrackingData?, root: Entity, side: String): HandSample? {
        if (data == null) return null
        val hand = if (side == "R") data.right else data.left
        val aim = if (side == "R") data.rightAim else data.leftAim
        if (hand == null || !hand.isTracked()) return null
        val thumb = hand.get(HandJoint.Index.THUMB_TIP).position
        val index = hand.get(HandJoint.Index.INDEX_TIP).position
        val gap = distance(thumb, index)
        val ray = rayOf(hand, aim, root) ?: return null
        val pinchRaw = Vector3(
            (thumb.x + index.x) * 0.5f,
            (thumb.y + index.y) * 0.5f,
            (thumb.z + index.z) * 0.5f,
        )
        val pinch = runCatching { root.convertPositionFrom(pinchRaw, null) }.getOrNull()
            ?: return null
        val palmRaw = hand.get(HandJoint.Index.PALM).position
        val palm = runCatching { root.convertPositionFrom(palmRaw, null) }.getOrNull() ?: pinch
        val pinchData = if (side == "R") data.rightPinch else data.leftPinch
        val pinchValue = if (pinchData != null && pinchData.isReady) pinchData.pinchValue else -1f
        return HandSample(ray.first, ray.second, pinch, palm, gap, pinchValue)
    }

    private fun rayOf(hand: HandPose, aim: HandAim?, root: Entity): Pair<Vector3, Vector3>? {
        val originRaw: Vector3
        val dirRaw: Vector3
        if (aim != null && aim.isReady) {
            originRaw = aim.aimPose.position
            dirRaw = aim.aimPose.rotation.rotateVector(Vector3(0f, 0f, -1f))
        } else {
            val prox = hand.get(HandJoint.Index.INDEX_PROXIMAL).position
            val tip = hand.get(HandJoint.Index.INDEX_TIP).position
            val v = tip - prox
            if (v.length() < 1e-4f) return null
            originRaw = prox
            dirRaw = v.normalize()
        }
        val a = runCatching { root.convertPositionFrom(originRaw, null) }.getOrNull() ?: return null
        val b = runCatching {
            root.convertPositionFrom(originRaw + dirRaw * 0.2f, null)
        }.getOrNull() ?: return null
        val d = b - a
        if (d.length() < 1e-5f) return null
        return a to d.normalize()
    }

    private fun HandPose.isTracked(): Boolean {
        val wrist = this[HandJoint.Index.WRIST].position
        if (wrist.length() < 1e-3f) return false
        if ((this[HandJoint.Index.MIDDLE_PROXIMAL].position - wrist).length() < 0.03f) return false
        if ((this[HandJoint.Index.MIDDLE_TIP].position - wrist).length() < 0.03f) return false
        return true
    }

    private companion object {
        /** 起笔捏合（pinchValue 可用）：捏合强度达到此值即起笔。 */
        const val START_PINCH_VALUE = 0.65f

        /** 拖动保持判定（pinchValue 可用）：低于此值算松开。 */
        const val HOLD_PINCH_VALUE = 0.35f

        /** 起笔捏合指间距（实测右手捏紧 gap 约 0.004~0.016m，收紧要真正捏紧才触发）。 */
        const val PINCH_START_METERS = 0.012f

        /** pinchValue 不可用时的兜底松手指间距（实测张开 gap 约 0.030~0.075m）。 */
        const val RELEASE_GAP_METERS = 0.028f

        /** 松开连续这么多帧确认松手（≈80ms）。 */
        const val RELEASE_FRAMES = 5

        /** 起笔防误触：pinchValue 低于此值视为「手指已松开」。 */
        const val RELEASE_PINCH_VALUE = 0.35f

        /** 起笔防误触：连续检测到松手这么多帧才 armed。 */
        const val WAIT_RELEASE_FRAMES = 2

        /** 点「切割」/「重新画线」/切换手后等待多久才允许起笔（毫秒）。 */
        const val ARM_DELAY_MS = 800L

        /** 起笔时手到模型包围盒的最大距离（米）。 */
        const val NEAR_BOX_METERS = 0.5f

        /** 两点最小间距，低于它不生成切面。 */
        const val MIN_SPAN_METERS = 0.10f

        /** 起笔点离眼睛超过这个距离（米）就拉近到眼前平面，避免超大模型落点飞得太远。 */
        const val DRAW_MAX_DISTANCE = 2.2f

        /** 拉近后落点所在的垂直视线平面距离（米）。 */
        const val DRAW_PULL_DISTANCE = 2.0f

        /** cross 长度小于这个值说明两点连线和视线几乎平行，切面方向不可信。 */
        const val DEGENERATE = 0.15f

        /** 面板附近的排除半径（米）：面板已移到眼前 0.72m，过大会把模型前的手也挡掉。 */
        const val PANEL_EXCLUDE_METERS = 0.20f
    }
}

package com.jiarui.photosplat.stage

import android.util.Log
import com.jiarui.photosplat.data.DebugFlags
import com.jiarui.photosplat.data.EyeGazeProvider
import com.jiarui.photosplat.data.SfxPlayer
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.MeshInstancesResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "PhotoSplat"

/** 凝视音效：进入判定延迟、滞回系数、音量淡入淡出时长（与浏览器气泡一致）。 */
private const val GAZE_DELAY_MS = 150L
private const val GAZE_FADE_MS = 100f

/** 捏合炸开动画时长（毫秒）与最大放大倍数（与浏览器气泡一致）。 */
private const val BURST_MS = 220f
private const val BURST_SCALE = 2.2f

/** 拾取提示的默认文案（初始状态与取消拾取时复位用）。 */
internal const val PICKUP_HINT_DEFAULT = "捏住照片，拖出来，张开手把模型放到房间里"

/** 照片 → 粒子 → 张开手展开模型的阶段（仿 PinchDrop）。 */
internal enum class PickupPhase { CARD, TRANSFER, GATHER, REVEAL, DONE }

/** 拾取状态机的全部可变状态。 */
internal class PickupState {
    var phase = PickupPhase.CARD
    var card: Entity? = null
    var cardBack: Entity? = null
    var bubble: PickupBubbleVisual? = null
    var burstStart = 0L
    /** 气泡出现时刻：刚打开模型时手上的捏合（从画廊点进来的那一下）不能算拾取。 */
    var attachAt = 0L
    var sawOpenHand = false
    var cardQuat: Quat = Quat.identity()
    var cardCenter = Vector3.ZERO
    var cardHalfW = 0.15f
    var cardHalfH = 0.10f
    var cardRight = Vector3(1f, 0f, 0f)
    var cardUp = Vector3(0f, 1f, 0f)
    var cardNormal = Vector3(0f, 0f, 1f)
    var root: Entity? = null
    var particleEntities: List<Entity> = emptyList()
    var resources: List<MeshInstancesResource> = emptyList()
    var dots: List<PhotoDot> = emptyList()
    var tick = 0
    var pinchStart = 0L
    var lastHand = 0L
    var revealStart = 0L
    var revealFrom = Vector3.ZERO
    var revealPos = Vector3.ZERO
    var revealQuat: Quat = Quat.identity()
    var revealScale = Vector3(1f, 1f, 1f)
    var revealPivot = Vector3.ZERO
    var revealCenter = Vector3.ZERO
    var lastDiag = 0L
}

/**
 * 页面提供给拾取状态机的宿主接口。
 *
 * 控制器不直接持有 Compose state，所有跨边界读写都经过这里，
 * 页面保持自己原有的 state 声明写法不变。
 */
internal interface PickupHost {
    /** 当前视角锚点位置（自动拾取时合成掌心用）。 */
    val anchorEye: Vector3

    /** 当前模型摆放策略（场景判定、枢轴计算用）。 */
    val modelPlacement: Placement

    /** 当前高斯模型实体，未加载完成时为 null。 */
    val modelEntity: Entity?

    /** 用最新头位重新锚定视角。 */
    fun reanchor(eye: Vector3, yaw: Float)

    /** 清掉用户手势叠加（缩放/位移/旋转）。 */
    fun resetUserTransform()

    /** 把当前摆放应用到模型实体上。 */
    fun applyModelTransform()

    /** 更新面板提示文案。 */
    fun setHint(text: String)

    /** 模型已展开。 */
    fun onRevealed()
}

/**
 * 拾取状态机：卡片 → 粒子飞向手心 → 张开手展开模型。
 *
 * 状态流转、startReveal、cancelPickup 都在这里，
 * 页面只负责提供状态读写与 ECS 装配。
 */
internal class PickupController(
    private val hands: HandTrackingProvider,
    private val hmd: HMDTrackingProvider,
    private val host: PickupHost,
    private val eyeGaze: EyeGazeProvider? = null,
) {
    val state = PickupState()

    // 眼动悬停音效状态（只在 CARD 阶段、气泡可见时生效）
    private var gazeSinceMs = 0L
    private var gazeActive = false
    private var hoverVolume = 0f

    /** Stage 根实体：页面创建后写进来，控制器用它换算手部关节坐标。 */
    var root: Entity?
        get() = state.root
        set(value) {
            state.root = value
        }

    /** 照片卡片是否已经装配好。 */
    val hasCard: Boolean
        get() = state.card != null

    /** 装配照片卡片与粒子资源。 */
    fun attachCard(assets: PickupAssets) {
        state.card = assets.card
        state.cardBack = assets.cardBack
        state.bubble = assets.bubble
        state.attachAt = System.currentTimeMillis()
        state.sawOpenHand = false
        state.particleEntities = assets.particles
        state.resources = assets.resources
        state.dots = assets.dots
        state.cardQuat = assets.card.components[TransformComponent::class.java]?.quaternion
            ?: Quat.identity()
        state.cardCenter = assets.cardCenter
        state.cardHalfW = assets.cardHalfW
        state.cardHalfH = assets.cardHalfH
        state.cardRight = assets.cardRight
        state.cardUp = assets.cardUp
        state.cardNormal = assets.cardNormal
    }

    /** 跳过手势，直接显示模型（手部追踪不可用或赶时间时用）。 */
    fun showDirectly() {
        state.phase = PickupPhase.DONE
        state.card?.enabled = false
        state.cardBack?.enabled = false
        state.particleEntities.forEach { it.enabled = false }
        host.modelEntity?.enabled = true
        host.onRevealed()
        host.applyModelTransform()
    }

    /** 没有缩略图时直接显示模型。 */
    fun revealWithoutAssets() {
        state.phase = PickupPhase.DONE
        host.modelEntity?.enabled = true
        host.onRevealed()
        host.applyModelTransform()
    }

    /** 取消拾取，回到卡片状态。 */
    fun cancelPickup() {
        state.phase = PickupPhase.CARD
        state.burstStart = 0L
        state.attachAt = System.currentTimeMillis()
        state.sawOpenHand = false
        state.bubble?.resetBurst()
        listOfNotNull(state.card, state.cardBack).forEach { e ->
            e.components[TransformComponent::class.java]?.apply {
                setPosition(state.cardCenter)
                setQuaternion(state.cardQuat)
                setScaleVector(Vector3(1f, 1f, 1f))
            }
        }
        state.card?.enabled = true
        state.cardBack?.enabled = true
        state.particleEntities.forEach { it.enabled = false }
        host.setHint(PICKUP_HINT_DEFAULT)
    }

    /** 张开手：以当前头位重新锚定，模型从掌心长到视线前方。 */
    fun startReveal(palm: Vector3, now: Long) {
        val node = host.modelEntity ?: return
        state.phase = PickupPhase.REVEAL
        state.revealStart = now
        state.revealFrom = palm
        // 松手放大出现：进入 REVEAL 的那一帧播一次；REVEAL 分支运行后不会再调用 startReveal
        SfxPlayer.play("model_reveal")
        val pose = hmd.latestData.hmdPose
        if (pose.position != Vector3.ZERO) {
            host.reanchor(
                Vector3(pose.position.x, pose.position.y - 0.3f, pose.position.z),
                pose.rotation.toEulerAngles().yaw,
            )
        }
        host.resetUserTransform()
        host.applyModelTransform()
        node.components[TransformComponent::class.java]?.let {
            state.revealPos = it.position
            state.revealQuat = it.quaternion
            state.revealScale = it.scaleVector
        }
        state.particleEntities.forEach { it.enabled = false }
        val placement = host.modelPlacement
        // 场景的拍摄原点在用户身后，若从原点缩放会扫过相机；
        // 改成以"可视中心"为枢轴原地放大，点云不会穿过相机。
        if (placement.isScene) {
            // 以"离用户最近的那个角"为枢轴：近面固定在 1.6m，
            // 模型向远处长大，既是从小变大又不会扫过相机
            val forward = state.revealQuat.rotateVector(Vector3(0f, 0f, -1f))
            val fLocal = state.revealQuat.conjugate().rotateVector(forward)
            // 缩放带 y/z 翻转，判断近面时要把翻转算进去
            val ex = fLocal.x * state.revealScale.x
            val ey = fLocal.y * state.revealScale.y
            val ez = fLocal.z * state.revealScale.z
            val half = Vector3(
                placement.size.x * 0.5f,
                placement.size.y * 0.5f,
                placement.size.z * 0.5f,
            )
            val pivot = Vector3(
                (placement.center.x - if (ex >= 0f) half.x else -half.x) *
                    state.revealScale.x,
                (placement.center.y - if (ey >= 0f) half.y else -half.y) *
                    state.revealScale.y,
                (placement.center.z - if (ez >= 0f) half.z else -half.z) *
                    state.revealScale.z,
            )
            val rotated = state.revealQuat.rotateVector(pivot)
            state.revealPivot = pivot
            state.revealCenter = Vector3(
                state.revealPos.x + rotated.x,
                state.revealPos.y + rotated.y,
                state.revealPos.z + rotated.z,
            )
            val s0 = 0.08f
            // 第一帧把近面放在掌心，之后一边长大一边推到 1.6m 的最终位置
            val p0 = Vector3(
                palm.x - rotated.x * s0,
                palm.y - rotated.y * s0,
                palm.z - rotated.z * s0,
            )
            node.components[TransformComponent::class.java]?.apply {
                setQuaternion(state.revealQuat)
                setScaleVector(
                    Vector3(
                        state.revealScale.x * s0,
                        state.revealScale.y * s0,
                        state.revealScale.z * s0,
                    )
                )
                setPosition(p0)
            }
            node.enabled = true
            Log.i(TAG, "scene reveal center=${state.revealCenter}")
            return
        }
        // 先缩到掌心大小再启用，避免第一帧以最终尺寸闪一下
        node.components[TransformComponent::class.java]?.apply {
            setQuaternion(state.revealQuat)
            setScaleVector(
                Vector3(
                    state.revealScale.x * 0.027f,
                    state.revealScale.y * 0.027f,
                    state.revealScale.z * 0.027f,
                )
            )
            setPosition(palm)
        }
        node.enabled = true
        Log.i(TAG, "reveal start palm=$palm target=${state.revealPos}")
    }

    /**
     * 推进一帧状态机。纯同步：没有挂起、没有延时。
     *
     * 页面每帧调用一次，节奏由页面的 delay(16) 控制。
     */
    fun tick() {
        val st = state
        if (st.phase == PickupPhase.DONE) return
        val now = System.currentTimeMillis()
        val data = runCatching { hands.latestData }.getOrNull()
        val hand = data?.right ?: data?.left
        val root = st.root
        fun local(v: Vector3?): Vector3? =
            if (v != null && root != null) root.convertPositionFrom(v, null) else v
        val palm = local(hand?.get(HandJoint.Index.PALM)?.position)
        val thumb = hand?.get(HandJoint.Index.THUMB_TIP)?.position
        val index = hand?.get(HandJoint.Index.INDEX_TIP)?.position
        val gap = if (thumb != null && index != null) distance(thumb, index) else -1f

        if (now - st.lastDiag > 700) {
            st.lastDiag = now
            val d = if (palm != null) distance(palm, st.cardCenter) else -1f
            Log.i(
                TAG,
                "pickup phase=${st.phase} hand=${hand != null} gap=$gap " +
                    "palm=$palm raw=${hand?.get(HandJoint.Index.PALM)?.position} " +
                    "card=${st.cardCenter} dist=$d",
            )
        }

        if (st.phase == PickupPhase.CARD) {
            if (st.burstStart != 0L) animateBurst(st, now) else animateBubble(st, now)
        }
        updateGazeHover(st, now)

        when (st.phase) {
            PickupPhase.CARD -> {
                // 已经进入炸开动画：animateBurst 负责推进并在结束时切到 TRANSFER
                if (st.burstStart != 0L) {
                    // 炸开期间忽略手部判定
                } else if (DebugFlags.autoPickup && st.particleEntities.isNotEmpty()) {
                    // 调试模式：自动走一遍"捏合 → 炸开 → 粒子 → 展开"，方便测帧率
                    beginBurst(st, now)
                    Log.i(TAG, "auto pickup start dots=${st.dots.size}")
                } else if (palm != null && gap >= 0f) {
                    st.lastHand = now
                    // 必须伸手碰到气泡再捏合：把手掌位置换到气泡坐标系，
                    // 落在气泡命中体积内（不再外扩）才算
                    val dx = palm.x - st.cardCenter.x
                    val dy = palm.y - st.cardCenter.y
                    val dz = palm.z - st.cardCenter.z
                    val lx = dx * st.cardRight.x + dy * st.cardRight.y + dz * st.cardRight.z
                    val ly = dx * st.cardUp.x + dy * st.cardUp.y + dz * st.cardUp.z
                    val lz = dx * st.cardNormal.x + dy * st.cardNormal.y +
                        dz * st.cardNormal.z
                    // 命中体积取气泡几何本身（不再外扩），法线方向用气泡半径对称判定
                    val halfDepth = minOf(st.cardHalfW, st.cardHalfH)
                    val onCard = abs(lx) < st.cardHalfW &&
                        abs(ly) < st.cardHalfH &&
                        lz > -halfDepth && lz < halfDepth
                    if (gap > 0.05f) st.sawOpenHand = true
                    // 刚打开模型先忽略一小段时间，且必须先看到手张开过一次，
                    // 避免从画廊点进来的那一下捏合直接触发炸开/展开
                    val armed = now - st.attachAt >= 400L && st.sawOpenHand
                    // 手碰到气泡再捏合就触发：先放大淡出炸开，结束后再放粒子
                    if (armed && gap < 0.035f && onCard) {
                        beginBurst(st, now)
                        Log.i(
                            TAG,
                            "pickup pinch gap=$gap palm=$palm dots=${st.dots.size}",
                        )
                    }
                }
            }

            PickupPhase.TRANSFER, PickupPhase.GATHER -> {
                // 调试模式没有真手，用眼前一个合成点当掌心
                val autoPalm = if (DebugFlags.autoPickup) {
                    val eye = host.anchorEye
                    Vector3(eye.x, eye.y - 0.15f, eye.z - 0.45f)
                } else {
                    null
                }
                val usePalm = palm ?: autoPalm
                if (usePalm == null) {
                    if (now - st.lastHand > 250) cancelPickup()
                } else {
                    st.lastHand = now
                    val elapsed = (now - st.pinchStart) / 1000f
                    // 实例化粒子：隔几帧更新一次，避免每帧 200+ 次 JNI 调用掉帧
                    st.tick++
                    val stride = if (st.phase == PickupPhase.GATHER) 6 else 4
                    if (st.tick % stride == 0) {
                        // 朝头方向偏移，粒子停在手掌朝向用户的一侧，不会钻到手后面
                        val head = hmd.latestData.hmdPose.position
                        val hx = head.x - usePalm.x
                        val hy = head.y - usePalm.y
                        val hz = head.z - usePalm.z
                        val hl = sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(1e-3f)
                        val nx = hx / hl * 0.045f
                        val ny = hy / hl * 0.045f
                        val nz = hz / hl * 0.045f
                        st.dots.forEach { d ->
                            val res = st.resources.getOrNull(d.resIndex)
                                ?: return@forEach
                            val local = ((elapsed - d.delay) / 0.95f).coerceIn(0f, 1f)
                            val e = 1f - (1f - local) * (1f - local)
                            val target = Vector3(
                                usePalm.x + nx + d.scatter.x * 0.6f,
                                usePalm.y + ny + d.scatter.y * 0.6f,
                                usePalm.z + nz + d.scatter.z * 0.6f,
                            )
                            res.update(
                                d.id,
                                Transform(
                                    lerp(d.start, target, e),
                                    EulerAngles(0f, 0f, 0f),
                                    Vector3(1f, 1f, 1f),
                                ),
                            )
                        }
                    }
                    if (st.phase == PickupPhase.TRANSFER && elapsed > 1.35f) {
                        st.phase = PickupPhase.GATHER
                        st.card?.enabled = false
                        st.cardBack?.enabled = false
                        host.setHint("张开手，模型会出现在你面前")
                        Log.i(TAG, "pickup gathered")
                    }
                    if (DebugFlags.autoPickup && st.phase == PickupPhase.GATHER) {
                        startReveal(usePalm, now)
                    } else if (gap > 0.05f && elapsed > 0.45f) {
                        startReveal(usePalm, now)
                    }
                }
            }

            PickupPhase.REVEAL -> {
                val t = ((now - st.revealStart) / 1000f / 1.7f).coerceIn(0f, 1f)
                val grown = revealProgress(t)
                val isScene = host.modelPlacement.isScene
                val s0 = if (isScene) 0.08f else 0.027f
                val s = s0 + (1f - s0) * grown
                host.modelEntity?.components[TransformComponent::class.java]?.apply {
                    setQuaternion(st.revealQuat)
                    setScaleVector(
                        Vector3(
                            st.revealScale.x * s,
                            st.revealScale.y * s,
                            st.revealScale.z * s,
                        )
                    )
                    if (isScene) {
                        // 近面从掌心移动到最终位置，模型向远处长大，
                        // 全程不会扫过相机
                        val anchor = lerp(st.revealFrom, st.revealCenter, grown)
                        val p = Vector3(
                            st.revealPivot.x * s,
                            st.revealPivot.y * s,
                            st.revealPivot.z * s,
                        )
                        val r = st.revealQuat.rotateVector(p)
                        setPosition(
                            Vector3(
                                anchor.x - r.x,
                                anchor.y - r.y,
                                anchor.z - r.z,
                            )
                        )
                    } else {
                        setPosition(lerp(st.revealFrom, st.revealPos, grown))
                    }
                }
                if (t >= 1f) {
                    st.phase = PickupPhase.DONE
                    host.onRevealed()
                    host.setHint("")
                    host.applyModelTransform()
                    Log.i(TAG, "reveal done")
                }
            }

            else -> {}
        }
    }

    /** 捏合触发炸开：播气泡音效，220ms 内放大 3.2 倍并淡出。 */
    private fun beginBurst(st: PickupState, now: Long) {
        st.burstStart = now
        SfxPlayer.play("bubble_pop")
    }

    /** 推进炸开动画；结束后隐藏气泡、点亮粒子并进入 TRANSFER。 */
    private fun animateBurst(st: PickupState, now: Long) {
        val p = ((now - st.burstStart) / BURST_MS).coerceIn(0f, 1f)
        st.bubble?.setBurst(1f + BURST_SCALE * p, 1f - p)
        listOfNotNull(st.card, st.cardBack).forEach { e ->
            e.components[TransformComponent::class.java]?.apply {
                setPosition(st.cardCenter)
                setQuaternion(st.cardQuat)
            }
        }
        if (p >= 1f) {
            st.burstStart = 0L
            st.phase = PickupPhase.TRANSFER
            st.pinchStart = now
            st.card?.enabled = false
            st.cardBack?.enabled = false
            st.particleEntities.forEach { it.enabled = true }
            host.setHint("粒子飞向手心…")
            SfxPlayer.play("particle_scatter")
            Log.i(TAG, "pickup burst done dots=${st.dots.size}")
        }
    }

    /** 气泡待机动效：呼吸缩放 + 非等比果冻摆动 + 轻微上下漂浮。 */
    private fun animateBubble(st: PickupState, now: Long) {
        val t = (now % 100000L) / 1000f
        val breath = 1f + 0.028f * sin(t * 2.3f)
        val scale = Vector3(
            breath * (1f + 0.02f * sin(t * 3.1f)),
            breath * (1f - 0.018f * sin(t * 3.1f + 0.7f)),
            breath * (1f + 0.015f * sin(t * 2.7f + 1.3f)),
        )
        val bob = 0.006f * sin(t * 1.8f)
        val sway = 0.0035f * sin(t * 1.3f)
        val pos = Vector3(
            st.cardCenter.x + st.cardUp.x * bob + st.cardRight.x * sway,
            st.cardCenter.y + st.cardUp.y * bob + st.cardRight.y * sway,
            st.cardCenter.z + st.cardUp.z * bob + st.cardRight.z * sway,
        )
        listOfNotNull(st.card, st.cardBack).forEach { e ->
            e.components[TransformComponent::class.java]?.apply {
                setPosition(pos)
                setQuaternion(st.cardQuat)
                setScaleVector(scale)
            }
        }
    }

    /** 眼动看到气泡时播放 hover_loop（与浏览器气泡同款音效：150ms 延迟 + 100ms 淡入淡出）。 */
    private fun updateGazeHover(st: PickupState, now: Long) {
        val allowed = st.phase == PickupPhase.CARD && st.card?.enabled == true && st.burstStart == 0L
        if (!allowed) {
            gazeSinceMs = 0L
            if (gazeActive) gazeActive = false
            if (hoverVolume != 0f) {
                hoverVolume = 0f
                SfxPlayer.setLoopVolume(0f)
            }
            return
        }
        val hit = rayHitsBubble(st)
        if (hit) {
            if (gazeSinceMs == 0L) gazeSinceMs = now
            if (!gazeActive && now - gazeSinceMs >= GAZE_DELAY_MS) {
                gazeActive = true
                SfxPlayer.startLoop("hover_loop")
                Log.i(TAG, "pickup bubble gaze active after ${now - gazeSinceMs}ms")
            }
        } else {
            gazeSinceMs = 0L
            if (gazeActive) {
                gazeActive = false
                Log.i(TAG, "pickup bubble gaze idle")
            }
        }
        val target = if (gazeActive) 1f else 0f
        val step = 16f / GAZE_FADE_MS
        hoverVolume = if (hoverVolume < target) {
            minOf(target, hoverVolume + step)
        } else {
            maxOf(target, hoverVolume - step)
        }
        SfxPlayer.setLoopVolume(hoverVolume)
    }

    /** 视线射线与气泡包围球求交（眼动优先，缺省用头显朝向兜底）；坐标换算到 Stage 根局部空间。 */
    private fun rayHitsBubble(st: PickupState): Boolean {
        val eyeRay = runCatching { eyeGaze?.gazeOrNull() }.getOrNull()
        var origin: Vector3
        var forward: Vector3
        if (eyeRay != null) {
            origin = eyeRay.origin
            forward = eyeRay.forward
        } else {
            val pose = runCatching { hmd.latestData.hmdPose }.getOrNull() ?: return false
            if (pose.position == Vector3.ZERO) return false
            origin = pose.position
            forward = pose.rotation.rotateVector(Vector3(0f, 0f, -1f))
        }
        val root = st.root
        if (root != null) {
            val a = runCatching { root.convertPositionFrom(origin, null) }.getOrNull()
            val b = runCatching {
                root.convertPositionFrom(origin + forward * 0.1f, null)
            }.getOrNull()
            if (a != null && b != null) {
                val d = Vector3(b.x - a.x, b.y - a.y, b.z - a.z)
                val len = sqrt(d.x * d.x + d.y * d.y + d.z * d.z)
                if (len > 1e-5f) {
                    origin = a
                    forward = Vector3(d.x / len, d.y / len, d.z / len)
                }
            }
        }
        val cx = st.cardCenter.x - origin.x
        val cy = st.cardCenter.y - origin.y
        val cz = st.cardCenter.z - origin.z
        val t = forward.x * cx + forward.y * cy + forward.z * cz
        if (t <= 0f) return false
        val d2 = cx * cx + cy * cy + cz * cz - t * t
        // 与浏览器气泡一致：略大于视觉半径，悬停时再加滞回避免边缘抖动
        val baseRadius = maxOf(st.cardHalfW, st.cardHalfH) * 1.25f
        val radius = if (gazeActive) baseRadius * 1.15f else baseRadius
        return d2 <= radius * radius
    }

    /** 释放卡片、背板与粒子实体。 */
    fun dispose() {
        // 退出时把悬停音量归零，避免残留循环音
        hoverVolume = 0f
        gazeActive = false
        SfxPlayer.setLoopVolume(0f)
        state.card?.destroy()
        state.card = null
        state.cardBack?.destroy()
        state.cardBack = null
        state.particleEntities.forEach { it.destroy() }
        state.particleEntities = emptyList()
    }
}

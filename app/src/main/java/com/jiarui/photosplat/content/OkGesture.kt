package com.jiarui.photosplat.content

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.jiarui.photosplat.data.SharedHandTracking
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import kotlinx.coroutines.delay

private const val TAG = "PhotoSplat"

/** OK 手势判定阈值（实测：OK 时 gap≈0.005、index/middle≈0.65；放松时 gap≈0.04、index/middle≈1.0）。 */
private const val OK_GAP_RATIO = 0.28f
private const val OK_CURL_RATIO = 0.85f

/**
 * 中指伸展比：OK 时中指伸直、明显比食指长（实测 mid/idx ≈ 1.50）；
 * 普通捏合时食指也往拇指收，mid/idx ≈ 1.0~1.15。
 * 用这个比值把「捏合」和「OK」区分开。
 */
private const val OK_MIDDLE_EXTEND_RATIO = 1.25f

/** 截图判定：OK 手势保持 1.5 秒触发（2 秒太累，实测 1.5 秒够稳）。 */
internal const val OK_HOLD_MS = 1500L

/** 姿势抖动/丢帧的容忍时间：这段时间内再回到 OK，握持计时不清零。 */
private const val OK_TOLERANCE_MS = 400L

/** 连续多久没有 OK 姿势才重新上膛（不用等手掌完全张开，避免双手互相卡住）。 */
private const val OK_RELEASE_MS = 450L

/**
 * 监听 OK 手势（拇指食指贴合 + 食指弯曲 + 中指伸展），每次手势只回调一次。
 *
 * 每只手各自维护"握持中/已上膛"状态：两只手同时被追踪时，
 * 以前是 isOk 取并集、released 取交集，导致一只手放松就会卡住另一只手的手势。
 * 现在任何一只手独立完成握持就能触发。
 *
 * 注意：手部追踪只在 Full Space（Stage 已打开）有数据。
 */
@Composable
fun OkGestureDetector(
    onHoldProgress: ((Float) -> Unit)? = null,
    onTrigger: () -> Unit,
) {
    val hands = remember { SharedHandTracking.provider }
    val currentTrigger by rememberUpdatedState(onTrigger)
    val currentHold by rememberUpdatedState(onHoldProgress)

    DisposableEffect(Unit) {
        SharedHandTracking.acquire()
        onDispose { SharedHandTracking.release() }
    }

    LaunchedEffect(Unit) {
        // 每只手的独立状态：holdStart 是本次握持的起点，lastOk 是最后一次看到 OK 的时间
        class HandState {
            var holdStart = 0L
            var lastOk = 0L
            var armed = true
        }

        val states = mutableMapOf<String, HandState>()
        var lastLoggedState = -1
        var lastLog = 0L
        // 手部追踪丢失时 provider.latestData 会一直返回最后一帧旧姿态，
        // 必须检测数据是否还在更新，否则会拿着冻结姿态误判且手势永远无法恢复。
        var lastData: Any? = null
        var lastDataAt = 0L
        var staleLogged = false

        while (true) {
            val state = hands.supportState.value
            if (state != lastLoggedState) {
                lastLoggedState = state
                Log.i(TAG, "hand supportState=$state providerState=${hands.state}")
            }

            val now = System.currentTimeMillis()
            val data = hands.latestData
            if (data != lastData) {
                lastData = data
                lastDataAt = now
                staleLogged = false
            }
            if (now - lastDataAt > 600L) {
                if (!staleLogged) {
                    staleLogged = true
                    states.clear()
                    Log.i(TAG, "hand tracking stale (>600ms), gesture state reset")
                }
                currentHold?.invoke(0f)
                delay(30)
                continue
            }
            val tracked = listOfNotNull(
                data.right?.takeIf { it.isTracked() }?.let { "R" to it },
                data.left?.takeIf { it.isTracked() }?.let { "L" to it },
            )

            var triggered = false
            var bestProgress = 0f
            var bestLabel = "-"

            tracked.forEach { (key, hand) ->
                val m = measure(hand)
                val st = states.getOrPut(key) { HandState() }
                if (st.lastOk == 0L) st.lastOk = now - OK_RELEASE_MS - 1

                if (!m.isOk) {
                    // 短暂抖动不清零，真正断了才重置握持
                    if (st.holdStart != 0L && now - st.lastOk > OK_TOLERANCE_MS) {
                        st.holdStart = 0L
                    }
                    // OK 姿势消失一段时间就重新上膛（不需要手掌完全张开）
                    if (now - st.lastOk > OK_RELEASE_MS && !st.armed) {
                        st.armed = true
                        Log.i(TAG, "ok gesture $key re-armed")
                    }
                } else {
                    st.lastOk = now
                    if (st.armed) {
                        if (st.holdStart == 0L) st.holdStart = now
                        val held = now - st.holdStart
                        val progress = (held / OK_HOLD_MS.toFloat()).coerceIn(0f, 1f)
                        if (progress > bestProgress) {
                            bestProgress = progress
                            bestLabel = key
                        }
                        if (held >= OK_HOLD_MS) {
                            st.armed = false
                            st.holdStart = 0L
                            triggered = true
                            Log.i(TAG, "ok gesture $key triggered held=${held}ms")
                        }
                    }
                }
            }

            if (now - lastLog > 500 && tracked.isNotEmpty()) {
                lastLog = now
                val (key, hand) = tracked.maxByOrNull { measure(it.second).midRatio } ?: tracked[0]
                val m = measure(hand)
                val st = states[key]
                Log.i(
                    TAG,
                    "hands=${tracked.size} key=$key gap=${"%.3f".format(m.gap)} " +
                        "idx=${"%.3f".format(m.idx)} mid=${"%.3f".format(m.mid)} " +
                        "gap/p=${"%.3f".format(m.gapRatio)} mid/idx=${"%.2f".format(m.midRatio)} " +
                        "ok=${m.isOk} armed=${st?.armed} " +
                        "held=${if (st != null && st.holdStart != 0L) now - st.holdStart else 0}ms " +
                        "progress=${"%.2f".format(bestProgress)}($bestLabel)",
                )
            }

            currentHold?.invoke(bestProgress)
            if (triggered) currentTrigger()
            delay(30)
        }
    }
}

/** 单只手的判定指标。 */
private class HandMetrics(
    val gap: Float,
    val palm: Float,
    val idx: Float,
    val mid: Float,
    val isOk: Boolean,
) {
    val gapRatio: Float get() = gap / palm
    val midRatio: Float get() = mid / idx.coerceAtLeast(1e-4f)
}

/** 手未被追踪时所有关节都在原点，用"手腕到中指根有实际跨度"确认手在视野里。 */
private fun HandPose.isTracked(): Boolean {
    val wrist = this[HandJoint.Index.WRIST].position
    val middleBase = this[HandJoint.Index.MIDDLE_PROXIMAL].position
    val middleTip = this[HandJoint.Index.MIDDLE_TIP].position
    if (wrist.length() < 1e-3f) return false
    // 关节塌缩（全在手腕处）时说明只是占位数据，不是真的追踪到
    if ((middleBase - wrist).length() < 0.03f) return false
    if ((middleTip - wrist).length() < 0.03f) return false
    return true
}

/** 量一只手：拇指-食指间距、掌宽、食指/中指伸展长度，并给出是否 OK。 */
private fun measure(hand: HandPose): HandMetrics {
    val wrist = hand[HandJoint.Index.WRIST].position
    val gap = (hand[HandJoint.Index.THUMB_TIP].position - hand[HandJoint.Index.INDEX_TIP].position).length()
    val palm = (hand[HandJoint.Index.MIDDLE_PROXIMAL].position - wrist).length()
    val idx = (hand[HandJoint.Index.INDEX_TIP].position - wrist).length()
    val mid = (hand[HandJoint.Index.MIDDLE_TIP].position - wrist).length()
    val middleExtended = mid > OK_MIDDLE_EXTEND_RATIO * idx
    val isOk = gap < OK_GAP_RATIO * palm && idx < OK_CURL_RATIO * mid && middleExtended
    return HandMetrics(gap, palm, idx, mid, isOk)
}

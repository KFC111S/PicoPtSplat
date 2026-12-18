package com.jiarui.photosplat.data

import android.util.Log
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.eye.EyeTrackingProvider

private const val TAG = "EyeTracking"

/** 视线射线：origin 是眼睛位置，forward 是朝向单位向量（Stage/全局坐标）。 */
data class GazeRay(val origin: Vector3, val forward: Vector3)

/**
 * 眼动追踪数据通道（只负责取数据 + 降级，不做任何业务判定）。
 *
 * SDK 已在 `com.pico.spatial.tracking:tracking` 里提供 Kotlin 封装 [EyeTrackingProvider]，
 * 不需要 PXR_MotionTracking 的 WantEyeTrackingService/StartEyeTracking 那种 C API 调用。
 *
 * 眼动是**运行时权限**（com.picovr.permission.EYE_TRACKING），未授权/设备不支持/不在 Full Space 时
 * [gazeOrNull] 返回 null，调用方用 HMD 位姿兜底。
 */
class EyeGazeProvider {

    private var provider: EyeTrackingProvider? = null
    private var started = false
    private var lastFallbackLogged: Boolean? = null

    /** 当前是否走的是 HMD 兜底（供上层打日志/决定用哪条射线）。 */
    var usingFallback: Boolean = true
        private set

    /** 启动眼动数据源；返回 true 表示眼动可用。失败只打日志，不抛异常。 */
    fun start(): Boolean {
        if (started) return !usingFallback
        val instance = runCatching { EyeTrackingProvider() }.getOrElse {
            Log.w(TAG, "create provider failed: ${it.message}")
            return false
        }
        provider = instance
        val result = runCatching { instance.start() }.getOrElse {
            Log.w(TAG, "start failed: ${it.message}")
            return false
        }
        started = true
        updateSupport(instance)
        Log.i(TAG, "start result=$result support=${instance.supportState} state=${instance.state}")
        if (usingFallback) {
            Log.i(TAG, "Fallback to HMD")
        } else {
            Log.i(TAG, "Service Started")
        }
        lastFallbackLogged = usingFallback
        return !usingFallback
    }

    /**
     * 取当前视线。返回 null 表示不可用（未授权/不支持/数据无效），
     * 调用方应回退到 `hmd.latestData.hmdPose`。
     */
    fun gazeOrNull(): GazeRay? {
        val instance = provider ?: return null
        if (!started) return null
        updateSupport(instance)
        if (usingFallback) return null

        val pose = runCatching { instance.latestData.eyePose }.getOrElse {
            Log.w(TAG, "read latestData failed: ${it.message}")
            return null
        }
        // 无效帧：位置全 0 说明还没真正开始出数据
        if (pose.position == Vector3.ZERO) return null
        val forward = runCatching {
            pose.rotation.rotateVector(Vector3(0f, 0f, -1f))
        }.getOrNull() ?: return null
        if (forward == Vector3.ZERO) return null
        return GazeRay(pose.position, forward)
    }

    fun stop() {
        runCatching { provider?.stop() }
        provider = null
        started = false
        usingFallback = true
        Log.i(TAG, "stopped")
    }

    /** 支持状态变了就记一条日志（避免每帧刷屏）。 */
    private fun updateSupport(instance: EyeTrackingProvider) {
        val supported = instance.supportState == DataProvider.SupportState.SUPPORTED
        usingFallback = !supported
        if (lastFallbackLogged != usingFallback) {
            if (usingFallback) {
                Log.i(TAG, "Fallback to HMD (support=${instance.supportState})")
            } else {
                Log.i(TAG, "Service Started")
            }
            lastFallbackLogged = usingFallback
        }
    }
}

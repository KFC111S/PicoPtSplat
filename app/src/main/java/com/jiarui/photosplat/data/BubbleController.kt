package com.jiarui.photosplat.data

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 气泡 UI 需要的全部状态，只读暴露给 Compose。 */
data class BubbleUiState(
    val visible: Boolean = false,
    val bitmap: Bitmap? = null,
    val phase: String = "",
    val generating: Boolean = false,
)

/**
 * 浏览器截图气泡的逻辑层。
 *
 * UI（AMBIENT Stage 里的 AttachmentPanel）只读 [state]、只调 [onGenerateClicked]，
 * 不持有任何业务逻辑。浏览器页面截图后调 [show]。
 */
object BubbleController {
    var state by mutableStateOf(BubbleUiState())
        private set

    /** 交给 UploadPage 的待处理图片路径；UploadPage 消费后清空。 */
    var pendingImagePath: String? = null
        private set

    /** 每次有新截图写入就自增，UploadPage 靠它触发加载（窗口已存在时也能刷新）。 */
    var pendingRevision by mutableIntStateOf(0)
        private set

    /**
     * 浏览器窗口的坐标空间锚点（位于窗口右边缘中点），由 BrowserPage 注册。
     * 气泡据此贴在窗口右侧；窗口关闭时必须清空，否则会指向已销毁的实体。
     */
    var browserWindowRoot: Entity? = null
        private set

    fun setBrowserWindowRoot(root: Entity) {
        browserWindowRoot = root
    }

    fun clearBrowserWindowRoot() {
        browserWindowRoot = null
    }

    /**
     * 「炸开」动画的起始时间（毫秒）。非空表示正在播放爆炸动画：
     * 这期间气泡实体必须保持 enabled，动画播完由 [endBurst] 收尾。
     */
    var burstStartMs: Long? by mutableStateOf(null)
        private set

    fun show(bitmap: Bitmap) {
        state = BubbleUiState(visible = true, bitmap = bitmap)
        burstStartMs = null
    }

    fun startBurst() {
        if (burstStartMs == null) burstStartMs = System.currentTimeMillis()
    }

    /** 炸开动画结束：清掉 burst 标记并真正隐藏气泡（原来的 state = BubbleUiState()）。 */
    fun endBurst() {
        if (burstStartMs == null) return
        burstStartMs = null
        state = BubbleUiState()
    }

    fun dismiss() {
        state = state.copy(visible = false, generating = false, phase = "")
    }

    fun consumePendingImage(): String? = pendingImagePath?.also { pendingImagePath = null }

    /**
     * 点「生成」：把截图落到私有目录 -> 打开生成窗口。
     * 只做本地准备，网络重建交给 UploadPage 里的既有流程。
     */
    fun onGenerateClicked(scope: CoroutineScope, context: Context, navigator: SpatialNavigator) {
        // 炸开动画期间忽略重复点击
        if (state.generating || burstStartMs != null) return
        val bitmap = state.bitmap ?: return
        state = state.copy(generating = true, phase = "准备图片…")
        // 点击瞬间起播动画：实体保持 enabled，由 Main.kt 的渲染循环按进度缩放/淡出
        startBurst()

        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.filesDir, "uploads").apply { mkdirs() }
                    val file = File(dir, "bubble_${System.currentTimeMillis()}.jpg")
                    file.outputStream().use { out ->
                        // 中间落盘也用最高质量，避免上传前再压一次
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
                    }
                    file
                }.getOrNull()
            }

            if (saved == null) {
                android.util.Log.e("PhotoSplat", "bubble save image failed")
                state = state.copy(generating = false, phase = "保存图片失败")
                return@launch
            }

            android.util.Log.i("PhotoSplat", "bubble image saved: ${saved.absolutePath}")
            pendingImagePath = saved.absolutePath
            pendingRevision++
            // 图片保存已经完成；让炸开动画先播完再弹上传窗口，避免窗口抢戏
            delay(220)
            endBurst()

            // 之前进模型时被我们藏起来的窗口（画廊/浏览器等）在这里恢复，
            // 否则用户离开模型后可能一个窗口都不剩
            SpaceMode.takeHidden().forEach { id ->
                val restored = runCatching { navigator.restoreWindowContainer(id) }.getOrElse { false }
                if (!restored) runCatching { navigator.openWindowContainer(id, null, null) }
                android.util.Log.i("PhotoSplat", "bubble restore window $id = $restored")
            }

            navigator.openWindowContainer(SplatCatalog.UPLOAD_CONTAINER_ID, "upload", null)
        }
    }
}

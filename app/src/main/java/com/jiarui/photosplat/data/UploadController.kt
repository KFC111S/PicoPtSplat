package com.jiarui.photosplat.data

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 生成窗口的状态管理层。
 *
 * UI（UploadPage）只读这里的 state、只调 startStyling()；
 * 真正的图片处理交给 [ImageToImageRepository]，协程与异常处理全部在这里。
 */
class UploadController {

    var isStyling by mutableStateOf(false)
        private set

    var stylingError by mutableStateOf<String?>(null)
        private set

    /** 风格化完成后的结果，供 UI 展示。 */
    var styledBitmap by mutableStateOf<Bitmap?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 点「生成」时调用：后台跑风格化，期间 isStyling 为 true；完成后回调结果。 */
    fun startStyling(source: Bitmap?, prompt: String, onSuccess: ((Bitmap) -> Unit)? = null) {
        if (isStyling) return
        if (source == null) {
            stylingError = "请先选择照片或用最新截图"
            return
        }
        stylingError = null
        isStyling = true
        scope.launch {
            try {
                val result = ImageToImageRepository.generateStyle(source, prompt)
                styledBitmap = result
                onSuccess?.invoke(result)
            } catch (e: Exception) {
                stylingError = e.message ?: "风格化失败，请重试"
            } finally {
                isStyling = false
            }
        }
    }
}

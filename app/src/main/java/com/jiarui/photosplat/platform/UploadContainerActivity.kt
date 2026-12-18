package com.jiarui.photosplat.platform

import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import com.pico.spatial.ui.platform.stub.SpatialStubActivity

private const val TAG = "PhotoSplat"

/** "Upload" 窗口容器的宿主 Activity。 */
class UploadContainerActivity : SpatialStubActivity() {

    companion object {
        /** 当前存活的实例：Compose 里的 LocalContext 转不成 Activity 时用它兜底。 */
        @Volatile
        var current: UploadContainerActivity? = null
            private set
    }

    // 用 Activity Result API，不再依赖 onActivityResult 回传：
    // Spatial 窗口里 LocalContext 常常不是 Activity，startActivityForResult 会静默失败。
    private val pickDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            Log.i(TAG, "pick image result=$uri")
            if (uri != null) UploadPicker.set(uri)
        }

    override fun onResume() {
        super.onResume()
        current = this
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    /** 打开系统相册。ACTION_OPEN_DOCUMENT 在部分 PICO 版本上没有 DocumentsUI，会降级到 GET_CONTENT。 */
    fun openImagePicker() {
        try {
            pickDocument.launch(arrayOf("image/*"))
            return
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "OpenDocument unavailable: ${e.message}; fallback to GET_CONTENT")
        }
        try {
            startActivityForResult(
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                },
                UploadPicker.REQUEST_CODE,
            )
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "no image picker available: ${e.message}")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UploadPicker.REQUEST_CODE && resultCode == RESULT_OK) {
            UploadPicker.set(data?.data)
        }
    }
}

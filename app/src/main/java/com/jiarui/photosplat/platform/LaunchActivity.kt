package com.jiarui.photosplat.platform

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.jiarui.photosplat.data.ApiConfig
import com.jiarui.photosplat.data.SfxPlayer
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

private const val TAG = "EyeTracking"
private const val REQ_EYE_TRACKING = 1001

/** 眼动追踪运行时权限：包级权限，在入口 Activity 申请一次即可。 */
internal const val PERM_EYE_TRACKING = "com.picovr.permission.EYE_TRACKING"

class LaunchActivity : SpatialLaunchActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 服务地址统一在启动时注入：不传则用本地默认值；上云后 adb --es serverUrl 覆盖，无需改代码。
        ApiConfig.configureFromIntent(intent.getStringExtra("serverUrl"))
        // 音效池跟进程走：模型 Stage 里的拾取/展开也要出声，不能只靠气泡 Stage 初始化
        SfxPlayer.init(this)
        val granted = ContextCompat.checkSelfPermission(this, PERM_EYE_TRACKING) ==
            PackageManager.PERMISSION_GRANTED
        Log.i(TAG, "eye tracking permission granted=$granted")
        if (!granted) {
            Log.i(TAG, "requesting $PERM_EYE_TRACKING")
            ActivityCompat.requestPermissions(this, arrayOf(PERM_EYE_TRACKING), REQ_EYE_TRACKING)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_EYE_TRACKING) {
            val ok = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            Log.i(TAG, "eye tracking permission result granted=$ok ${permissions.joinToString()}")
        }
    }
}

package com.jiarui.photosplat.platform

import android.view.KeyEvent
import com.pico.spatial.ui.platform.stub.SpatialStubActivity

/** "Browser" 窗口容器的宿主 Activity。 */
class BrowserContainerActivity : SpatialStubActivity() {
    /** 电脑/模拟器上按 Y 键等同 OK 手势截图。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            event.keyCode == KeyEvent.KEYCODE_Y &&
            KeyShortcut.triggerScreenshot()
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

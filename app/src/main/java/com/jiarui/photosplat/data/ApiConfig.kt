package com.jiarui.photosplat.data

import android.util.Log
import com.jiarui.photosplat.BuildConfig

private const val TAG = "PhotoSplat"

/**
 * 后端服务地址的唯一配置源。所有网络请求都必须从这里取地址，不要再写死 IP。
 *
 * 两种切换服务器的方式（上云时都不用改业务代码）：
 *   1) 改下面 DEFAULT_BASE_URL 一个常量，重新编译；
 *   2) 启动时用 adb 传 extra，运行时覆盖，无需重新编译：
 *      adb shell am start -n com.jiarui.photosplat/.platform.LaunchActivity \
 *          --es serverUrl http://<服务器IP>:8765
 *
 * 传进来的地址会自动去掉结尾的 '/'，保证和 '/v1/...' 路径拼接正常。
 */
object ApiConfig {
    // 由 Gradle 从 local.properties 的 photosplat.baseUrl 注入（不入库）；未配置时回退到本地内网地址
    const val DEFAULT_BASE_URL = BuildConfig.API_BASE_URL

    // 后台线程（SharpClient 的 IO 调度）会读它，主线程启动时写，用 @Volatile 保证可见性。
    @Volatile
    private var currentBaseUrl: String = DEFAULT_BASE_URL

    val baseUrl: String get() = currentBaseUrl

    /** 由 LaunchActivity 在启动时调用；空或空白则保持默认。 */
    fun configureFromIntent(url: String?) {
        if (url.isNullOrBlank()) return
        val normalized = url.trim().trimEnd('/')
        currentBaseUrl = normalized
        Log.i(TAG, "ApiConfig baseUrl=$currentBaseUrl")
    }

    /** 拼接完整 URL；[path] 以 '/' 开头。 */
    fun fullUrl(path: String): String = baseUrl + path
}

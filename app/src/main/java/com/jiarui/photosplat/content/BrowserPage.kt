package com.jiarui.photosplat.content

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaActionSound
import android.util.Base64
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jiarui.photosplat.data.BubbleController
import com.jiarui.photosplat.data.ModelSelection
import com.jiarui.photosplat.data.SpaceMode
import com.jiarui.photosplat.platform.exitToSharedSpace
import com.jiarui.photosplat.platform.KeyShortcut
import com.jiarui.photosplat.platform.isEmulatorDevice
import com.jiarui.photosplat.platform.captureWindow
import com.jiarui.photosplat.platform.saveCapture
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "PhotoSplat"

/** 桌面 Chrome UA：不加这个 B 站会把 WebView 当手机，跳 m.bilibili.com 移动版。 */
/** 与 PICO 系统浏览器（PicoBrowser）一致的桌面 UA，B 站会按 PC 版渲染。 */
private const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64; swan OS6.3.1 like Quest) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) PicoBrowser/5.0.0 Chrome/138.0.7204.55 VR Safari/537.36  OculusBrowser/7.0"

/**
 * 从"真正在播且可见"的 <video> 取当前帧为 JPEG dataURL（纯视频画面，无弹幕/网页 UI）。
 *
 * 必须同时满足：正在播放（!paused）、可见（在视口内且有实际尺寸）。
 * 否则返回空串，让调用方降级成整窗截图——避免 B 站首页那些隐藏/自动播放的预览视频
 * 被误当成"当前画面"截下来。
 */
private const val JS_VIDEO_FRAME = """
(function(){
  var vw = window.innerWidth, vh = window.innerHeight;
  // 注意：暂停的视频也要能截，不能过滤 paused；
  // 只过滤掉没有可用画面（videoWidth/Height=0）或不在视口内的预览卡片。
  var vids = [].slice.call(document.querySelectorAll('video')).filter(function(v){
    if (!(v.videoWidth > 0 && v.videoHeight > 0)) { return false; }
    var r = v.getBoundingClientRect();
    if (!(r.height > 0 && r.width > 0)) { return false; }
    // 必须和视口有交集，且面积不能小到只是卡片预览
    var overlapW = Math.min(r.right, vw) - Math.max(r.left, 0);
    var overlapH = Math.min(r.bottom, vh) - Math.max(r.top, 0);
    if (overlapW <= 0 || overlapH <= 0) { return false; }
    return overlapW * overlapH > 0.15 * vw * vh;
  });
  if (!vids.length) { return ''; }
  // 正在播放的优先；暂停/结束的视频作为候选，仍有有效画面
  vids.sort(function(a, b){
    var pa = (a.paused || a.ended) ? 0 : 1, pb = (b.paused || b.ended) ? 0 : 1;
    if (pa !== pb) { return pb - pa; }
    return b.videoWidth * b.videoHeight - a.videoWidth * a.videoHeight;
  });
  var v = vids[0];
  var c = document.createElement('canvas');
  c.width = v.videoWidth; c.height = v.videoHeight;
  var ctx = c.getContext('2d');
  ctx.drawImage(v, 0, 0, c.width, c.height);
  try { return c.toDataURL('image/jpeg', 0.92); } catch (e) { return ''; }
})()
"""

/** 浏览器窗口：网页可正常播视频，OK 手势截取视频帧。 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserPage(bundle: android.os.Bundle? = null) {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val shutter = remember { MediaActionSound() }
    val scope = rememberCoroutineScope()

    var url by remember {
        mutableStateOf(bundle?.getString("browserUrl") ?: "https://www.bilibili.com")
    }
    var input by remember { mutableStateOf(url) }
    var status by remember { mutableStateOf("OK 手势保持两秒截图") }
    // OK 长按进度（0..1）：2 秒的保持需要可见反馈
    var holdProgress by remember { mutableFloatStateOf(0f) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var triedDesktop by remember { mutableStateOf(false) }

    var shot by remember { mutableStateOf<Bitmap?>(null) }
    var shotTick by remember { mutableIntStateOf(0) }
    var shotScale by remember { mutableFloatStateOf(0.6f) }
    var shotAlpha by remember { mutableFloatStateOf(0f) }
    var flash by remember { mutableFloatStateOf(0f) }
    // 快门反馈的时间戳：触发瞬间就闪，不等 PNG 编码落盘
    var flashAt by remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        SpaceMode.onBrowserOpened()
        onDispose {
            shutter.release()
            // 模型 Stage 打开时会主动 close 浏览器窗口（hideOtherWindows）。
            // 这时 onDispose 不能再把应用踢回共享空间，否则刚打开的 ModelStage 会被立刻关掉，
            // 表现就是“截图生成后直接闪退回桌面”。
            if (ModelSelection.stageOpen) return@onDispose
            SpaceMode.onBrowserClosed()
            if (SpaceMode.gestureMode) {
                SpaceMode.exit()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                    // 关掉浏览器用的空白 Stage 后回到共享空间，系统 UI 才会回来
                    navigator.exitToSharedSpace(context)
                }
            }
        }
    }

    // 窗口关闭时清掉坐标锚点，避免气泡 Stage 拿到已销毁的实体
    DisposableEffect(Unit) {
        onDispose { BubbleController.clearBrowserWindowRoot() }
    }

    fun fallbackCapture(activity: android.app.Activity, view: WebView?, onDone: (Bitmap) -> Unit) {
        val crop = view?.let {
            if (it.width <= 0 || it.height <= 0) return@let null
            val loc = IntArray(2)
            it.getLocationOnScreen(loc)
            android.graphics.Rect(loc[0], loc[1], loc[0] + it.width, loc[1] + it.height)
        }
        captureWindow(activity, crop, view) { result ->
            when {
                result == null -> status = "截图失败"
                else -> onDone(result.bitmap)
            }
        }
    }

    // 截图涉及解码 + PNG 压缩 + 写图库，全部放 IO 线程，避免主线程 ANR。
    fun submit(activity: android.app.Activity, bitmap: Bitmap, source: String) {
        // 先出画面/气泡，PNG 编码和写图库放后台：1080p 编码要几百毫秒，
        // 之前放在前面导致"手势到点了还要卡一秒才截图"。
        shot = bitmap
        shotTick += 1
        BubbleController.show(bitmap)
        Log.i(TAG, "Bubble shown: ${BubbleController.state.visible}")
        scope.launch {
            val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                saveCapture(activity, bitmap)
            }
            status = file?.let { "OK · 已截图 ${it.name}（$source）" } ?: "OK · 已截图（$source）"
            Log.i(TAG, "ok-gesture captured source=$source path=${file?.absolutePath}")
        }
    }

    fun takePhoto() {
        val activity = context.findActivity()
        if (activity == null) {
            status = "截图失败：找不到窗口"
            return
        }
        // 只有浏览器窗口当前获得焦点时才响应 OK 手势截图；
        // 否则在生成窗口/其它窗口操作时也会误触发截图。
        if (!activity.hasWindowFocus()) {
            Log.i(TAG, "skip capture: browser window not focused")
            return
        }
        // 快门音 + 闪白立刻发生，让手势到点的反馈是即时的
        shutter.play(MediaActionSound.SHUTTER_CLICK)
        flashAt = System.currentTimeMillis()

        val view = webView
        if (view == null) {
            fallbackCapture(activity, null) { submit(activity, it, "窗口") }
            return
        }
        view.evaluateJavascript(JS_VIDEO_FRAME) { raw ->
            val data = raw?.trim()?.removeSurrounding("\"")?.replace("\\/", "/")
            if (data.isNullOrEmpty() || !data.startsWith("data:image")) {
                Log.i(TAG, "no video frame, fallback window capture")
                fallbackCapture(activity, view) { submit(activity, it, "窗口") }
                return@evaluateJavascript
            }
            scope.launch {
                val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val bytes = Base64.decode(data.substringAfter("base64,", ""), Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.getOrNull()
                }
                if (bitmap != null) {
                    submit(activity, bitmap, "视频帧")
                } else {
                    fallbackCapture(activity, view) { submit(activity, it, "窗口") }
                }
            }
        }
    }

    // 键盘 Y / 页面「截图」按钮：与 OK 手势走同一条截图流程
    DisposableEffect(Unit) {
        val callback = { takePhoto() }
        KeyShortcut.onScreenshot = callback
        onDispose {
            if (KeyShortcut.onScreenshot === callback) KeyShortcut.onScreenshot = null
        }
    }

    LaunchedEffect(Unit) {
        // 最初版本是创建即加载，这时才是 PC 版页面
        delay(300)
        Log.i(TAG, "initial load $url")
        webView?.loadUrl(url)
    }

    LaunchedEffect(Unit) {
        while (true) {
            Log.i(TAG, "page now url=${webView?.url} title=${webView?.title}")
            webView?.evaluateJavascript(
                "(function(){var ua=navigator.userAgentData;return 'ua='+navigator.userAgent.slice(0,30)+' mobile='+(ua?ua.mobile:'?')+' touch='+navigator.maxTouchPoints;})()",
            ) { raw -> Log.i(TAG, "client: $raw") }
            webView?.evaluateJavascript(
                "(function(){var b=document.body?document.body.innerText:'';" +
                    "return 'title='+document.title+' body='+b.replace(/\\s+/g,' ').slice(0,120);})()",
            ) { raw -> Log.i(TAG, "pagebody: $raw") }
            webView?.evaluateJavascript(
                "(function(){var v=document.querySelector('video');" +
                    "if(!v)return 'none';" +
                    "return 'rs='+v.readyState+' t='+v.currentTime.toFixed(1)+' paused='+v.paused+" +
                    "' err='+(v.error?v.error.code:0)+' size='+v.videoWidth+'x'+v.videoHeight;})()",
            ) { raw -> Log.i(TAG, "video state: $raw") }
            delay(3000)
        }
    }

    OkGestureDetector(
        onHoldProgress = { progress ->
            holdProgress = progress
            if (progress > 0f) status = "OK 手势保持两秒截图"
        },
        onTrigger = { takePhoto() },
    )

    // 闪白单独驱动：与截图内容无关，触发即闪
    LaunchedEffect(flashAt) {
        if (flashAt == 0L) return@LaunchedEffect
        val t0 = System.currentTimeMillis()
        flash = 0.55f
        while (flash > 0.01f) {
            val elapsed = (System.currentTimeMillis() - t0).toFloat()
            flash = (0.55f * (1f - elapsed / 180f)).coerceAtLeast(0f)
            delay(16)
        }
    }

    LaunchedEffect(shotTick) {
        if (shotTick == 0) return@LaunchedEffect
        shotScale = 0.6f
        shotAlpha = 0f
        val frames = 60
        for (i in 1..frames) {
            val elapsed = (i / frames.toFloat()) * 900f
            shotScale = when {
                elapsed < 140f -> 0.6f + (elapsed / 140f) * 0.45f
                elapsed < 220f -> 1.05f - ((elapsed - 140f) / 80f) * 0.05f
                else -> 1f
            }
            shotAlpha = when {
                elapsed < 120f -> elapsed / 120f
                elapsed < 700f -> 1f
                else -> (1f - (elapsed - 700f) / 200f).coerceAtLeast(0f)
            }
            if (elapsed >= 900f) break
            delay(15)
        }
        shotAlpha = 0f
        shot = null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().background(Color(0xFF111114))) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                    modifier = Modifier
                        .weight(1f)
                        .background(Color(0xFF26262C), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
                Button(onClick = { Log.i(TAG, "click back"); webView?.goBack() }) { Text("←", fontSize = 20.sp) }
                Button(onClick = { Log.i(TAG, "click forward"); webView?.goForward() }) { Text("→", fontSize = 20.sp) }
                Button(onClick = { Log.i(TAG, "click reload"); webView?.reload() }) { Text("刷新", fontSize = 18.sp) }
                // 仅模拟器显示调试按钮；头显上界面保持原样
                if (isEmulatorDevice()) {
                    Button(onClick = { Log.i(TAG, "click shot"); takePhoto() }) { Text("截图(Y)", fontSize = 18.sp) }
                }
                Button(onClick = {
                    Log.i(TAG, "click open -> $input")
                    url = input
                    // 只在点击时加载，避免重组触发重载打断视频
                    webView?.loadUrl(input)
                }) { Text("打开", fontSize = 18.sp) }
                Button(onClick = { Log.i(TAG, "click close"); navigator.closeWindowContainer() }) { Text("关闭", fontSize = 18.sp) }
            }

            // 常用站点快捷入口，免得在头显里打字
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(
                    "B站" to "https://www.bilibili.com",
                    "百度" to "https://www.baidu.com",
                    "微博" to "https://m.weibo.cn",
                ).forEach { (label, link) ->
                    Button(onClick = {
                        Log.i(TAG, "nav click $label -> $link")
                        input = link
                        url = link
                        webView?.loadUrl(link)
                    }) { Text(label, fontSize = 16.sp) }
                }
                Button(onClick = {
                    Log.i(TAG, "nav click home")
                    input = "https://www.bilibili.com"
                    url = input
                    webView?.apply {
                        loadUrl(input)
                        Log.i(TAG, "loadUrl home, current=$url")
                    }
                }) { Text("首页", fontSize = 16.sp) }
            }

            Text(
                // 保持期间显示秒数，用户知道还要按多久
                if (holdProgress > 0.02f) {
                    "保持中… " + "%.1f".format(holdProgress * (OK_HOLD_MS / 1000f)) + "s / " +
                        "%.1f".format(OK_HOLD_MS / 1000f) + "s"
                } else {
                    status
                },
                fontSize = 16.sp,
                color = Color(0xFF8CE0A0),
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.userAgentString = DESKTOP_UA
                        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                            this,
                            "try{" +
                                "Object.defineProperty(navigator,'platform',{get:function(){return 'Linux x86_64';}});" +
                                "Object.defineProperty(navigator,'maxTouchPoints',{get:function(){return 0;}});" +
                                "Object.defineProperty(navigator,'userAgentData',{get:function(){return {mobile:false,platform:'Linux',brands:[{brand:'Chromium',version:'138'}]};}});" +
                                "}catch(e){}",
                            setOf("*"),
                        )
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: android.webkit.WebResourceRequest,
                            ): Boolean {
                                val link = request.url.toString()
                                // B 站会尝试唤起自家 App，WebView 打不开这些 scheme
                                if (!link.startsWith("http")) {
                                    Log.i(TAG, "blocked scheme: ${link.take(60)}")
                                    return true
                                }
                                return false
                            }

                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: android.webkit.WebResourceRequest,
                            ): android.webkit.WebResourceResponse? {
                                // 主文档用桌面请求头自己抓：B 站会按移动端请求头 302 到 m 站，
                                // 用自己的请求头（无 wv / 无移动 client hints）才拿得到 PC 版 HTML。
                                val url = request.url
                                if (!request.isForMainFrame || request.method != "GET") return null
                                if (!url.host.orEmpty().endsWith("bilibili.com")) return null
                                val html = fetchDesktop(url.toString())
                                    ?: return null
                                Log.i(TAG, "served desktop html: ${url} bytes=${html.size}")
                                return android.webkit.WebResourceResponse(
                                    "text/html",
                                    "utf-8",
                                    java.io.ByteArrayInputStream(html),
                                )
                            }

                            override fun onPageStarted(view: WebView, pageUrl: String, favicon: android.graphics.Bitmap?) {
                                Log.i(TAG, "page started: $pageUrl")
                            }

                            override fun onPageFinished(view: WebView, pageUrl: String) {
                                // 地址栏跟随当前页面，方便知道自己在哪
                                input = pageUrl
                                Log.i(TAG, "page finished: $pageUrl")
                                // 被脚本跳到 m 站时，强制回 www 再试一次（每个页面只试一次）
                                if (pageUrl.contains("://m.bilibili.com") && !triedDesktop) {
                                    triedDesktop = true
                                    val desktop = pageUrl.replace("://m.bilibili.com", "://www.bilibili.com")
                                    Log.i(TAG, "retry desktop: $desktop")
                                    view.loadUrl(desktop)
                                }
                            }
                        }
                        // 不在这里 loadUrl：等窗口完成 resume 后再加载，避免播放器在
                        // 空间切换的暂停/恢复过程中初始化失败（时好时坏的根因）。
                        webView = this
                    }
                },
            )
        }

        shot?.let { bitmap ->
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.62f)
                    .graphicsLayer {
                        scaleX = shotScale
                        scaleY = shotScale
                        alpha = shotAlpha
                    }
                    .clip(RoundedCornerShape(18.dp)),
            )
        }

        if (flash > 0.01f) {
            Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = flash)))
        }

        // 1dp 的 SpatialView 只为拿到窗口的坐标空间。锚点贴在右边缘中点：
        // 气泡据此贴在窗口右侧，不必假设窗口宽度（用户拉宽/缩窄都不影响）。
        SpatialView(
            modifier = Modifier.size(1.dp).align(Alignment.CenterEnd),
            initial = { content, _ ->
                val root = Entity()
                content.addEntity(root)
                BubbleController.setBrowserWindowRoot(root)
            },
        )
    }
}

/** 用桌面请求头抓取页面 HTML，绕过 B 站对移动 WebView 的 302。 */
private fun fetchDesktop(url: String): ByteArray? {
    return runCatching {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 12000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", DESKTOP_UA)
            setRequestProperty(
                "Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            )
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "identity")
        }
        val cookies = android.webkit.CookieManager.getInstance().getCookie(url)
        if (!cookies.isNullOrEmpty()) conn.setRequestProperty("Cookie", cookies)
        if (conn.responseCode >= 400) {
            Log.w(TAG, "fetchDesktop http ${conn.responseCode} $url")
            return null
        }
        // 把服务端下发的 cookie 回灌，脚本才有完整的会话
        conn.headerFields["Set-Cookie"]?.forEach { raw ->
            val pair = raw.substringBefore(";")
            if (pair.contains("=")) android.webkit.CookieManager.getInstance().setCookie(url, pair)
        }
        android.webkit.CookieManager.getInstance().flush()
        var bytes = conn.inputStream.use { it.readBytes() }
        if (conn.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
            bytes = java.util.zip.GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
        }
        bytes
    }.onFailure { Log.e(TAG, "fetchDesktop failed: $url", it) }.getOrNull()
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is android.content.ContextWrapper) {
        if (ctx is android.app.Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

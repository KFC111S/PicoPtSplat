package com.jiarui.photosplat.content

import android.app.Activity
import android.graphics.BitmapFactory
import android.util.Log
import android.os.Bundle
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiarui.photosplat.data.AppAnchor
import com.jiarui.photosplat.data.ModelSelection
import com.jiarui.photosplat.data.SplatCatalog
import com.jiarui.photosplat.data.SplatModel
import com.jiarui.photosplat.platform.exitToSharedSpace
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "PhotoSplat"

/** 默认窗口容器 id（与 AndroidManifest 里 pico.spatial.windowcontainer.id 一致）。 */
private const val GALLERY_CONTAINER_ID = "YourPlanarWindowContainer"

/**
 * 收起画廊窗口，同时兼作 Stage 是否真的打开的探针：
 * SDK 在"没有 Stage 打开"时 minimize 会返回 false，
 * 所以不能像以前那样用无参 minimizeWindowContainer()（那会把画廊自己收掉）。
 */
private fun hideGallery(navigator: SpatialNavigator): Boolean =
    runCatching { navigator.minimizeWindowContainer(GALLERY_CONTAINER_ID) }.getOrDefault(false)

/** 默认空间窗口：模型画廊。 */
@Composable
fun GalleryPage() {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val colors = PicoTheme.colorScheme
    val scope = rememberCoroutineScope()

    // 调试入口：adb shell am start ... -e autoOpen tree 直接进入模型 Stage，无需在头显里点击。
    val autoOpen = remember {
        (context as? Activity)?.intent?.getStringExtra(SplatCatalog.EXTRA_AUTO_OPEN)
    }
    LaunchedEffect(autoOpen) {
        val model = SplatCatalog.byId(autoOpen) ?: return@LaunchedEffect
        delay(1200)
        val bundle = Bundle().apply { putString(SplatCatalog.KEY_MODEL_ID, model.id) }
        ModelSelection.select(bundle)
        navigator.openStage(SplatCatalog.STAGE_ID, StageStyle.Mixed, bundle)
        // 画廊窗口会挡住 Stage 里的照片卡片，先最小化；退出 Stage 时恢复
        navigator.minimizeWindowContainer()
    }


    // 调试入口：-e autoOpenPath <本地 ply 绝对路径> 直接打开某个生成模型
    val autoPath = remember {
        (context as? Activity)?.intent?.getStringExtra("autoOpenPath")
    }
    LaunchedEffect(autoPath) {
        if (autoPath.isNullOrBlank()) return@LaunchedEffect
        delay(1200)
        val bundle = Bundle().apply {
            putString("modelPath", autoPath)
            putString("modelTitle", "我的重建")
        }
        ModelSelection.select(bundle)
        navigator.openStage(SplatCatalog.STAGE_ID, StageStyle.Mixed, bundle)
    }

    // 调试入口：-e autoOpenBrowser true 直接打开浏览器窗口
    val autoBrowser = remember {
        (context as? Activity)?.intent?.getBooleanExtra("autoOpenBrowser", false) ?: false
    }
    LaunchedEffect(autoBrowser) {
        if (!autoBrowser) return@LaunchedEffect
        delay(600)
        navigator.openStage(SplatCatalog.AMBIENT_STAGE_ID, StageStyle.Mixed)
        com.jiarui.photosplat.data.SpaceMode.enter()
        delay(1500)
        val debugUrl = (context as? Activity)?.intent?.getStringExtra("browserUrl")
        val args = Bundle().apply { debugUrl?.let { putString("browserUrl", it) } }
        navigator.openWindowContainer(SplatCatalog.BROWSER_CONTAINER_ID, "browser", args)
    }

    // 调试入口：-e autoPickup true 打开模型后自动播一遍"捏合→粒子→展开"
    val autoPickup = remember {
        (context as? Activity)?.intent?.getBooleanExtra("autoPickup", false) ?: false
    }
    LaunchedEffect(autoPickup) {
        if (!autoPickup) return@LaunchedEffect
        com.jiarui.photosplat.data.DebugFlags.autoPickup = true
    }

    // 本地生成的作品：画廊窗口常驻，定时扫描以免生成后不刷新
    var generated by remember { mutableStateOf(emptyList<SplatModel>()) }
    // 待删除确认的模型（非空时弹出确认遮罩）
    var pendingDelete by remember { mutableStateOf<SplatModel?>(null) }
    // 轻提示（例如：该模型正在查看中，无法删除）
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            // 扫描失败（文件读写冲突等）不能把循环打断，否则列表会永久停在空/旧值
            runCatching { SplatCatalog.generatedModels(context) }
                .onSuccess { generated = it }
                .onFailure { Log.w("PhotoSplat", "scan generated models failed: ${it.message}") }
            delay(3000)
        }
    }

    fun openModel(model: SplatModel) {
        val bundle = Bundle().apply {
            if (model.fromStorage) {
                putString("modelPath", model.assetPath)
                putString("modelTitle", model.title)
            } else {
                putString(SplatCatalog.KEY_MODEL_ID, model.id)
            }
        }
        // 只改选择状态，不碰音效：跳转失败也不会被播放逻辑带崩
        Log.i(TAG, "openModel click id=${model.id} storage=${model.fromStorage} stageOpen=${ModelSelection.stageOpen}")
        ModelSelection.select(bundle)
        scope.launch {
            Log.i(TAG, "openModel coroutine start")
            // stageOpen 只是我们自己的标志：Stage 被系统关掉时内容不一定 dispose，会残留 true。
            // 用"能不能收起画廊窗口"探测 Stage 是否真的在，不信标志。
            var stageReady = false
            if (ModelSelection.stageOpen) {
                stageReady = hideGallery(navigator)
                Log.i(TAG, "probe existing stage: hideGallery=$stageReady")
            }
            if (!stageReady) {
                // 浏览器开着时可能残留着 AmbientStage（即使 stageOpen 标记为 false）。
                // 直接 openStage(ModelStage) 会被 SDK 放行成两个 Stage 并存，
                // 随后 SDK 报 "find stage onCreated > 1" 把 ModelStage 关掉（看起来像闪退）。
                // 所以先关掉当前任何 Stage，再打开新的模型 Stage。
                runCatching { navigator.closeStage() }
                    .onFailure { Log.w(TAG, "pre-close stage failed: ${it.message}") }
                delay(250)
                Log.i(TAG, "calling openStage id=${SplatCatalog.STAGE_ID}")
                val first = runCatching {
                    navigator.openStage(SplatCatalog.STAGE_ID, StageStyle.Mixed, bundle)
                }
                first.onFailure { Log.e(TAG, "openStage threw", it) }
                if (first.isFailure) {
                    notice = "打开模型失败：${first.exceptionOrNull()?.message}"
                    return@launch
                }
                var result = first.getOrNull()
                Log.i(TAG, "openStage result=${result?.javaClass?.simpleName}")
                if (result !is OpenStageResult.Allowed) {
                    // 已有别的 Stage（比如浏览器用的 AMBIENT Stage）占着：先关再重开
                    Log.w(TAG, "stage not allowed, closing current stage and retry")
                    runCatching { navigator.closeStage() }
                        .onFailure { Log.w(TAG, "closeStage failed: ${it.message}") }
                    delay(400)
                    result = runCatching {
                        navigator.openStage(SplatCatalog.STAGE_ID, StageStyle.Mixed, bundle)
                    }.getOrNull()
                    Log.i(TAG, "openStage retry result=${result?.javaClass?.simpleName}")
                    if (result !is OpenStageResult.Allowed) {
                        notice = "系统暂时不允许打开模型，请稍后再试"
                        return@launch
                    }
                }
                // Stage 注册有延迟，立刻 minimize 会 false；重试到能收起来为止
                var tries = 0
                while (!stageReady && tries < 12) {
                    delay(250)
                    stageReady = hideGallery(navigator)
                    tries++
                }
                Log.i(TAG, "gallery hidden=$stageReady tries=$tries")
            }
            if (!stageReady) {
                // 宁可留在画廊，也不要把窗口收掉让用户面对空场景
                notice = "模型已打开，但画廊窗口没收起，请再点一次"
            }
        }
    }

    // 调试入口：-e autoOpenFirst true 启动后自动点第一张作品卡，便于无手柄时验证跳转链路
    val autoOpenFirst = remember {
        (context as? Activity)?.intent?.getBooleanExtra("autoOpenFirst", false) ?: false
    }
    LaunchedEffect(autoOpenFirst, generated) {
        if (!autoOpenFirst) return@LaunchedEffect
        val first = generated.firstOrNull() ?: return@LaunchedEffect
        delay(1500)
        Log.i(TAG, "autoOpenFirst -> ${first.id}")
        openModel(first)
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.fillPrimary)
            .padding(horizontal = 36.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "拾境工作台",
                    fontSize = 44.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                Text(
                    text = "图片 → 高斯场景 → 手势裁切 → AI 再创作",
                    fontSize = 24.sp,
                    color = Color.White,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    scope.launch {
                        // 先切 Full Space（手势需要），等空间切换完成再开窗口，
                        // 否则 WebView 会在切换过程中加载导致视频初始化失败。
                        navigator.exitToSharedSpace(context)
                        navigator.openStage(SplatCatalog.AMBIENT_STAGE_ID, StageStyle.Mixed)
                        com.jiarui.photosplat.data.SpaceMode.enter()
                        delay(1500)
                        navigator.openWindowContainer(SplatCatalog.BROWSER_CONTAINER_ID, "browser", null)
                    }
                }) {
                    Text("浏览器", fontSize = 22.sp)
                }
            }
        }
        LazyVerticalGrid(
            modifier = Modifier.fillMaxWidth().weight(1f),
            columns = GridCells.Adaptive(minSize = 300.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text(
                        text = "我的作品",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    if (generated.isEmpty()) {
                        Text(
                            text = "在「生成」窗口上传照片，重建完成后会出现在这里。",
                            fontSize = 18.sp,
                            color = Color.White,
                        )
                    }
                }
            }
            items(generated, key = { it.id }) { model ->
                ModelCard(
                    model = model,
                    onOpen = { openModel(model) },
                    onDelete = {
                        Log.i(TAG, "trash click model=${model.id}, show confirm overlay")
                        pendingDelete = model
                    },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = "示例模型",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(SplatCatalog.models, key = { it.id }) { model ->
                // 示例模型在 assets 里，不允许删除
                ModelCard(model = model, onOpen = { openModel(model) }, onDelete = null)
            }
        }
        Text(
            text = "点击模型进入沉浸查看：单指捏合拖动、双手捏合缩放/旋转，画廊窗口保持打开。",
            fontSize = 20.sp,
            color = Color.White,
        )
    }
        // 1dp 的 SpatialView 只为拿到窗口的坐标空间：
        // 默认窗口在应用启动位置，换算到 Stage 后就是照片应该出现的地方
        SpatialView(
            modifier = Modifier.size(1.dp).align(Alignment.Center),
            initial = { content, _ ->
                val root = com.pico.spatial.core.ecs.Entity()
                content.addEntity(root)
                AppAnchor.setWindowRoot(root)
            },
        )

        // 删除确认遮罩：VR 射线容易误触，垃圾桶只负责弹窗，这里才真正删
        // 只有 pendingDelete 非空才渲染：为空时这里不产生任何节点，
        // 也就不会有全屏 Box 拦截"在空间中打开"的点击。
        pendingDelete?.let { model ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .clickable { }, // 吃掉点击，避免穿透到下层卡片
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        // 主题色在暗色下接近黑，对话框会"隐身"，这里用固定不透明底色
                        .background(Color(0xFF2A2A33), RoundedCornerShape(24.dp))
                        .padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("确认删除该模型吗？", fontSize = 28.sp, color = Color.White)
                    Text(model.subtitle, fontSize = 18.sp, color = Color.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Button(onClick = { pendingDelete = null }) {
                            Text("取消", fontSize = 20.sp)
                        }
                        Button(onClick = {
                            val currentPath = ModelSelection.bundle?.getString("modelPath")
                            if (currentPath != null && currentPath == model.assetPath) {
                                // 正在 Stage 里查看的模型不删，避免资源持有/空路径
                                pendingDelete = null
                                notice = "该模型正在查看中，无法删除"
                            } else {
                                val deleted = SplatCatalog.deleteGeneratedModel(context, model)
                                pendingDelete = null
                                if (deleted) {
                                    // 立即重扫，不等 3 秒轮询
                                    generated = SplatCatalog.generatedModels(context)
                                } else {
                                    notice = "删除失败，请稍后再试"
                                }
                            }
                        }) {
                            Text("删除", fontSize = 20.sp)
                        }
                    }
                }
            }
        }

        // 轻提示（2.2 秒自动消失）
        notice?.let { msg ->
            LaunchedEffect(msg) {
                delay(2200)
                notice = null
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Text(
                    msg,
                    fontSize = 22.sp,
                    color = Color.White,
                    modifier = Modifier
                        .padding(bottom = 28.dp)
                        .background(Color(0xCC000000), RoundedCornerShape(16.dp))
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun ModelCard(
    model: SplatModel,
    onOpen: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = PicoTheme.colorScheme
    val thumbnail = remember(model.id, model.thumbFile) {
        runCatching {
            model.thumbFile?.let { decodeSampled(it) }
                ?: context.assets.open(model.thumbAsset).use(BitmapFactory::decodeStream)
        }.getOrNull()
    }

    Column(
        modifier = Modifier
            .background(colors.fillSecondary, RoundedCornerShape(24.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = model.title,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(16.dp)),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF2B2340), Color(0xFF12141C))
                        ),
                        RoundedCornerShape(16.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("3D 高斯场景", fontSize = 22.sp, color = Color(0xCCFFFFFF))
                    Text("缩略图待生成", fontSize = 14.sp, color = Color(0x66FFFFFF))
                }
            }
        }
        Text(
            text = model.title,
            fontSize = 28.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
        )
        Text(
            text = if (model.gaussianCount.isBlank() || model.gaussianCount == "—") {
                model.subtitle
            } else {
                "${model.gaussianCount}高斯点"
            },
            fontSize = 18.sp,
            color = Color.White,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = {
                Log.i(TAG, "click 在空间中打开 model=${model.id}")
                onOpen()
            }) {
                Text("在空间中打开", fontSize = 20.sp)
            }
            // 只有「我的作品」才有删除入口；44dp 热区便于射线点中
            if (onDelete != null) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF), CircleShape)
                        .clickable(onClick = onDelete),
                    contentAlignment = Alignment.Center,
                ) {
                    TrashIcon()
                }
            }
        }
    }
}

/** 极简垃圾桶图标（Canvas 手绘，避免引入图标依赖）。 */
@Composable
private fun TrashIcon(color: Color = Color(0xFFE06A6A)) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.10f
        // 提手 + 盖
        drawLine(color, Offset(w * 0.37f, h * 0.16f), Offset(w * 0.63f, h * 0.16f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.37f, h * 0.16f), Offset(w * 0.37f, h * 0.27f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.63f, h * 0.16f), Offset(w * 0.63f, h * 0.27f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.14f, h * 0.27f), Offset(w * 0.86f, h * 0.27f), stroke, StrokeCap.Round)
        // 桶身
        drawLine(color, Offset(w * 0.22f, h * 0.30f), Offset(w * 0.28f, h * 0.86f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.78f, h * 0.30f), Offset(w * 0.72f, h * 0.86f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.28f, h * 0.86f), Offset(w * 0.72f, h * 0.86f), stroke, StrokeCap.Round)
        // 两道竖纹
        drawLine(color, Offset(w * 0.43f, h * 0.40f), Offset(w * 0.44f, h * 0.75f), stroke * 0.7f, StrokeCap.Round)
        drawLine(color, Offset(w * 0.57f, h * 0.40f), Offset(w * 0.56f, h * 0.75f), stroke * 0.7f, StrokeCap.Round)
    }
}
/** 生成模型的缩略图按最长边 512 采样，避免大图解码卡住画廊。 */
private fun decodeSampled(path: String, maxSize: Int = 512): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sample = 1
    while (bounds.outWidth / sample > maxSize || bounds.outHeight / sample > maxSize) {
        sample *= 2
    }
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}
package com.jiarui.photosplat.content

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Log
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiarui.photosplat.data.BubbleController
import com.jiarui.photosplat.data.CutPublish
import com.jiarui.photosplat.data.CutRequest
import com.jiarui.photosplat.data.CutSession
import com.jiarui.photosplat.data.ImageCrop
import com.jiarui.photosplat.data.ImageToImageRepository
import com.jiarui.photosplat.data.ModelSelection
import com.jiarui.photosplat.data.SharpClient
import com.jiarui.photosplat.data.SpaceMode
import com.jiarui.photosplat.data.SplatCatalog
import com.jiarui.photosplat.data.UploadController
import com.jiarui.photosplat.data.UploadSession
import com.jiarui.photosplat.platform.UploadContainerActivity
import com.jiarui.photosplat.platform.UploadPicker
import com.jiarui.photosplat.platform.findActivity
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PhotoSplat"

/** 生成窗口：上传重建、画线切割、AI 图文生图都在这一页完成。 */
@Composable
fun UploadPage() {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    // 状态与逻辑都在 Controller 里，UI 只读状态、只调方法
    val uploadController = remember { UploadController() }

    // 底图放在 UploadSession 里：Stage ↔ 生成窗口来回跳会重建内容，remember 的状态会丢，
    // 退出切割后就变成"没有可用的改图底图"。
    val preview = UploadSession.preview
    val pickedName = UploadSession.sourceName

    // 最近一次画线切割的结果，供后续图文生图使用
    val cutPreviewPath = CutSession.previewFile
    val cutPreview = remember(cutPreviewPath) {
        cutPreviewPath?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
    }
    var status by remember { mutableStateOf("选择一张照片，或在浏览器里 OK 截帧后用最新截图") }
    var busy by remember { mutableStateOf(false) }

    // 高斯重建进度（0..1）：按服务端阶段推进；AI 改图没有阶段信息，用秒数配不确定进度条
    var genProgress by remember { mutableStateOf(0f) }
    var genStartedAt by remember { mutableStateOf(0L) }
    var editStartedAt by remember { mutableStateOf(0L) }
    var editSeconds by remember { mutableStateOf(0) }

    // 图文生图：提示词、改图结果、当前任务
    var prompt by remember { mutableStateOf("") }
    var editBusy by remember { mutableStateOf(false) }
    var editedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    // 切割画布（在生成窗口里直接画线）
    var cutMode by remember { mutableStateOf(false) }
    var cutBusy by remember { mutableStateOf(false) }
    var cutStatus by remember { mutableStateOf("") }
    var cutBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var cutTitle by remember { mutableStateOf("") }

    // 切割结果属于当前模型时优先用它当底图；否则用刚选的照片或模型缩略图
    val activePath = ModelSelection.bundle?.getString("modelPath")
    val activeId = activePath?.let { File(it).nameWithoutExtension.removeSuffix("_cut") }
    val editJobId = CutSession.jobId
        ?.takeIf { activeId == null || it == activeId }
        ?: activeId

    // 新图替换底图时，把上一张图留下的切割结果 / AI 改图状态全部清掉
    fun resetDerivedForNewImage() {
        editedBitmap = null
        CutSession.clear()
        cutMode = false
        cutBusy = false
        cutBitmap = null
        cutStatus = ""
        cutTitle = ""
    }

    // 浏览器气泡带过来的截图：进页面或收到新截图时自动加载成预览
    LaunchedEffect(BubbleController.pendingRevision) {
        val path = BubbleController.consumePendingImage() ?: return@LaunchedEffect
        val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }
        if (bmp != null) {
            UploadSession.set(bmp, path)
            resetDerivedForNewImage()
            status = "已载入浏览器截图，点「生成 3D」开始重建"
        } else {
            status = "截图读取失败"
        }
    }

    // 选图结果回传：靠 revision 触发，重复选同一张图也能刷新
    LaunchedEffect(UploadPicker.revision) {
        val uri = UploadPicker.consume() ?: return@LaunchedEffect
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }.onFailure { Log.w(TAG, "decode picked image failed: ${it.message}") }.getOrNull()
        }
        if (bmp != null) {
            UploadSession.set(bmp, uri.toString())
            resetDerivedForNewImage()
            status = "已选择照片，点「生成 3D」开始重建"
        } else {
            status = "照片读取失败，请换一张再试"
        }
    }

    /**
     * 「生成」窗口的「切割」：不再进旧的 2D 图片画线，而是打开模型 Stage，
     * 并让 Stage 自动展开模型、进入新的空间两点切割。
     */
    fun openModelCut(id: String) {
        val ply = File(context.filesDir, "models/$id.ply").takeIf { it.isFile }
            ?: File(context.filesDir, "models/${id}_cut.ply").takeIf { it.isFile }
        if (ply == null) {
            status = "找不到模型文件，请先生成 3D"
            return
        }
        val bundle = Bundle().apply {
            putString("modelPath", ply.absolutePath)
            putString("modelTitle", cutTitle.ifBlank { "我的重建" })
        }
        ModelSelection.requestCut()
        ModelSelection.select(bundle)
        scope.launch {
            if (!ModelSelection.stageOpen) {
                // 先关掉可能残留的 AmbientStage，避免与模型 Stage 并存导致闪退
                runCatching { navigator.closeStage() }
                delay(250)
                val result = runCatching {
                    navigator.openStage(SplatCatalog.STAGE_ID, StageStyle.Mixed, bundle)
                }.getOrNull()
                if (result !is OpenStageResult.Allowed) {
                    // 没打开成功就撤销一次性切割标记，避免下次正常进模型时误进切割
                    ModelSelection.consumeCut()
                    status = "空间暂时无法打开，请稍后再试"
                    return@launch
                }
            }
            // 让出视野给模型 Stage；退出模型时由 Stage 统一恢复
            runCatching { navigator.minimizeWindowContainer(SplatCatalog.UPLOAD_CONTAINER_ID) }
            SpaceMode.rememberHidden(SplatCatalog.UPLOAD_CONTAINER_ID)
        }
    }

    fun enterCut(id: String) {
        cutMode = true
        cutTitle = ModelSelection.bundle?.getString("modelTitle") ?: "我的重建"
        // 从 Stage 点「切割」跳过来时页面是重建的，之前选的照片已经没了。
        // 用生成时存下的原图 models/<id>.jpg，或服务端渲染图 cuts/<id>.png 恢复底图，
        // 否则关掉切割后整页会变成"没有可用的改图底图"。
        if (UploadSession.preview == null) {
            val local = listOf(
                File(context.filesDir, "models/$id.jpg"),
                File(context.filesDir, "cuts/$id.png"),
            ).firstOrNull { it.isFile }
            val restored = local?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
            if (local != null && restored != null) {
                UploadSession.set(restored, local.name)
                Log.i(TAG, "restore base image from ${local.name}")
            }
        }
        if (CutSession.jobId == id && CutSession.previewFile != null) {
            cutBitmap = runCatching { BitmapFactory.decodeFile(CutSession.previewFile!!) }.getOrNull()
        }
        if (cutBitmap == null) {
            cutBusy = true
            cutStatus = "生成预览…"
            scope.launch {
                val cutsDir = File(context.filesDir, "cuts").apply { mkdirs() }
                val previewFile = File(cutsDir, "$id.png")
                val r = withContext(Dispatchers.IO) { SharpClient.downloadPreview(id, previewFile) }
                if (r.isSuccess) {
                    val bmp = BitmapFactory.decodeFile(previewFile.absolutePath)
                    cutBitmap = bmp
                    // 没有原图时至少用服务端渲染图当底图，退出切割后界面不会空
                    if (bmp != null && UploadSession.preview == null) {
                        UploadSession.set(bmp, previewFile.name)
                    }
                    cutStatus = ""
                } else {
                    cutStatus = "预览失败：${r.exceptionOrNull()?.message}"
                }
                cutBusy = false
            }
        }
    }

    // Stage 里点「AI 改图」/「去 AI 改图」：把图片设为原图，清掉右侧旧结果。
    // 用 revision 当 key：同一张图重复发布、或与 consume 置空的竞态都能可靠触发。
    LaunchedEffect(CutPublish.revision) {
        val path = CutPublish.consume() ?: return@LaunchedEffect
        Log.i(TAG, "CutPublish consume path=$path")
        val bmp = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        }
        if (bmp == null) {
            Log.i(TAG, "CutPublish decode FAILED path=$path")
            status = "切割结果图读取失败"
            return@LaunchedEffect
        }
        // 切割预览带大片黑边，裁掉让内容填满生成窗口
        val cropped = ImageCrop.cropDarkBorders(bmp)
        Log.i(TAG, "CutPublish bmp=${cropped.width}x${cropped.height} (from ${bmp.width}x${bmp.height}) -> set as preview")
        UploadSession.set(cropped, File(path).name)
        CutSession.clear()
        editedBitmap = null
        editBusy = false
        cutMode = false
        cutBusy = false
        cutBitmap = null
        cutStatus = ""
        cutTitle = ""
        status = "已将切割结果设为原图，输入描述继续 AI 创作"
    }

    // Stage 里点「切割」后跳到这里，直接打开画布
    LaunchedEffect(CutRequest.jobId) {
        val id = CutRequest.consume() ?: return@LaunchedEffect
        enterCut(id)
    }

    // 云端改图计时：服务端只给一次结果，用秒数让用户知道还在跑
    LaunchedEffect(editBusy) {
        while (editBusy) {
            editSeconds = ((System.currentTimeMillis() - editStartedAt) / 1000).toInt()
            if (status.startsWith("云端 AI 改图中")) {
                status = "云端 AI 改图中…（${editSeconds}s，最多 3 分钟）"
            }
            delay(500)
        }
    }

    /** 服务端阶段 -> 进度条：queue 15%、infer 按时间爬到 80%、save 84%、done 88%。 */
    fun applySharpStage(state: String) {
        // 失败状态由 waitReady 抛错处理，这里不覆盖成"重建中"
        if (state.contains("fail", true) || state.contains("error", true)) return
        val elapsed = ((System.currentTimeMillis() - genStartedAt) / 1000).toInt()
        when {
            state.contains("done", true) || state.contains("complete", true) ||
                state.contains("success", true) || state.contains("ready", true) -> {
                genProgress = 0.88f
                status = "模型完成，准备下载…"
            }
            state.contains("save", true) || state.contains("writ", true) -> {
                genProgress = 0.84f
                status = "保存模型中…（${elapsed}s）"
            }
            state.contains("infer", true) || state.contains("generat", true) ||
                state.contains("run", true) -> {
                // SHARP 推理通常 7–10 秒，按时间推进，避免进度条长时间不动
                genProgress = (0.24f + elapsed / 14f * 0.56f).coerceAtMost(0.80f)
                status = "SHARP 正在重建…（${elapsed}s）"
            }
            state.contains("queue", true) || state.contains("pend", true) ||
                state.contains("wait", true) -> {
                genProgress = 0.15f
                status = "排队等待重建…（${elapsed}s）"
            }
            else -> {
                genProgress = maxOf(genProgress, 0.2f)
                status = "重建中：$state（${elapsed}s）"
            }
        }
    }

    fun startFrom(bitmap: Bitmap, source: String) {
        if (busy) return
        Log.i(TAG, "startFrom called source=$source size=${bitmap.width}x${bitmap.height}")
        busy = true
        scope.launch {
            status = "上传中…"
            genProgress = 0.04f
            genStartedAt = System.currentTimeMillis()
            val jpeg = withContext(Dispatchers.IO) {
                // 截图里可能有透明区域（视频 letterbox、透明 Surface 等）：
                // PNG 保留 alpha，服务端读进来会当成 (0,0,0)，重建后就变成黑色色块。
                // 先铺白底压平成完全不透明的图，再上传。
                val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(flat)
                canvas.drawColor(android.graphics.Color.WHITE)
                canvas.drawBitmap(bitmap, 0f, 0f, null)

                // 关键：服务端 predict_fast 内部会把长边压到 1536 再推理，
                // 所以上传 2560 的原图纯属浪费带宽。先缩到 1536 再压 JPEG(95)，
                // 体积从 6~7 MB 降到 200 KB 左右，上传时间几乎归零。
                val maxSide = 1536
                val longest = maxOf(flat.width, flat.height)
                val scaled = if (longest > maxSide) {
                    val k = maxSide.toFloat() / longest
                    Bitmap.createScaledBitmap(
                        flat,
                        (flat.width * k).toInt().coerceAtLeast(1),
                        (flat.height * k).toInt().coerceAtLeast(1),
                        true,
                    )
                } else {
                    flat
                }
                java.io.ByteArrayOutputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    out.toByteArray()
                }
            }
            Log.i(TAG, "upload $source bytes=${jpeg.size}")

            val idResult = withContext(Dispatchers.IO) { SharpClient.generate(jpeg) }
            val id = idResult.getOrElse {
                status = "上传失败：${it.message}"
                busy = false
                return@launch
            }
            genProgress = 0.12f
            genStartedAt = System.currentTimeMillis()
            status = "排队中…"

            val waitResult = withContext(Dispatchers.IO) {
                SharpClient.waitReady(id) { s -> applySharpStage(s) }
            }
            if (waitResult.isFailure) {
                status = "重建失败：${waitResult.exceptionOrNull()?.message}"
                busy = false
                return@launch
            }

            genProgress = 0.9f
            status = "下载模型…"
            val dir = File(context.filesDir, "models").apply { mkdirs() }
            val dest = File(dir, "$id.ply")
            val fileResult = withContext(Dispatchers.IO) { SharpClient.download(id, dest) }
            val file = fileResult.getOrElse {
                status = "下载失败：${it.message}"
                busy = false
                return@launch
            }

            // 保存原图作为画廊缩略图，方便之后从「我的作品」再次打开
            withContext(Dispatchers.IO) {
                runCatching { File(dir, "$id.jpg").writeBytes(jpeg) }
                // 刚生成的是草稿：不进「我的作品」，等看模型时点「保存」再清除标记
                runCatching { File(dir, "$id.draft").writeText("draft") }
            }

            genProgress = 1f
            status = "完成：${file.name}（${file.length() / 1024} KB）"
            busy = false

            val bundle = Bundle().apply {
                putString("modelPath", file.absolutePath)
                putString("modelTitle", "我的重建")
            }
            ModelSelection.select(bundle)
            // Stage 已打开时原地换模型，保持初始空间位置；没打开才新建。
            if (!ModelSelection.stageOpen) {
                // 浏览器流程可能还留着 AmbientStage，先关掉再开模型 Stage，
                // 避免两个 Stage 并存被 SDK 强制关闭（"find stage onCreated > 1"）
                runCatching { navigator.closeStage() }
                delay(250)
                navigator.openStage(
                    SplatCatalog.STAGE_ID,
                    com.pico.spatial.ui.platform.containers.StageStyle.Mixed,
                    bundle,
                )
            }
        }
    }

    fun submitCut(id: String, x1: Float, y1: Float, x2: Float, y2: Float, keepPositive: Boolean) {
        if (cutBusy) return
        val dx = x2 - x1
        val dy = y2 - y1
        val horizontal = abs(dx) > abs(dy) * 1.5f
        val vertical = abs(dy) > abs(dx) * 1.5f
        val keepSide = when {
            horizontal -> if (keepPositive) "above" else "below"
            vertical -> if (keepPositive) "right" else "left"
            else -> if (keepPositive) "above" else "below"
        }

        cutBusy = true
        cutStatus = "切割中…"
        scope.launch {
            val cut = withContext(Dispatchers.IO) {
                SharpClient.cut2d(id, listOf(x1, y1, x2, y2), keepSide)
            }
            if (cut.isFailure) {
                cutStatus = "切割失败：${cut.exceptionOrNull()?.message}"
                cutBusy = false
                return@launch
            }

            val cutFile = File(context.filesDir, "models/${id}_cut.ply")
            val download = withContext(Dispatchers.IO) { SharpClient.downloadCut(id, cutFile) }
            if (download.isFailure) {
                cutStatus = "下载裁切模型失败：${download.exceptionOrNull()?.message}"
                cutBusy = false
                return@launch
            }

            cutStatus = "生成切割预览…"
            val cutsDir = File(context.filesDir, "cuts").apply { mkdirs() }
            val previewFile = File(cutsDir, "$id.png")
            val previewResult = withContext(Dispatchers.IO) { SharpClient.downloadPreview(id, previewFile) }

            CutSession.update(
                jobId = id,
                originalPath = File(context.filesDir, "models/$id.ply").absolutePath,
                cutModelPath = cutFile.absolutePath,
                previewFile = previewResult.getOrNull()?.absolutePath,
                title = cutTitle.ifBlank { "我的重建" },
            )
            cutBitmap = previewResult.getOrNull()?.let { BitmapFactory.decodeFile(it.absolutePath) }
            cutBusy = false
            cutStatus = "切割完成，可继续画线，或输入描述做 AI 改图"
            Log.i(TAG, "cut2d done id=$id keep=$keepSide line=($x1,$y1)-($x2,$y2)")

            // 下次打开 Stage 时用切割后的模型
            ModelSelection.select(
                Bundle().apply {
                    putString("modelPath", cutFile.absolutePath)
                    putString("modelTitle", cutTitle.ifBlank { "我的重建" })
                }
            )
        }
    }

    fun undoCut(id: String) {
        if (cutBusy) return
        cutBusy = true
        cutStatus = "撤销切割…"
        scope.launch {
            val reset = withContext(Dispatchers.IO) { SharpClient.resetCut(id) }
            if (reset.isFailure) {
                cutStatus = "撤销失败：${reset.exceptionOrNull()?.message}"
                cutBusy = false
                return@launch
            }
            CutSession.clear()

            val cutsDir = File(context.filesDir, "cuts").apply { mkdirs() }
            val previewFile = File(cutsDir, "$id.png")
            val previewResult = withContext(Dispatchers.IO) { SharpClient.downloadPreview(id, previewFile) }
            cutBitmap = previewResult.getOrNull()?.let { BitmapFactory.decodeFile(it.absolutePath) }
            cutStatus = "已恢复原始模型"
            cutBusy = false

            val original = File(context.filesDir, "models/$id.ply")
            if (original.isFile) {
                ModelSelection.select(
                    Bundle().apply {
                        putString("modelPath", original.absolutePath)
                        putString("modelTitle", cutTitle.ifBlank { "我的重建" })
                    }
                )
            } else {
                cutStatus = "找不到原始模型文件"
            }
        }
    }

    fun startEdit() {
        if (editBusy) return
        if (busy) {
            status = "已有生成任务在进行中，请稍候"
            return
        }
        val text = prompt.trim()
        if (text.isEmpty()) {
            status = "先写一句想要的效果，例如：变成水彩画风格"
            return
        }
        // AI 生图不依赖已生成的 3D 任务：有底图就能跑
        val id = editJobId
        val usingCut = id != null && CutSession.jobId == id && CutSession.previewFile != null
        // 切割底图 → 当前底图 → 生成时保存的原图，逐级兜底
        val cutSource = if (usingCut) cutBitmap ?: cutPreview else null
        val sourceBitmap = cutSource ?: preview ?: (id?.let { jid ->
            runCatching {
                BitmapFactory.decodeFile(File(context.filesDir, "models/$jid.jpg").absolutePath)
            }.onFailure { Log.w(TAG, "load base image failed: ${it.message}") }.getOrNull()
        })
        if (sourceBitmap == null) {
            status = "没有可用的底图，请先选择照片或用最新截图"
            return
        }
        if (preview == null) UploadSession.set(sourceBitmap, "models/ai.jpg")
        // 进入新一轮 AI 生图：左边保留当前底图，右边/切割结果等上一次的记录全部清掉，
        // 避免新结果回来前还挂着上一张图。
        editedBitmap = null
        cutBitmap = null
        cutMode = false
        cutStatus = ""
        cutTitle = ""
        CutSession.clear()
        editBusy = true
        editStartedAt = System.currentTimeMillis()
        editSeconds = 0
        Log.i(TAG, "styling start source=${if (usingCut) "cut" else "base"} size=${sourceBitmap.width}x${sourceBitmap.height} promptLen=${text.length}")
        scope.launch {
            status = "云端 AI 改图中…（最多 3 分钟）"
            val styled = runCatching {
                ImageToImageRepository.generateStyle(sourceBitmap, text, removeBg = usingCut)
            }.getOrElse {
                val reason = it.message ?: "请检查网络或服务端"
                Log.i(TAG, "img2img failed reason=$reason")
                status = "AI 改图失败：$reason"
                editBusy = false
                return@launch
            }
            Log.i(TAG, "styled bitmap ready size=${styled.width}x${styled.height}")
            editedBitmap = styled
            // AI 生图只出图，不自动重建；原图保持不动，结果单独放在「AI 改图」里。
            // 「生成 3D」会优先使用 editedBitmap。
            status = "AI 生图完成，可点「生成 3D」重建"
            CutSession.clear()
            cutMode = false
            cutBitmap = null
            cutStatus = ""
            editBusy = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF111114)).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("拾境工作台 · 生成", fontSize = 36.sp, color = Color.White)
        // 风格化期间沿用原来的状态行文案，不额外增加元素
        Text(if (uploadController.isStyling) "上传中…" else status, fontSize = 18.sp, color = Color(0xFF8CE0A0))
        Text(
            "建议使用人物占画面较大、近景/特写照片，头部细节更清晰",
            fontSize = 16.sp,
            color = Color(0xFFB0B0B8),
        )

        // 高斯重建给出阶段进度，云端改图没有阶段信息，用不确定进度条
        if (busy || editBusy) {
            ProgressBar(if (busy) genProgress else null)
        }

        if (cutMode) {
            CutEditor(
                bitmap = cutBitmap,
                busy = cutBusy,
                status = cutStatus,
                canUndo = CutSession.jobId != null && CutSession.jobId == editJobId,
                onApply = { x1, y1, x2, y2, keep ->
                    val id = editJobId
                    if (id == null) {
                        cutStatus = "找不到任务 id"
                    } else {
                        submitCut(id, x1, y1, x2, y2, keep)
                    }
                },
                onUndo = {
                    val id = editJobId
                    if (id != null) undoCut(id)
                },
                onCancel = {
                    // 只关画布：底图和切割结果都保留，关掉切割后原图必须还在
                    cutMode = false
                    cutStatus = ""
                },
            )
        } else if (preview != null || cutPreview != null || editedBitmap != null || editBusy) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                preview?.let { bmp ->
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("原图", fontSize = 18.sp, color = Color(0xFFB0B0B8))
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "原图",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.widthIn(max = 180.dp).aspectRatio(1f),
                        )
                    }
                }
                // 生图过程中不显示任何结果图（含切割结果），避免看起来像结果没出来就放上去了
                if (!editBusy) {
                    cutPreview?.let { bmp ->
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("切割结果 · AI 改图素材", fontSize = 18.sp, color = Color(0xFF8CE0A0))
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "切割结果",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.widthIn(max = 180.dp).aspectRatio(1f),
                            )
                        }
                    }
                }
                if (editBusy) {
                    // 黑框占位 + 进行中提示，等真正的改图结果回来再放图片
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("AI 改图 · 新场景", fontSize = 18.sp, color = Color(0xFFFFC46B))
                        Box(
                            modifier = Modifier
                                .widthIn(max = 180.dp)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF000000)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("AI 正在生图中…", fontSize = 14.sp, color = Color(0xFFB0B0B8))
                        }
                    }
                } else {
                    editedBitmap?.let { bmp ->
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("AI 改图 · 新场景", fontSize = 18.sp, color = Color(0xFFFFC46B))
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "AI 改图",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.widthIn(max = 180.dp).aspectRatio(1f),
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = prompt,
                onValueChange = { prompt = it },
                singleLine = false,
                textStyle = TextStyle(color = Color.White, fontSize = 20.sp),
                decorationBox = { inner ->
                    if (prompt.isEmpty()) {
                        Text(
                            "描述想要的效果，例如：变成水墨画风格",
                            fontSize = 20.sp,
                            color = Color(0x66FFFFFF),
                        )
                    }
                    inner()
                },
                modifier = Modifier
                    .weight(1f)
                    .background(Color(0xFF26262C), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        if (!cutMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    // LocalContext 在 Spatial 窗口里常是 ContextWrapper，转不成 Activity 就会静默失效
                    val host = context.findActivity() as? UploadContainerActivity
                        ?: UploadContainerActivity.current
                    if (host == null) {
                        status = "当前窗口打不开相册，请从系统图库里选图"
                    } else {
                        host.openImagePicker()
                    }
                }) { Text("选择照片", fontSize = 20.sp) }
                Button(onClick = {
                    // 用最近一次 OK 手势截取的画面
                    val dir = File(context.filesDir, "captures")
                    val latest = dir.listFiles()?.maxByOrNull { it.lastModified() }
                    if (latest == null) {
                        status = "还没有截图"
                    } else {
                        val bmp = BitmapFactory.decodeFile(latest.absolutePath)
                        if (bmp == null) {
                            status = "截图读取失败"
                        } else {
                            UploadSession.set(bmp, latest.name)
                            status = "使用截图 ${latest.name}"
                        }
                    }
                }) { Text("用最新截图", fontSize = 20.sp) }
                Button(onClick = { startEdit() }, enabled = !editBusy && !busy) {
                    Text(if (editBusy) "生图中…" else "AI 生图", fontSize = 20.sp)
                }
                Button(
                    onClick = {
                        // 有 AI 改图结果就重建它，否则重建原图
                        val bmp = editedBitmap ?: preview
                        if (bmp == null) {
                            status = "请先选择照片"
                        } else if (!busy) {
                            startFrom(bmp, if (editedBitmap != null) "AI改图" else pickedName)
                        }
                    },
                ) { Text(if (busy || uploadController.isStyling) "处理中…" else "生成 3D", fontSize = 20.sp) }
                Button(onClick = { navigator.closeWindowContainer() }) { Text("关闭", fontSize = 20.sp) }
            }
        }
    }
}

/** 细进度条：[progress] 为 null 时走不确定动画（云端任务没有阶段信息）。 */
@Composable
private fun ProgressBar(progress: Float?) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(Color(0xFF26262C)),
    ) {
        if (progress != null) {
            val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(450), label = "progress")
            Box(
                Modifier
                    .fillMaxWidth(p)
                    .fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(Color(0xFF8CE0A0), Color(0xFF4FD1C5)))),
            )
        } else {
            val transition = rememberInfiniteTransition(label = "indeterminate")
            val x by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
                label = "offset",
            )
            val segment = maxWidth * 0.36f
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = (maxWidth - segment) * x)
                    .width(segment)
                    .fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(Color(0xFF8CE0A0), Color(0xFF4FD1C5)))),
            )
        }
    }
}

/** 在预览图上画线切割：画完直接在下方选择保留哪一侧。 */
@Composable
private fun CutEditor(
    bitmap: Bitmap?,
    busy: Boolean,
    status: String,
    canUndo: Boolean,
    onApply: (Float, Float, Float, Float, Boolean) -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit,
) {
    var start by remember { mutableStateOf<Offset?>(null) }
    var end by remember { mutableStateOf<Offset?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val hasLine = start != null && end != null &&
        (end!! - start!!).getDistance() > 40f

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("在图片上画线，选择保留哪一侧", fontSize = 22.sp, color = Color.White)
        if (status.isNotEmpty()) {
            Text(status, fontSize = 18.sp, color = Color(0xFF8CE0A0))
        }

        Box(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .aspectRatio(1f)
                .background(Color(0xFF1A1A1E)),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "切割预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    if (busy) "生成预览中…" else "预览不可用",
                    modifier = Modifier.align(Alignment.Center),
                    fontSize = 24.sp,
                    color = Color(0xCCFFFFFF),
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(busy, bitmap) {
                        if (busy || bitmap == null) return@pointerInput
                        detectDragGestures(
                            onDragStart = { p ->
                                start = p
                                end = p
                            },
                        ) { change, _ ->
                            end = change.position
                            change.consume()
                        }
                    },
            ) {
                val s = start
                val e = end
                if (s != null && e != null) {
                    drawLine(
                        color = Color(0x55FF3B30),
                        start = s,
                        end = e,
                        strokeWidth = 22f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color(0xFFFF5252),
                        start = s,
                        end = e,
                        strokeWidth = 7f,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hasLine && !busy && canvasSize.width > 0) {
                val s0 = start!!
                val e0 = end!!
                val dx = e0.x - s0.x
                val dy = e0.y - s0.y
                val horizontal = abs(dx) > abs(dy) * 1.5f
                val vertical = abs(dy) > abs(dx) * 1.5f
                fun keepLabel(keep: Boolean): String = when {
                    horizontal -> if (keep) "保留上方" else "保留下方"
                    vertical -> if (keep) "保留右侧" else "保留左侧"
                    else -> if (keep) "保留这一侧" else "反向保留"
                }
                fun apply(keep: Boolean) {
                    val w = canvasSize.width.toFloat()
                    val h = canvasSize.height.toFloat()
                    onApply(
                        (s0.x / w).coerceIn(0f, 1f),
                        (s0.y / h).coerceIn(0f, 1f),
                        (e0.x / w).coerceIn(0f, 1f),
                        (e0.y / h).coerceIn(0f, 1f),
                        keep,
                    )
                }
                Button(onClick = { apply(true) }) {
                    Text(keepLabel(true), fontSize = 20.sp)
                }
                Button(onClick = { apply(false) }) {
                    Text(keepLabel(false), fontSize = 20.sp)
                }
                Button(onClick = {
                    start = null
                    end = null
                }) {
                    Text("重画", fontSize = 20.sp)
                }
            }
            if (canUndo) {
                Button(onClick = onUndo, enabled = !busy) {
                    Text("撤销切割", fontSize = 20.sp)
                }
            }
            Button(onClick = onCancel, enabled = !busy) {
                Text("关闭切割", fontSize = 20.sp)
            }
        }
    }
}

package com.jiarui.photosplat.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一个可查看的高斯模型。id 同时作为空间窗口的 tag。 */
data class SplatModel(
    val id: String,
    val title: String,
    val subtitle: String,
    val assetPath: String,
    val thumbAsset: String,
    val gaussianCount: String,
    val fromStorage: Boolean = false,
    /** 源数据是 OpenCV 坐标（y 向下），渲染前需要翻转 y。 */
    val yDown: Boolean = false,
    /** 本地生成模型的缩略图文件（绝对路径）；为空时回退到 assets 的 [thumbAsset]。 */
    val thumbFile: String? = null,
    /** 覆盖默认缩放：设置后 placement 直接用这个倍率，不再走 scaleFor/固定倍率规则。 */
    val scaleOverride: Float? = null,
)

object SplatCatalog {
    const val KEY_MODEL_ID = "modelId"

    /** 模型查看用的 Stage（无边界沉浸场景），与窗口画廊分开。 */
    const val STAGE_ID = "ModelStage"

    /** 浏览器窗口容器 id。 */
    const val BROWSER_CONTAINER_ID = "Browser"

    /** 上传+生成窗口容器 id。 */
    const val UPLOAD_CONTAINER_ID = "Upload"

    /** 视频窗口容器 id（TextureView 播放，可截帧）。 */
    const val VIDEO_CONTAINER_ID = "VideoPlayer"

    /** 传给视频窗口的视频地址（bundle key）。 */
    const val KEY_VIDEO_URL = "videoUrl"

    /** 仅用于开启 Full Space（手部追踪只在 Full Space 有数据）的空白 Stage。 */
    const val AMBIENT_STAGE_ID = "AmbientStage"

    /** 调试用：启动 Intent 带上 `-e autoOpen <modelId>` 即可自动打开模型窗口，无需在头显里点击。 */
    const val EXTRA_AUTO_OPEN = "autoOpen"

    val models = listOf(
        SplatModel(
            id = "tree",
            title = "日本街道",
            subtitle = "新上传的高斯场景",
            assetPath = "viewer/tree.ply",
            thumbAsset = "gallery/tree.jpg",
            gaussianCount = "50.6 万",
            // SHARP 导出的 PLY 是 OpenCV 坐标（y 向下），需要翻转 y 才不会上下颠倒
            yDown = true,
        ),
        SplatModel(
            id = "desk",
            title = "雪中列车",
            subtitle = "午后的窗边工位",
            assetPath = "gallery/desk.ply",
            thumbAsset = "gallery/desk.jpg",
            gaussianCount = "61.8 万",
            // 与「我的重建」完全一致：y 翻转同本地模型路径、固定 2.9 倍缩放（复刻生成模型路径）
            yDown = true,
            scaleOverride = 2.9f,
        ),
        SplatModel(
            id = "expo",
            title = "上海街道",
            subtitle = "展会现场的光影与人群",
            assetPath = "gallery/expo.ply",
            thumbAsset = "gallery/expo.jpg",
            gaussianCount = "113 万",
            // SHARP 导出的 PLY 是 OpenCV 坐标（y 向下），需要翻转 y
            yDown = true,
        ),
    )

    fun byId(id: String?): SplatModel? = models.firstOrNull { it.id == id }

    /**
     * 删除本地生成的模型：主文件（.ply/.spz）、缩略图、切割模型、切割预览图。
     * 只允许删 id 以 `gen:` 开头的（防误删 assets 里的示例模型）。
     *
     * @return 主模型文件是否被删掉
     */
    fun deleteGeneratedModel(context: Context, model: SplatModel): Boolean {
        if (!model.id.startsWith("gen:")) return false
        return runCatching {
            val modelsDir = File(context.filesDir, "models")
            val base = File(model.assetPath).nameWithoutExtension
            val ply = File(modelsDir, "$base.ply")
            val spz = File(modelsDir, "$base.spz")
            val mainDeleted = (if (ply.isFile) ply.delete() else false) or
                (if (spz.isFile) spz.delete() else false)
            // 附属文件：删不掉也不影响主流程
            listOf(
                File(modelsDir, "$base.jpg"),
                File(modelsDir, "$base.draft"),
                File(modelsDir, "${base}_cut.ply"),
                File(modelsDir, "${base}_clean.ply"),
                File(modelsDir, "${base}_cut_clean.ply"),
                File(context.filesDir, "cuts/$base.png"),
            ).forEach { file -> if (file.isFile) file.delete() }
            // 服务端不再自动清理老任务了，删模型时同步删掉服务端产物
            runCatching {
                SharpClient.deleteJob(base).onFailure {
                    android.util.Log.w("PhotoSplat", "delete server job $base failed: ${it.message}")
                }
            }
            mainDeleted
        }.onFailure {
            android.util.Log.w("PhotoSplat", "delete model ${model.id} failed", it)
        }.getOrDefault(false)
    }
    /**
     * 把刚生成的草稿模型正式保存到工作台：清掉 .draft 标记，
     * 让它出现在「我的作品」里。模型主文件与 .jpg 缩略图生成时已落盘。
     * @param assetPath 本地模型文件路径
     */
    fun saveToWorkbench(context: Context, assetPath: String) {
        val base = File(assetPath).nameWithoutExtension.removeSuffix("_cut")
        File(context.filesDir, "models/$base.draft").delete()
    }

    /** 扫描本地已生成的高斯模型（filesDir/models），按时间倒序。 */
    fun generatedModels(context: Context): List<SplatModel> {
        val dir = File(context.filesDir, "models")
        val files = dir.listFiles { file ->
            val base = file.nameWithoutExtension
            file.isFile &&
                // _cut 是切过的版本，_clean 是 SplatFilter 生成的去黑雾副本，
                // 都不是"用户的作品"，不能各占一张卡片
                !base.endsWith("_cut") &&
                !base.endsWith("_clean") &&
                // 刚生成、还没点「保存」的模型是草稿，不进工作台列表
                !File(dir, "$base.draft").isFile &&
                (file.extension.equals("ply", true) || file.extension.equals("spz", true))
        } ?: return emptyList()

        val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return files
            .sortedByDescending { it.lastModified() }
            .map { file ->
                val thumb = File(dir, file.nameWithoutExtension + ".jpg")
                SplatModel(
                    id = "gen:" + file.nameWithoutExtension,
                    title = "我的重建",
                    subtitle = "SHARP 重建 · " + formatter.format(Date(file.lastModified())),
                    assetPath = file.absolutePath,
                    thumbAsset = "",
                    gaussianCount = "—",
                    fromStorage = true,
                    thumbFile = thumb.takeIf { it.isFile }?.absolutePath,
                )
            }
    }
}

/** 把打包在 assets 里的模型复制到应用私有目录，供 SplatKit 直接读文件。 */
object SplatStore {
    fun ensureLocal(context: Context, model: SplatModel): File {
        val dir = File(context.filesDir, "splats").apply { mkdirs() }
        val file = File(dir, "${model.id}.spz")
        val marker = File(dir, "${model.id}.done")
        if (marker.exists() && file.length() > 1024) return file

        val tmp = File(dir, "${model.id}.tmp")
        context.assets.open(model.assetPath).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        marker.writeText(file.length().toString())
        return file
    }
}
package com.jiarui.photosplat.data

import android.util.Base64
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "PhotoSplat"

/**
 * SHARP 重建服务客户端：上传照片 -> 轮询状态 -> 下载 _core.ply。
 * PLY 可以直接交给 PICO Spatial SDK 的 GaussianSplattingResource 加载，不用在设备上转 spz。
 */
object SharpClient {
    /** 服务地址来自统一配置（本地默认值 / 启动时 adb 覆盖）；保留此属性名，调用点无需改动。 */
    val BASE_URL: String get() = ApiConfig.baseUrl

    /** 上传 JPEG，返回任务 id。连接失败时自动重试，避免服务器刚重启时偶发失败。 */
    fun generate(jpeg: ByteArray): Result<String> = runCatching {
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                return@runCatching generateOnce(jpeg)
            } catch (e: Exception) {
                last = e
                Log.w(TAG, "generate attempt ${attempt + 1} failed: ${e.message}")
                if (attempt < 2) Thread.sleep(1500)
            }
        }
        throw last ?: IllegalStateException("上传失败")
    }

    private fun generateOnce(jpeg: ByteArray): String {
        val conn = (URL("$BASE_URL/v1/generate").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 120_000
            setRequestProperty("Content-Type", "image/jpeg")
            setFixedLengthStreamingMode(jpeg.size)
        }
        conn.outputStream.use { it.write(jpeg) }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        Log.i(TAG, "generate http=$code body=${body.take(300)}")
        if (code !in 200..299) error("HTTP $code: ${body.take(120)}")
        return parseId(body)
    }

    /** 轮询直到完成，[onProgress] 会拿到状态文本。 */
    fun waitReady(
        id: String,
        timeoutMs: Long = 10 * 60 * 1000,
        onProgress: (String) -> Unit,
    ): Result<Unit> = runCatching {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val body = get("$BASE_URL/v1/status/$id")
            val json = runCatching { JSONObject(body) }.getOrNull()
            val state = json?.optString("status")
                ?: json?.optString("state")
                ?: body
            Log.i(TAG, "status=$state body=${body.take(200)}")
            onProgress(state)

            when {
                state.contains("fail", true) || state.contains("error", true) ->
                    error("重建失败：$state")
                state.contains("done", true) || state.contains("complete", true) ||
                    state.contains("success", true) || state.contains("ready", true) ||
                    json?.optBoolean("done") == true -> return@runCatching
            }
            Thread.sleep(2000)
        }
        error("重建超时")
    }

    /** 下载 _core.ply 到本地。 */
    fun download(id: String, dest: File): Result<File> =
        downloadUrl("$BASE_URL/v1/models/${id}_core.ply", dest)

    /** 获取任务状态 JSON（含 f_px 等相机参数，用于把切割投影回原图）。 */
    fun statusBody(id: String): Result<String> = runCatching { get("$BASE_URL/v1/status/$id") }

    /** 下载裁切后的 <id>_cut.ply。 */
    fun downloadCut(id: String, dest: File): Result<File> =
        downloadUrl("$BASE_URL/v1/models/${id}_cut.ply", dest)

    /** 下载服务端渲染的当前裁切结果预览图（PNG）。 */
    fun downloadPreview(id: String, dest: File): Result<File> =
        downloadUrl("$BASE_URL/v1/preview/$id.png?view=front&size=760", dest)

    /** 下单次平面裁切；point/normal 均为模型坐标系。返回保留的高斯点数。 */
    fun cut(
        id: String,
        point: List<Float>,
        normal: List<Float>,
        keepPositive: Boolean,
    ): Result<Int> = runCatching {
        val body = JSONObject().apply {
            put("id", id)
            put("keep_positive", keepPositive)
            put("point", JSONArray(point))
            put("normal", JSONArray(normal))
        }
        val text = postJson("/v1/cut", body)
        JSONObject(text).optInt("gaussians", 0)
    }

    /** 在预览图上画线裁切：line 为归一化图像坐标 [x1,y1,x2,y2]，keep_side=above/below/left/right。 */
    fun cut2d(id: String, line: List<Float>, keepSide: String): Result<Int> = runCatching {
        val body = JSONObject().apply {
            put("id", id)
            put("line", JSONArray(line))
            put("keep_side", keepSide)
            put("view", "front")
            put("size", 760)
        }
        val text = postJson("/v1/cut2d", body)
        JSONObject(text).optInt("gaussians", 0)
    }

    /**
     * 图文生图：以 [imageBytes]（PNG/JPEG，可空则用原始上传图）为底图，
     * 按 [prompt] 改图并自动排队做一次 SHARP 重建。返回新任务 id 与改图 URL。
     */
    fun edit(
        id: String,
        prompt: String,
        strength: Float = 0.55f,
        imageBytes: ByteArray? = null,
        removeBg: Boolean = false,
    ): Result<EditResult> = runCatching {
        val body = JSONObject().apply {
            put("id", id)
            put("prompt", prompt)
            put("strength", strength)
            if (imageBytes != null) {
                put("image_b64", Base64.encodeToString(imageBytes, Base64.NO_WRAP))
                put("remove_bg", removeBg)
            }
        }
        val text = postJson("/v1/edit", body)
        val json = JSONObject(text)
        val newId = json.optString("id")
        if (newId.isBlank()) error("响应里没有新任务 id: ${text.take(120)}")
        EditResult(newId, json.optString("edited_url"))
    }

    /** 下载改图结果（edited_url 为服务端相对路径）。 */
    fun downloadEdited(editedUrl: String, dest: File): Result<File> =
        downloadUrl(BASE_URL + editedUrl, dest)

    /** 删除服务端该任务的全部产物（App 里点垃圾桶时调用）。失败只记日志，不影响本地删除。 */
    fun deleteJob(id: String): Result<Unit> = runCatching {
        val body = JSONObject().apply { put("id", id) }
        postJson("/v1/delete", body)
        Unit
    }

    /** 撤销该任务的所有裁切，恢复原始模型。 */
    fun resetCut(id: String): Result<Unit> = runCatching {
        val body = JSONObject().apply {
            put("id", id)
            put("reset", true)
        }
        postJson("/v1/cut", body)
        Unit
    }

    private fun downloadUrl(url: String, dest: File): Result<File> = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 120_000
        }
        val code = conn.responseCode
        if (code !in 200..299) error("下载失败 HTTP $code")
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(dest)) {
            dest.delete()
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        Log.i(TAG, "downloaded $dest (${dest.length()} bytes)")
        dest
    }

    private fun postJson(path: String, json: JSONObject): String {
        val bytes = json.toString().toByteArray()
        val conn = (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 120_000
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            // 失败时打印完整 HTTP Code 与 error body：/v1/cut 的真实原因通常只在 body 里
            Log.e(TAG, "$path http=$code errorBody=$text")
            error("HTTP $code: ${text.take(500)}")
        }
        Log.i(TAG, "$path http=$code body=${text.take(300)}")
        return text
    }

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 30_000
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun parseId(body: String): String {
        val json = runCatching { JSONObject(body) }.getOrNull()
        val id = json?.optString("id")
            ?.takeIf { it.isNotBlank() }
            ?: json?.optString("task_id")?.takeIf { it.isNotBlank() }
            ?: json?.optString("model_id")?.takeIf { it.isNotBlank() }
            ?: json?.optString("job_id")?.takeIf { it.isNotBlank() }
        return id ?: error("响应里没有任务 id: ${body.take(120)}")
    }
}

/** 图文生图结果：新任务 id + 改图预览的相对 URL。 */
data class EditResult(val id: String, val editedUrl: String)
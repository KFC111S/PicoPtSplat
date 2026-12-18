package com.jiarui.photosplat.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val TAG = "PhotoSplat"

/** 服务上的 img2img 代理（Key 只在服务端，App 不持有）。地址来自统一配置，和 SHARP 同一服务。 */
private val img2imgUrl: String get() = ApiConfig.fullUrl("/v1/img2img")

/**
 * 图文生图（AI 改图）数据源。
 *
 * 走服务端代理：App 只发 {@code prompt + image_b64}，由 api_server.py 带 Key 调 OUO，
 * 轮询到结果后回传 Base64。云端失败直接抛错，不再用本地滤镜冒充 AI 结果。
 */
object ImageToImageRepository {

    /**
     * 生成风格化图片。云端失败直接抛错，不再用本地滤镜冒充 AI 结果
     * （之前云端很快返回 502 时，本地滤镜图会立刻显示，看起来像“结果没出来就放上去了”）。
     */
    suspend fun generateStyle(
        image: Bitmap,
        prompt: String,
        removeBg: Boolean = false,
    ): Bitmap = withContext(Dispatchers.IO) {
        try {
            requestRemote(image, prompt, removeBg).also {
                Log.i(TAG, "styled bitmap ready size=${it.width}x${it.height}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "img2img failed reason=${t.message}")
            throw t
        }
    }

    /** 调服务端 /v1/img2img：JPEG90（抠图时用 PNG）→ Base64 → 等待结果 → 解码 Bitmap。 */
    private fun requestRemote(image: Bitmap, prompt: String, removeBg: Boolean): Bitmap {
        // 可灵接口对过小参考图会直接 FAILED（实测 414x296 报“算法生图失败”，放大后正常）：
        // 短边不足 512 时先等比放大再上传
        val minSide = minOf(image.width, image.height)
        val input = if (minSide in 1 until 512) {
            val k = 512f / minSide
            Bitmap.createScaledBitmap(
                image,
                (image.width * k).toInt().coerceAtLeast(512),
                (image.height * k).toInt().coerceAtLeast(512),
                true,
            )
        } else {
            image
        }
        Log.i(TAG, "img2img request size=${input.width}x${input.height} original=${image.width}x${image.height} removeBg=$removeBg")
        val encoded = ByteArrayOutputStream().use { out ->
            if (removeBg) {
                input.compress(Bitmap.CompressFormat.PNG, 100, out)
            } else {
                input.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            out.toByteArray()
        }
        val body = JSONObject().apply {
            put("prompt", prompt)
            put("image_b64", Base64.encodeToString(encoded, Base64.NO_WRAP))
            if (removeBg) put("remove_bg", true)
        }.toString().toByteArray()

        val conn = (URL(img2imgUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            // 服务端最长轮询 180s，读超时要比它长
            readTimeout = 200_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("img2img HTTP $code: ${text.take(200)}")
            }
            val b64 = JSONObject(text).optString("image_b64")
            if (b64.isBlank()) error("img2img 返回缺少 image_b64")
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val out = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: error("img2img 结果解码失败")
            Log.i(TAG, "img2img success size=${out.width}x${out.height} bytes=${bytes.size}")
            return out
        } finally {
            conn.disconnect()
        }
    }
}

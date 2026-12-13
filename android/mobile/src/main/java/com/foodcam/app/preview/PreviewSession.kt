/**
 * @file PreviewSession.kt
 * @brief 接收开发板的局域网 MJPEG；支持主动取消，禁止公网地址与 HTTP 重定向。
 */
package com.foodcam.app.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.foodcam.app.model.FoodProtocol
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class PreviewSession {
    @Volatile private var call: Call? = null
    @Volatile private var stopped = false
    companion object {
    // 共享连接池与调度器，重连不会不断创建网络线程。
    private val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
    }

    fun stop() { stopped = true; call?.cancel() }

    /** 阻塞读取，必须由 IO 协程调用；每帧先检查尺寸，再解码。 */
    fun receive(address: String, onFrame: (Bitmap) -> Unit) {
        val ip = FoodProtocol.privateIp(address) ?: throw IOException("开发板地址无效")
        if (stopped) return
        val request = Request.Builder().url("http://$ip/stream").build()
        val requestCall = client.newCall(request)
        call = requestCall
        if (stopped) { requestCall.cancel(); return }
        requestCall.execute().use { response ->
            if (response.code == 503) throw IOException("设备正在识别，请稍候")
            if (!response.isSuccessful) throw IOException("预览服务返回 ${response.code}")
            if (response.header("Content-Type")?.startsWith("multipart/x-mixed-replace", true) != true)
                throw IOException("设备没有返回 MJPEG 视频流")
            val body = response.body ?: throw IOException("预览响应为空")
            val reader = MjpegReader(body.byteStream())
            while (!stopped) {
                val bytes = reader.nextFrame()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (options.outWidth !in 1..1280 || options.outHeight !in 1..1280)
                    throw IOException("视频尺寸不受支持")
                val frame = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("图像解码失败")
                if (!stopped) onFrame(frame)
            }
        }
    }
}

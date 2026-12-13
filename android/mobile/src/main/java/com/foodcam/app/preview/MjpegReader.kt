/**
 * @file MjpegReader.kt
 * @brief 有长度上限的 MJPEG 分帧器；按 Content-Length 读取，不依赖 TCP 数据块边界。
 */
package com.foodcam.app.preview

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

class MjpegReader(private val input: InputStream) {
    companion object { const val MAX_FRAME = 512 * 1024; const val MAX_HEADERS = 8192 }

    private fun line(): String {
        val bytes = ArrayList<Byte>()
        while (bytes.size < 1024) {
            val value = input.read()
            if (value < 0) throw EOFException("预览连接已关闭")
            if (value == 10) return bytes.toByteArray().toString(Charsets.US_ASCII).trimEnd('\r')
            bytes.add(value.toByte())
        }
        throw IOException("MJPEG 行头过长")
    }

    /** 拒绝缺少长度、超大帧和截断 JPEG，避免缓存无限增长或显示不完整图像。 */
    fun nextFrame(): ByteArray {
        var total = 0
        var boundary: String
        do { boundary = line(); total += boundary.length + 2
            if (total > MAX_HEADERS) throw IOException("未找到有效帧边界")
        } while (!boundary.startsWith("--"))
        if (boundary.endsWith("--")) throw EOFException("预览已暂停")
        var length: Int? = null
        var jpeg = false
        while (true) {
            val header = line(); total += header.length + 2
            if (total > MAX_HEADERS) throw IOException("MJPEG 头部过长")
            if (header.isEmpty()) break
            val pair = header.split(':', limit = 2)
            if (pair.size == 2) when (pair[0].trim().lowercase()) {
                "content-length" -> {
                    if (length != null) throw IOException("重复帧长度")
                    length = pair[1].trim().toIntOrNull() ?: throw IOException("帧长度无效")
                }
                "content-type" -> jpeg = pair[1].trim().equals("image/jpeg", ignoreCase = true)
            }
        }
        val size = length ?: throw IOException("缺少帧长度")
        if (!jpeg || size !in 4..MAX_FRAME) throw IOException("图像类型或大小无效")
        val frame = ByteArray(size)
        var position = 0
        while (position < size) {
            val count = input.read(frame, position, size - position)
            if (count <= 0) throw EOFException("JPEG 数据未接收完整")
            position += count
        }
        if (frame[0] != 0xff.toByte() || frame[1] != 0xd8.toByte() ||
            frame[size - 2] != 0xff.toByte() || frame[size - 1] != 0xd9.toByte())
            throw IOException("JPEG 起止标记错误")
        return frame
    }
}

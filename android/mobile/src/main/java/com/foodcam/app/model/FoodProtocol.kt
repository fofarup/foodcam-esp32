/**
 * @file FoodProtocol.kt
 * @brief 解析开发板的短消息和私有 IPv4；识别会话用于区分本次结果与重连读取的旧结果。
 */
package com.foodcam.app.model

import java.util.UUID

object FoodProtocol {
    fun uuid(suffix: Int): UUID = UUID.fromString("6e40000$suffix-b5a3-f393-e0a9-e50e24dcca9e")
    val labels = linkedMapOf("noodles" to "面条", "steamed_bun" to "馒头", "flatbread" to "饼",
        "rice" to "大米饭", "rice_porridge" to "大米粥", "millet_porridge" to "小米粥", "unknown" to "无法确定")

    sealed interface Message {
        data object Ready : Message
        data object Busy : Message
        data class Result(val label: String, val name: String) : Message
        data class Failure(val code: String, val description: String) : Message
        data object Invalid : Message
    }

    /** 不接受未知标签，不把传输错误解释成食物，也不显示模型置信度。 */
    fun parse(text: String): Message {
        if (text.length > 20 || text.any { it.code !in 32..126 }) return Message.Invalid
        return when {
            text == "READY" -> Message.Ready
            text == "BUSY" -> Message.Busy
            text.startsWith("OK:") -> labels[text.drop(3)]?.let { Message.Result(text.drop(3), it) } ?: Message.Invalid
            text.startsWith("ERR:") -> {
                val code = text.drop(4)
                val description = when (code) {
                    "CONFIG" -> "请在开发板中填写 API 密钥和模型 ID"
                    "CAMERA" -> "相机自检失败，请检查排线和硬件配置"
                    "CAPTURE" -> "拍照失败，请检查摄像头"
                    "WIFI" -> "开发板未联网，请检查 2.4GHz 热点"
                    "TIME" -> "设备校时失败，请检查互联网连接"
                    "RESPONSE" -> "模型未返回有效类别，请重新拍摄"
                    "API" -> "识别请求失败，请查看设备日志"
                    "HTTP_401", "HTTP_403" -> "API 鉴权失败，请检查密钥和模型权限"
                    "HTTP_429" -> "API 请求受限，请检查额度后稍后重试"
                    else -> if (code.matches(Regex("HTTP_[0-9]{3}"))) "云端请求失败（${code.drop(5)}）" else "设备错误：$code"
                }
                if (code.isEmpty()) Message.Invalid else Message.Failure(code, description)
            }
            else -> Message.Invalid
        }
    }

    /** 只允许数字形式的 RFC1918 地址，不解析域名或访问公网 URL。 */
    fun privateIp(raw: String): String? {
        val parts = raw.trim().split('.')
        if (parts.size != 4 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,2}")) }) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        if (numbers.any { it !in 0..255 }) return null
        val private = numbers[0] == 10 || (numbers[0] == 172 && numbers[1] in 16..31) ||
            (numbers[0] == 192 && numbers[1] == 168)
        return if (private) numbers.joinToString(".") else null
    }
}

/**
 * 只有发出 SNAP 后观察到 BUSY 的会话才把终态存为新记录。
 * 单纯连接后读取上次结果不会重复写入历史，也不会把旧结果标为本次成功。
 */
class RecognitionSession {
    var pending = false; private set
    var sawBusy = false; private set
    fun begin(): Boolean {
        if (pending) return false
        pending = true; sawBusy = false
        return true
    }
    fun observe(message: FoodProtocol.Message): Boolean {
        if (message is FoodProtocol.Message.Busy) { if (pending) sawBusy = true; return false }
        if (message is FoodProtocol.Message.Result || message is FoodProtocol.Message.Failure || message is FoodProtocol.Message.Ready) {
            val save = pending && sawBusy && message is FoodProtocol.Message.Result
            pending = false; sawBusy = false
            return save
        }
        return false
    }
    fun reset() { pending = false; sawBusy = false }
}

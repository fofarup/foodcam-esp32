/**
 * @file RgbLightState.kt
 * @brief 板载彩灯的设定值与五字节 BLE 编解码；亮度使用百分比，开关独立于颜色。
 */
package com.foodcam.app.model

data class RgbLightState(
    val red: Int = 255,
    val green: Int = 255,
    val blue: Int = 255,
    val brightness: Int = 30,
    val enabled: Boolean = false,
) {
    init {
        require(red in 0..255 && green in 0..255 && blue in 0..255) { "RGB must be within 0..255" }
        require(brightness in 0..100) { "Brightness must be within 0..100" }
    }

    /** 固定顺序 [R, G, B, 亮度百分比, 开关]，兼容默认 ATT MTU。 */
    fun encode(): ByteArray = byteArrayOf(red.toByte(), green.toByte(), blue.toByte(),
        brightness.toByte(), (if (enabled) 1 else 0).toByte())

    companion object {
        /** 严格校验长度和范围；有符号 Byte 必须先转换为无符号通道值。 */
        fun decode(data: ByteArray?): RgbLightState? {
            if (data == null || data.size != 5) return null
            val values = data.map { it.toInt() and 0xff }
            if (values[3] > 100 || values[4] > 1) return null
            return RgbLightState(values[0], values[1], values[2], values[3], values[4] == 1)
        }
    }
}

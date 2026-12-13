/**
 * @file RgbLightStateTest.kt
 * @brief 校验独立 RGB BLE 特征的五字节协议、颜色和亮度边界，以及非法数据拒绝行为。
 * 这些测试只验证数据编解码，不代表蓝牙链路或实物灯已完成验证。
 */
package com.foodcam.app.model

import org.junit.Assert.*
import org.junit.Test

class RgbLightStateTest {
    @Test fun defaultSettingIsWhiteAtThirtyPercentAndSwitchedOff() {
        val state = RgbLightState()

        assertEquals(RgbLightState(255, 255, 255, 30, false), state)
        assertArrayEquals(byteArrayOf(-1, -1, -1, 30, 0), state.encode())
    }

    @Test fun encodingKeepsFullUnsignedColorRangeAndWireOrder() {
        val state = RgbLightState(red = 255, green = 128, blue = 0, brightness = 100, enabled = true)

        // 固定协议顺序是 R、G、B、亮度百分比、开关，而不是灯珠内部的 GRB 顺序。
        assertArrayEquals(byteArrayOf(-1, -128, 0, 100, 1), state.encode())
    }

    @Test fun decodingTreatsColorBytesAsUnsigned() {
        assertEquals(
            RgbLightState(red = 0, green = 128, blue = 255, brightness = 100, enabled = true),
            RgbLightState.decode(byteArrayOf(0, -128, -1, 100, 1))
        )
    }

    @Test fun bothBrightnessEndpointsAreAccepted() {
        assertEquals(RgbLightState(12, 34, 56, 0, false),
            RgbLightState.decode(byteArrayOf(12, 34, 56, 0, 0)))
        assertEquals(RgbLightState(12, 34, 56, 100, false),
            RgbLightState.decode(byteArrayOf(12, 34, 56, 100, 0)))
    }

    @Test fun switchingOffPreservesSelectedColorAndBrightness() {
        val lit = RgbLightState(17, 128, 240, 73, true)
        val off = lit.copy(enabled = false)

        assertArrayEquals(byteArrayOf(17, -128, -16, 73, 0), off.encode())
        assertEquals(off, RgbLightState.decode(off.encode()))
        assertEquals(lit, off.copy(enabled = true))
    }

    @Test fun zeroBrightnessDoesNotChangeEnabledFlag() {
        val enabledAtZero = RgbLightState(255, 32, 8, 0, true)
        val disabledAtZero = enabledAtZero.copy(enabled = false)

        assertArrayEquals(byteArrayOf(-1, 32, 8, 0, 1), enabledAtZero.encode())
        assertEquals(enabledAtZero, RgbLightState.decode(enabledAtZero.encode()))
        assertEquals(disabledAtZero, RgbLightState.decode(disabledAtZero.encode()))
        assertNotEquals(enabledAtZero, disabledAtZero)
    }

    @Test fun validSettingsRoundTripInOneDefaultMtuPacket() {
        val colors = listOf(Triple(0, 0, 0), Triple(255, 255, 255), Triple(255, 0, 128), Triple(1, 127, 254))
        for ((red, green, blue) in colors) {
            for (brightness in listOf(0, 1, 30, 99, 100)) {
                for (enabled in listOf(false, true)) {
                    val state = RgbLightState(red, green, blue, brightness, enabled)
                    val packet = state.encode()
                    assertEquals(5, packet.size)
                    assertTrue(packet.size <= 20)
                    assertEquals(state, RgbLightState.decode(packet))
                }
            }
        }
    }

    @Test fun nullTruncatedAndExtendedPacketsAreRejected() {
        assertNull(RgbLightState.decode(null))
        for (size in listOf(0, 1, 2, 3, 4, 6, 20, 21)) {
            assertNull("Length $size must be rejected", RgbLightState.decode(ByteArray(size)))
        }
    }

    @Test fun brightnessAboveOneHundredIsRejected() {
        for (value in listOf(101, 127, 128, 255)) {
            assertNull("Brightness $value must be rejected",
                RgbLightState.decode(byteArrayOf(12, 34, 56, value.toByte(), 1)))
        }
    }

    @Test fun powerByteMustBeExactlyZeroOrOne() {
        for (value in listOf(2, 3, 127, 128, 255)) {
            assertNull("Power $value must be rejected",
                RgbLightState.decode(byteArrayOf(12, 34, 56, 50, value.toByte())))
        }
    }

    @Test fun constructorRejectsOutOfRangeColorChannels() {
        for (value in listOf(-1, 256)) {
            expectInvalidState { RgbLightState(red = value) }
            expectInvalidState { RgbLightState(green = value) }
            expectInvalidState { RgbLightState(blue = value) }
        }
    }

    @Test fun constructorRejectsOutOfRangeBrightness() {
        for (value in listOf(-1, 101, 255)) {
            expectInvalidState { RgbLightState(brightness = value) }
        }
    }

    private fun expectInvalidState(create: () -> RgbLightState) {
        try {
            create()
            fail("Out-of-range RGB settings must be rejected")
        } catch (_: IllegalArgumentException) {
            // 构造阶段拒绝越界，避免强转成 Byte 后绕回合法范围再发送。
        }
    }
}

/**
 * @file FoodBleManager.kt
 * @brief 使用 Nordic 请求队列连接一台 FoodCam；处理识别、IP 与独立的板载彩灯特征。
 * 扫描和运行时权限由上层管理，此处不阻塞 UI，也不重发可能已经执行的识别命令。
 */
package com.foodcam.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import com.foodcam.app.model.FoodProtocol
import com.foodcam.app.model.RgbLightState
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.observer.ConnectionObserver

@SuppressLint("MissingPermission")
class FoodBleManager(context: Context, private val events: Events) : BleManager(context) {
    interface Events {
        fun onConnection(ready: Boolean, text: String)
        fun onMessage(text: String, fromRead: Boolean)
        fun onAddress(address: String)
        fun onError(text: String)
        fun onWriteFailure()
        fun onRgbSupport(supported: Boolean)
        fun onRgbState(state: RgbLightState)
        fun onRgbError(text: String)
    }
    private var rx: BluetoothGattCharacteristic? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var ip: BluetoothGattCharacteristic? = null
    private var rgb: BluetoothGattCharacteristic? = null

    init {
        setConnectionObserver(object : ConnectionObserver {
            override fun onDeviceConnecting(device: BluetoothDevice) = events.onConnection(false, "正在连接设备…")
            override fun onDeviceConnected(device: BluetoothDevice) = events.onConnection(false, "正在订阅识别结果…")
            override fun onDeviceReady(device: BluetoothDevice) = events.onConnection(true, "设备已连接")
            override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) = events.onConnection(false, "连接失败（$reason），请重新扫描")
            override fun onDeviceDisconnecting(device: BluetoothDevice) = events.onConnection(false, "正在断开连接…")
            override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) = events.onConnection(false, "设备已断开，可重新扫描连接")
        })
    }

    override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
        val service = gatt.getService(FoodProtocol.uuid(1))
        rx = service?.getCharacteristic(FoodProtocol.uuid(2))
        tx = service?.getCharacteristic(FoodProtocol.uuid(3))
        ip = service?.getCharacteristic(FoodProtocol.uuid(4))
        // 彩灯是可选扩展；旧固件缺少该特征时，原有识别服务仍可正常连接。
        val candidate = service?.getCharacteristic(FoodProtocol.uuid(5))
        val required = BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE
        rgb = candidate?.takeIf { (it.properties and required) == required }
        return rx?.properties?.and(BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 && rx != null &&
            tx?.properties?.and(BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 && tx != null &&
            tx?.properties?.and(BluetoothGattCharacteristic.PROPERTY_READ) != 0
    }

    override fun initialize() {
        setNotificationCallback(tx).with { _, data ->
            events.onMessage(data.value?.toString(Charsets.US_ASCII).orEmpty(), false)
        }
        enableNotifications(tx).fail { _, status ->
            events.onError("无法订阅结果（$status），请重新连接")
            disconnect().enqueue()
        }.enqueue()
        readResult()
        readAddress()
        events.onRgbSupport(rgb != null)
        if (rgb != null) readRgb()
    }

    override fun onServicesInvalidated() { rx = null; tx = null; ip = null; rgb = null }

    fun connectTo(device: BluetoothDevice) {
        connect(device).retry(2, 250).timeout(15_000).enqueue()
    }

    fun snapshot() {
        writeCharacteristic(rx, "SNAP".toByteArray(Charsets.US_ASCII), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            .fail { _, _ -> events.onWriteFailure() }
            .invalid { events.onWriteFailure() }.enqueue()
    }

    fun readResult() {
        readCharacteristic(tx).with { _, data ->
            events.onMessage(data.value?.toString(Charsets.US_ASCII).orEmpty(), true)
        }.fail { _, status -> events.onError("读取设备状态失败（$status）") }.enqueue()
    }

    fun readAddress() {
        val characteristic = ip
        if (characteristic == null) { events.onAddress(""); return }
        readCharacteristic(characteristic).with { _, data ->
            events.onAddress(data.value?.toString(Charsets.US_ASCII).orEmpty())
        }.fail { _, _ -> events.onAddress("") }.enqueue()
    }

    /** 读取设备最后接受的灯光设定；它不是物理灯光传感器的反馈。 */
    fun readRgb() {
        val characteristic = rgb
        if (characteristic == null) { events.onRgbSupport(false); return }
        readCharacteristic(characteristic).with { _, data ->
            val state = RgbLightState.decode(data.value)
            if (state != null) events.onRgbState(state)
            else events.onRgbError("彩灯设定格式无效，请检查开发板固件")
        }.fail { _, status -> events.onRgbError("读取彩灯设定失败（$status），可刷新设备状态重试") }
            .invalid { events.onRgbError("彩灯暂不可用，请刷新设备状态或重新连接") }.enqueue()
    }

    /** 上层保证最多一个写请求在途；成功仅表示开发板已接受该设定。 */
    fun writeRgb(state: RgbLightState, complete: (Boolean, String?) -> Unit) {
        val characteristic = rgb
        if (characteristic == null) { complete(false, "当前固件不支持彩灯控制，请更新固件"); return }
        writeCharacteristic(characteristic, state.encode(), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            .done { complete(true, null) }
            .fail { _, status -> complete(false, "彩灯设定未确认（$status），请检查连接后再调整") }
            .invalid { complete(false, "彩灯暂不可用，请重新连接设备") }.enqueue()
    }
}

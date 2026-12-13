/**
 * @file FoodViewModel.kt
 * @brief 管理设备连接、识别、预览与本地记录，并限频发送独立的蓝牙彩灯设定。
 */
package com.foodcam.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.foodcam.app.ble.FoodBleManager
import com.foodcam.app.data.FoodRecord
import com.foodcam.app.data.HistoryStore
import com.foodcam.app.model.FoodProtocol
import com.foodcam.app.model.RecognitionSession
import com.foodcam.app.model.RgbLightState
import com.foodcam.app.preview.PreviewSession
import com.foodcam.app.preview.VideoRecording
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import kotlin.coroutines.resume

data class FoundDevice(val address: String, val name: String, val rssi: Int)
data class FoodUiState(
    val tab: Int = 0,
    val recording: Boolean = false,
    val recordingFinishing: Boolean = false,
    val recordingSeconds: Int = 0,
    val recordingMessage: String = "",
    val video: File? = null,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val scanning: Boolean = false,
    val devices: List<FoundDevice> = emptyList(),
    val status: String = "先连接你的 FoodCam",
    val address: String = "",
    val identifying: Boolean = false,
    val resultName: String = "下一餐，等你发现",
    val resultDetail: String = "识别结果将在这里显示",
    val resultSuccess: Boolean = false,
    val preview: Bitmap? = null,
    val previewText: String = "连接设备后，画面会出现在这里",
    val history: List<FoodRecord> = emptyList(),
    val showLicenses: Boolean = false,
    val rgbSupported: Boolean = false,
    val rgbReady: Boolean = false,
    val rgb: RgbLightState = RgbLightState(),
    val rgbStatus: String = "连接设备后，可通过蓝牙调节彩灯",
)

@SuppressLint("MissingPermission")
class FoodViewModel(application: Application) : AndroidViewModel(application), FoodBleManager.Events {
    private val store = HistoryStore(application)
    private val videoDir = File(application.filesDir, "videos")
    private val mutable = MutableStateFlow(FoodUiState())
    val ui = mutable.asStateFlow()
    private val adapter = application.getSystemService(BluetoothManager::class.java)?.adapter
    private var manager: FoodBleManager? = null
    private val discovered = mutableMapOf<String, BluetoothDevice>()
    private val session = RecognitionSession()
    private var scanJob: Job? = null
    private var addressJob: Job? = null
    private var timeoutJob: Job? = null
    private var previewJob: Job? = null
    @Volatile private var previewSession: PreviewSession? = null
    @Volatile private var previewKey: String? = null
    @Volatile private var recorder: VideoRecording? = null
    private var recordingTimer: Job? = null
    private var foreground = false
    private var generation = 0
    private var rgbSendJob: Job? = null
    private var pendingRgb: RgbLightState? = null
    private var rgbRevision = 0L
    private var rgbWriterToken = 0L
    private var lastRgbWriteAt = 0L

    init {
        viewModelScope.launch {
            val records = withContext(Dispatchers.IO) { store.load() }
            val latestVideo = withContext(Dispatchers.IO) {
                videoDir.listFiles()?.filter { it.isFile && it.extension == "mp4" }
                    ?.maxByOrNull { it.name }
            }
            mutable.update { it.copy(history = records, video = it.video ?: latestVideo) }
        }
    }

    companion object {
        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    fun permitted() = permissions().all { ContextCompat.checkSelfPermission(getApplication(), it) == PackageManager.PERMISSION_GRANTED }
    fun bluetoothEnabled() = permitted() && adapter?.isEnabled == true
    fun explain(text: String) { mutable.update { it.copy(status = text) } }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            viewModelScope.launch {
                val address = result.device.address
                discovered[address] = result.device
                val entry = FoundDevice(address, result.scanRecord?.deviceName ?: result.device.name ?: "FoodCam-S3", result.rssi)
                mutable.update { it.copy(devices = (it.devices.filterNot { old -> old.address == address } + entry).sortedByDescending { d -> d.rssi }) }
            }
        }
        override fun onScanFailed(errorCode: Int) {
            mutable.update { it.copy(scanning = false, status = "扫描失败（$errorCode），请检查蓝牙与附近设备权限") }
        }
    }

    /** 按服务 UUID 扫描，避免将其他蓝牙外设列入可连接设备。 */
    fun scan() {
        if (!permitted()) { explain("请允许附近设备权限"); return }
        if (mutable.value.connected || mutable.value.connecting) return
        if (!bluetoothEnabled()) { explain("请先开启手机蓝牙"); return }
        stopScan()
        discovered.clear()
        mutable.update { it.copy(scanning = true, devices = emptyList(), status = "正在寻找 FoodCam…") }
        runCatching {
            adapter?.bluetoothLeScanner?.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(FoodProtocol.uuid(1))).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        }.onFailure { mutable.update { it.copy(scanning = false, status = "扫描未启动，请检查蓝牙权限") } }
        scanJob = viewModelScope.launch {
            delay(12_000); stopScan()
            if (mutable.value.devices.isEmpty()) explain("未找到设备，请确认开发板已上电；旧版安卓还需开启定位服务")
        }
    }

    fun stopScan() {
        scanJob?.cancel(); scanJob = null
        if (permitted()) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        mutable.update { it.copy(scanning = false) }
    }

    /** 每次建立新连接使用新的管理器；旧连接回调通过代号隔离。 */
    fun connect(address: String) {
        val device = discovered[address] ?: return
        if (!permitted() || mutable.value.connecting || mutable.value.connected) return
        stopScan(); generation++
        val current = generation
        resetRgbWriter()
        manager?.close()
        val guardedEvents = object : FoodBleManager.Events {
            override fun onConnection(ready: Boolean, text: String) { if (current == generation) this@FoodViewModel.onConnection(ready, text) }
            override fun onMessage(text: String, fromRead: Boolean) { if (current == generation) this@FoodViewModel.onMessage(text, fromRead) }
            override fun onAddress(address: String) { if (current == generation) this@FoodViewModel.onAddress(address) }
            override fun onError(text: String) { if (current == generation) this@FoodViewModel.onError(text) }
            override fun onWriteFailure() { if (current == generation) this@FoodViewModel.onWriteFailure() }
            // 代号检查放在主线程协程内部，防止排队的旧连接回调改写新设备设定。
            override fun onRgbSupport(supported: Boolean) { viewModelScope.launch { if (current == generation) applyRgbSupport(supported) } }
            override fun onRgbState(state: RgbLightState) { viewModelScope.launch { if (current == generation) applyRgbState(state) } }
            override fun onRgbError(text: String) { viewModelScope.launch { if (current == generation) applyRgbError(text) } }
        }
        manager = FoodBleManager(getApplication(), guardedEvents)
        mutable.update { it.copy(connecting = true, status = "正在连接 FoodCam-S3…", preview = null, address = "",
            rgbSupported = false, rgbReady = false, rgb = RgbLightState(), rgbStatus = "连接后读取彩灯设定…") }
        manager?.connectTo(device)
    }

    fun disconnect() { if (permitted()) manager?.disconnect()?.enqueue() }

    override fun onConnection(ready: Boolean, text: String) {
        viewModelScope.launch {
            mutable.update { it.copy(connected = ready, status = text, connecting = !ready && (text.startsWith("正在连接") || text.startsWith("正在订阅"))) }
            if (ready) {
                addressJob?.cancel()
                addressJob = viewModelScope.launch { while (isActive) { manager?.readAddress(); delay(5000) } }
            } else {
                addressJob?.cancel(); timeoutJob?.cancel(); session.reset()
                resetRgbWriter()
                mutable.update { it.copy(address = "", identifying = false, preview = null, previewText = "设备未连接",
                    rgbSupported = false, rgbReady = false, rgbStatus = "连接设备后，可通过蓝牙调节彩灯") }
            }
            updatePreview()
        }
    }

    override fun onAddress(address: String) {
        viewModelScope.launch {
            val ip = FoodProtocol.privateIp(address).orEmpty()
            mutable.update { it.copy(address = ip) }
            if (ip.isEmpty()) mutable.update { it.copy(preview = null, previewText = "等待开发板获取 IP；请检查热点及固件版本") }
            updatePreview()
        }
    }

    override fun onMessage(text: String, fromRead: Boolean) {
        viewModelScope.launch {
            val message = FoodProtocol.parse(text)
            if (message is FoodProtocol.Message.Invalid) {
                if (text != "BOOT") explain("收到无效设备消息，可读取状态后重试")
                return@launch
            }
            val fresh = session.observe(message)
            when (message) {
                FoodProtocol.Message.Busy -> mutable.update { it.copy(identifying = true, status = "正在识别，请稍候…", previewText = "识别中 · 预览已暂停") }
                FoodProtocol.Message.Ready -> mutable.update { it.copy(identifying = false, status = "设备已就绪，可以拍照") }
                is FoodProtocol.Message.Failure -> mutable.update { it.copy(identifying = false, status = message.description, resultSuccess = false, resultName = "本次识别未完成", resultDetail = message.code) }
                is FoodProtocol.Message.Result -> {
                    mutable.update { it.copy(identifying = false, resultName = message.name,
                        resultDetail = if (fresh) "识别完成，已保存到本地记录" else "设备上次结果 · 未新增记录", resultSuccess = true,
                        status = if (fresh) "识别完成" else "已读取设备状态") }
                    if (fresh) {
                        val record = FoodRecord(UUID.randomUUID().toString(), message.label, System.currentTimeMillis())
                        val records = (listOf(record) + mutable.value.history).take(300)
                        val latestVideo = withContext(Dispatchers.IO) {
                videoDir.listFiles()?.filter { it.isFile && it.extension == "mp4" }
                    ?.maxByOrNull { it.name }
            }
            mutable.update { it.copy(history = records, video = it.video ?: latestVideo) }
                        if (!withContext(Dispatchers.IO) { store.save(records) }) explain("识别成功，但本地记录保存失败")
                    }
                }
                else -> Unit
            }
            if (!mutable.value.identifying) timeoutJob?.cancel()
            updatePreview()
        }
    }

    override fun onError(text: String) { viewModelScope.launch { explain(text) } }
    override fun onWriteFailure() {
        viewModelScope.launch {
            if (!session.sawBusy) session.reset()
            mutable.update { it.copy(identifying = session.pending, status = "拍照命令未确认，请读取设备状态；请勿连续重试") }
            manager?.readResult(); updatePreview()
        }
    }

    override fun onRgbSupport(supported: Boolean) { viewModelScope.launch { applyRgbSupport(supported) } }
    override fun onRgbState(state: RgbLightState) { viewModelScope.launch { applyRgbState(state) } }
    override fun onRgbError(text: String) { viewModelScope.launch { applyRgbError(text) } }

    private fun applyRgbSupport(supported: Boolean) {
        mutable.update { it.copy(rgbSupported = supported, rgbReady = false,
            rgbStatus = if (supported) "正在读取彩灯设定…" else "当前固件不支持彩灯控制，请更新开发板固件") }
    }

    private fun applyRgbState(state: RgbLightState) {
        // 只同步初次读取/重试结果；重复的旧读取不能把用户刚拖动的滑块拉回去。
        if (!mutable.value.rgbSupported || mutable.value.rgbReady || rgbRevision != 0L) return
        mutable.update { it.copy(rgb = state, rgbReady = true, rgbStatus = "已读取设备设定，可调整颜色与亮度") }
    }

    private fun applyRgbError(text: String) {
        mutable.update { it.copy(rgbStatus = text) }
    }

    /** 丢弃尚未发送的灯光设定，不把上一次连接的操作带到新连接。 */
    private fun resetRgbWriter() {
        rgbWriterToken++
        rgbSendJob?.cancel(); rgbSendJob = null
        pendingRgb = null; rgbRevision = 0; lastRgbWriteAt = 0
    }

    fun setRgbColor(red: Int, green: Int, blue: Int) {
        requestRgb(mutable.value.rgb.copy(red = red.coerceIn(0, 255), green = green.coerceIn(0, 255), blue = blue.coerceIn(0, 255)))
    }

    fun setRgbBrightness(brightness: Int) { requestRgb(mutable.value.rgb.copy(brightness = brightness.coerceIn(0, 100))) }
    fun setRgbEnabled(enabled: Boolean) { requestRgb(mutable.value.rgb.copy(enabled = enabled)) }

    private fun requestRgb(state: RgbLightState) {
        val current = mutable.value
        if (!current.connected || !current.rgbSupported || !current.rgbReady || state == current.rgb) return
        rgbRevision++
        pendingRgb = state
        mutable.update { it.copy(rgb = state, rgbStatus = "正在发送灯光设定…") }
        startRgbWriter()
    }

    /**
     * 最多一个写请求在途、一个最新设定待发；等待 ACK 时覆盖中间滑块值。
     * 写入开始时间至少间隔 100 ms，最后一次拖动的值也会在前一次完成后发送。
     */
    private fun startRgbWriter() {
        if (rgbSendJob?.isActive == true) return
        val owner = manager ?: return
        val currentGeneration = generation
        val token = ++rgbWriterToken
        rgbSendJob = viewModelScope.launch {
            try {
                while (isActive && currentGeneration == generation && mutable.value.connected) {
                    if (pendingRgb == null) break
                    val waitMs = (100 - (SystemClock.uptimeMillis() - lastRgbWriteAt)).coerceAtLeast(0)
                    if (waitMs > 0) delay(waitMs)
                    val next = pendingRgb ?: break
                    pendingRgb = null
                    val revision = rgbRevision
                    lastRgbWriteAt = SystemClock.uptimeMillis()
                    val result = suspendCancellableCoroutine<Pair<Boolean, String?>> { continuation ->
                        owner.writeRgb(next) { success, error ->
                            if (continuation.isActive) continuation.resume(success to error)
                        }
                    }
                    if (currentGeneration != generation || owner !== manager || !mutable.value.connected) break
                    if (revision == rgbRevision && pendingRgb == null) mutable.update {
                        it.copy(rgbStatus = if (result.first) "灯光设定已发送" else result.second ?: "彩灯设定未确认，请重新调整")
                    }
                }
            } finally {
                if (token == rgbWriterToken) rgbSendJob = null
            }
        }
    }

    fun toggleRecording() {
        if (recorder != null) {
            stopRecording()
            return
        }
        val state = mutable.value
        if (!foreground || state.tab != 0 || !state.connected || state.identifying ||
            state.preview == null || state.recordingFinishing) return
        val current = VideoRecording()
        recorder = current
        mutable.update { it.copy(recording = true, recordingSeconds = 0, recordingMessage = "") }
        val start = SystemClock.elapsedRealtime()
        recordingTimer = viewModelScope.launch {
            while (isActive) {
                delay(250)
                mutable.update { it.copy(recordingSeconds = ((SystemClock.elapsedRealtime() - start) / 1000).toInt()) }
            }
        }
        viewModelScope.launch {
            var file: File? = null
            try {
                val saved = withContext(Dispatchers.IO) {
                    check(videoDir.isDirectory || videoDir.mkdirs()) { "无法创建录像目录" }
                    val output = File(videoDir, "FoodCam_${System.currentTimeMillis()}.mp4")
                    val pending = File(videoDir, output.name + ".pending")
                    file = pending
                    current.write(pending)
                    check(pending.renameTo(output)) { "无法保存录像" }
                    file = null
                    output
                }
                mutable.update { it.copy(video = saved, recordingMessage = "视频已保存") }
            } catch (cancelled: CancellationException) {
                file?.delete()
                throw cancelled
            } catch (failure: Exception) {
                file?.delete()
                mutable.update { it.copy(recordingMessage = "录制失败：${failure.message.orEmpty().take(60)}") }
            } finally {
                current.stop()
                if (recorder === current) recorder = null
                recordingTimer?.cancel()
                mutable.update { it.copy(recording = false, recordingFinishing = false) }
            }
        }
    }

    private fun stopRecording() {
        val current = recorder ?: return
        recorder = null
        recordingTimer?.cancel()
        mutable.update { it.copy(recording = false, recordingFinishing = true) }
        current.stop()
    }

    fun identify() {
        if (mutable.value.recording || mutable.value.recordingFinishing) return
        if (!mutable.value.connected || mutable.value.identifying || !session.begin()) return
        mutable.update { it.copy(identifying = true, status = "正在发送拍照请求…", previewText = "识别中 · 预览已暂停") }
        updatePreview() // 先停止 HTTP，再写 SNAP，减少相机竞争。
        manager?.snapshot()
        timeoutJob?.cancel()
        timeoutJob = viewModelScope.launch {
            delay(90_000)
            explain("识别耗时较长，请读取设备状态确认；未自动重发命令")
            manager?.readResult()
        }
    }

    fun refresh() {
        if (mutable.value.connected) {
            manager?.readResult(); manager?.readAddress()
            if (mutable.value.rgbSupported && !mutable.value.rgbReady) manager?.readRgb()
        }
    }
    fun setTab(tab: Int) { mutable.update { it.copy(tab = tab) }; updatePreview() }
    fun setForeground(active: Boolean) {
        foreground = active
        if (!active) stopScan() else if (mutable.value.connected) refresh()
        updatePreview()
    }
    fun showLicenses(show: Boolean) { mutable.update { it.copy(showLicenses = show) } }

    /** 只在前台识别页拉流；离开页面、识别开始或断连时立即取消 socket。 */
    private fun updatePreview() {
        val state = mutable.value
        val key = state.address.takeIf { foreground && state.tab == 0 && state.connected && !state.identifying && it.isNotEmpty() }
        if (key == previewKey) return
        stopRecording()
        previewKey = key
        previewSession?.stop(); previewJob?.cancel()
        if (key == null) return
        // 在主线程确定会话归属，避免旧 IO 协程覆盖新连接的取消句柄。
        val stream = PreviewSession()
        previewSession = stream
        previewJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    mutable.update { it.copy(previewText = "正在连接摄像头…") }
                    stream.receive(key) { bitmap ->
                        if (isActive && previewSession === stream && previewKey == key) {
                            recorder?.offer(bitmap)
                            mutable.update { it.copy(preview = bitmap, previewText = "实时预览") }
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    withContext(Dispatchers.Main.immediate) { if (previewSession === stream) stopRecording() }
                    if (isActive && previewKey == key) mutable.update { it.copy(preview = null, previewText = "预览未连接：检查手机热点与开发板（${error.message.orEmpty().take(60)}）") }
                }
                delay(2000)
            }
        }
    }

    override fun onCleared() {
        stopRecording()
        generation++; stopScan(); previewSession?.stop()
        resetRgbWriter()
        manager?.close()
        super.onCleared()
    }
}

/**
 * @file FoodApp.kt
 * @brief 暖白深绿的 Compose 界面：首页真实预览、识别结果、持久历史与设备连接页面。
 * 所有状态来自 ViewModel，不使用示例设备、虚构准确率或演示识别结果。
 */
package com.foodcam.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.foodcam.app.FoodUiState
import com.foodcam.app.FoodViewModel
import com.foodcam.app.data.FoodRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Cream = Color(0xFFFAF8F2)
private val Green = Color(0xFF225440)
private val Ink = Color(0xFF253D31)
private val Muted = Color(0xFF68765F)
private val Soft = Color(0xFFECEFE3)

@Composable
fun FoodTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lightColorScheme(primary = Green, onPrimary = Cream,
        background = Cream, onBackground = Ink, surface = Cream, onSurface = Ink,
        surfaceVariant = Soft, onSurfaceVariant = Muted, outline = Color(0xFFD7DDCE)), content = content)
}

/** 生命周期只控制拉流与扫描；不会在 Activity 重建时创建新的识别请求。 */
@Composable
fun FoodApp(model: FoodViewModel, onScan: () -> Unit, onSettings: () -> Unit) {
    val state by model.ui.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) model.setForeground(true)
            if (event == Lifecycle.Event.ON_STOP) model.setForeground(false)
        }
        owner.lifecycle.addObserver(observer)
        model.setForeground(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { owner.lifecycle.removeObserver(observer); model.setForeground(false) }
    }
    Scaffold(containerColor = Cream, topBar = { BrandHeader(state) { model.setTab(2) } }, bottomBar = {
        NavigationBar(containerColor = Cream, tonalElevation = 0.dp) {
            listOf("识别" to Icons.Outlined.CropFree, "记录" to Icons.Outlined.History, "设备" to Icons.Outlined.CameraAlt).forEachIndexed { index, item ->
                NavigationBarItem(selected = state.tab == index, onClick = { model.setTab(index) },
                    icon = { Icon(item.second, contentDescription = null, modifier = Modifier.size(23.dp)) },
                    label = { Text(item.first) }, colors = NavigationBarItemDefaults.colors(selectedIconColor = Green,
                        selectedTextColor = Green, indicatorColor = Soft, unselectedIconColor = Muted, unselectedTextColor = Muted))
            }
        }
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (state.tab) {
                0 -> HomeScreen(state, model::identify, { model.setTab(1) }, model::refresh, model::toggleRecording)
                1 -> HistoryScreen(state.history)
                else -> DeviceScreen(state, onScan, model::stopScan, model::connect, model::disconnect,
                    model::refresh, onSettings, { model.showLicenses(true) },
                    model::setRgbColor, model::setRgbBrightness, model::setRgbEnabled)
            }
        }
    }
    if (state.showLicenses) LicenseDialog { model.showLicenses(false) }
}

@Composable
private fun BrandHeader(state: FoodUiState, onDevice: () -> Unit) {
    Row(Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(40.dp).background(Green, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.CropFree, null, tint = Cream, modifier = Modifier.size(25.dp))
            }
            Column {
                Text("FoodCam", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.7).sp)
                Text("食 物 识 别", fontSize = 10.sp, color = Muted)
            }
        }
        Surface(onClick = onDevice, shape = CircleShape, color = Soft) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.dp).background(if (state.connected) Color(0xFF52845C) else Color(0xFF979F8F), CircleShape))
                Text(if (state.connected) "设备已连接" else if (state.connecting) "连接中" else "连接设备", fontSize = 11.sp, color = Green)
                Icon(Icons.Outlined.ChevronRight, null, modifier = Modifier.size(14.dp), tint = Muted)
            }
        }
    }
}

@Composable
private fun Intro(eyebrow: String, title: String, description: String) {
    Column(Modifier.padding(top = 6.dp, bottom = 20.dp)) {
        Text(eyebrow, fontSize = 11.sp, color = Muted, letterSpacing = 1.sp)
        Text(title, fontSize = 27.sp, lineHeight = 37.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 7.dp, bottom = 5.dp), letterSpacing = (-0.8).sp)
        Text(description, fontSize = 12.sp, lineHeight = 19.sp, color = Muted)
    }
}

@Composable
private fun HomeScreen(state: FoodUiState, identify: () -> Unit, history: () -> Unit, refresh: () -> Unit, toggleRecording: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
        Intro("看见食物，认识每一餐", "这一餐，吃点什么？", "将食物放入画面，轻点下方开始识别。")
        CameraPreview(state)
        Row(Modifier.fillMaxWidth().padding(top = 11.dp, bottom = 18.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Outlined.Wifi, null, modifier = Modifier.size(13.dp), tint = Muted)
                Text("2.4GHz 手机热点", color = Muted, fontSize = 10.sp)
            }
            Text("保持光线充足", color = Muted, fontSize = 10.sp)
        }
        Button(onClick = identify, enabled = state.connected && !state.identifying && !state.recording && !state.recordingFinishing,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = RoundedCornerShape(17.dp)) {
            if (state.identifying) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Outlined.CropFree, null, modifier = Modifier.size(21.dp))
            Text(if (state.identifying) "正在识别…" else "拍照识别", Modifier.weight(1f), fontSize = 16.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Icon(Icons.Outlined.ArrowOutward, null, modifier = Modifier.size(17.dp))
        }
        val context = LocalContext.current
        OutlinedButton(onClick = toggleRecording,
            enabled = state.recording || (state.connected && state.preview != null &&
                !state.identifying && !state.recordingFinishing),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(when {
                state.recording -> "停止录制 · ${state.recordingSeconds / 60}:${(state.recordingSeconds % 60).toString().padStart(2, '0')}"
                state.recordingFinishing -> "正在保存视频…"
                else -> "开始录制"
            })
        }
        if (state.recordingMessage.isNotEmpty()) Text(state.recordingMessage, fontSize = 12.sp, color = Muted)
        state.video?.let { video ->
            TextButton(onClick = {
                try {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.videos", video)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "分享 FoodCam 视频"))
                } catch (_: Exception) {
                    Toast.makeText(context, "暂时无法分享这个视频", Toast.LENGTH_SHORT).show()
                }
            }) { Text("分享视频") }
        }
        Row(Modifier.fillMaxWidth().padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(state.status, Modifier.weight(1f), color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
            if (state.connected) IconButton(onClick = refresh, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Outlined.Refresh, "读取设备状态", tint = Green, modifier = Modifier.size(19.dp))
            }
        }
        Surface(color = Color(0xFFF0F0E6), shape = RoundedCornerShape(21.dp), modifier = Modifier.padding(top = 8.dp).fillMaxWidth()) {
            Row(Modifier.padding(17.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).background(Color(0xFFE2E8D6), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Restaurant, null, tint = Green, modifier = Modifier.size(21.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(if (state.resultSuccess) "识别结果" else "等待发现", fontSize = 10.sp, color = Muted)
                    Text(state.resultName, fontSize = if (state.resultSuccess) 24.sp else 16.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
                    Text(state.resultDetail, fontSize = 10.sp, lineHeight = 16.sp, color = Muted)
                }
                if (state.resultSuccess) Icon(Icons.Outlined.CheckCircle, null, tint = Green, modifier = Modifier.size(20.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 13.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("最近识别", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            TextButton(onClick = history) { Text("全部记录", fontSize = 11.sp); Icon(Icons.Outlined.ArrowForward, null, modifier = Modifier.size(13.dp)) }
        }
        if (state.history.isEmpty()) Text("还没有记录，完成一次识别后会自动保存。", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(bottom = 20.dp))
        else RecordRow(state.history.first())
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CameraPreview(state: FoodUiState) {
    Box(Modifier.fillMaxWidth().aspectRatio(1.36f).clip(RoundedCornerShape(25.dp)).background(Color(0xFF294536))) {
        val frame = state.preview
        if (frame != null) Image(frame.asImageBitmap(), "开发板摄像头实时画面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Videocam, null, tint = Color(0xFFCAD5BB), modifier = Modifier.size(40.dp))
            Text(state.previewText, color = Color(0xFFE3E9D8), fontSize = 12.sp, lineHeight = 20.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(13.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Surface(color = Color(0xB3183026), shape = CircleShape) {
                Text(if (state.identifying) "预览已暂停" else if (frame != null) "实时预览" else "等待画面",
                    fontSize = 10.sp, color = Cream, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
            Text("OV3660", color = Color(0xFFD9DFCB), fontSize = 10.sp, letterSpacing = 1.sp)
        }
        if (state.identifying) Box(Modifier.fillMaxSize().background(Color(0xAA183026)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Cream, strokeWidth = 2.dp)
                Text("正在识别这一餐", color = Cream, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun RecordRow(record: FoodRecord) {
    Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        Box(Modifier.size(42.dp).background(Color(0xFFEEE8D5), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Icon(if (record.label.contains("porridge")) Icons.Outlined.SoupKitchen else Icons.Outlined.Restaurant,
                null, tint = Color(0xFF90784D), modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(record.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA).format(Date(record.timestamp)),
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
        }
        Text("已记录", fontSize = 10.sp, color = Muted)
    }
}

@Composable
private fun HistoryScreen(records: List<FoodRecord>) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 22.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        item { Intro("每一餐，都有迹可循", "我的识别记录", "按时间记录食物名称，仅保存在这台手机。") }
        if (records.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 60.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(15.dp)) {
                Icon(Icons.Outlined.History, null, Modifier.size(45.dp), tint = Muted)
                Text("从下一餐开始记录", color = Ink, fontSize = 17.sp)
                Text("完成一次拍照识别后，结果会出现在这里。", fontSize = 12.sp, color = Muted)
            }
        }
        else {
            item { Text("最近 ${records.size} 条", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(vertical = 10.dp)) }
            items(records, key = { it.id }) { record -> RecordRow(record); HorizontalDivider(color = Color(0xFFE9E8DD)) }
        }
        item { Text("记录食物类别，不估算热量或营养。最多保留 300 条。", fontSize = 11.sp, color = Muted,
            modifier = Modifier.padding(top = 22.dp), lineHeight = 19.sp) }
    }
}

@Composable
private fun DeviceScreen(state: FoodUiState, scan: () -> Unit, stop: () -> Unit, connect: (String) -> Unit,
                         disconnect: () -> Unit, refresh: () -> Unit, settings: () -> Unit, licenses: () -> Unit,
                         rgbColor: (Int, Int, Int) -> Unit, rgbBrightness: (Int) -> Unit, rgbEnabled: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
        Intro("一台相机，连接每一餐", "我的设备", "手机热点负责画面，蓝牙负责控制与结果。")
        Surface(color = Soft, shape = RoundedCornerShape(25.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(73.dp).background(Color(0xFFDFE7D5), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.CameraAlt, null, tint = Green, modifier = Modifier.size(34.dp))
                }
                Text("FoodCam-S3", fontWeight = FontWeight.SemiBold, fontSize = 22.sp, modifier = Modifier.padding(top = 16.dp))
                Text("ESP32-S3 · OV3660", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
                Text(if (state.connected) "已连接" else if (state.connecting) "正在连接…" else "尚未连接", color = Green,
                    fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp, bottom = 13.dp))
                OutlinedButton(onClick = if (state.connected) disconnect else if (state.scanning) stop else scan,
                    enabled = !state.connecting, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(13.dp)) {
                    Text(if (state.connected) "断开连接" else if (state.scanning) "停止扫描" else "扫描并连接设备")
                }
            }
        }
        Text(state.status, fontSize = 12.sp, color = Muted, lineHeight = 19.sp, modifier = Modifier.padding(vertical = 14.dp))
        if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Green, trackColor = Soft)
        if (!state.connected && !state.connecting) state.devices.forEach { device ->
            Surface(onClick = { connect(device.address) }, color = Color(0xFFF0F0E6), shape = RoundedCornerShape(15.dp),
                modifier = Modifier.padding(vertical = 5.dp).fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("${device.address} · ${device.rssi} dBm", fontSize = 10.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                    }
                    Icon(Icons.Outlined.ChevronRight, "连接此设备", tint = Green)
                }
            }
        }
        RgbLightCard(state.rgb, state.connected, state.rgbSupported, state.rgbReady, state.rgbStatus,
            rgbColor, rgbBrightness, rgbEnabled)
        DetailRow(Icons.Outlined.Wifi, "手机热点", "请开启移动网络和 2.4GHz 热点，再让开发板连接。")
        DetailRow(Icons.Outlined.Bluetooth, "蓝牙控制", "照片通过 Wi-Fi 上传，蓝牙只传命令和结果。")
        if (state.connected) DetailRow(Icons.Outlined.Link, "预览地址", state.address.ifEmpty { "尚未获取 IP，请检查热点或更新固件" })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = settings) { Text("打开网络设置", fontSize = 12.sp) }
            if (state.connected) TextButton(onClick = refresh) { Text("刷新设备状态", fontSize = 12.sp) }
        }
        Text("首次使用需在开发板配置热点名称、密码和云端模型；APP 不保存 API 密钥。", fontSize = 11.sp,
            color = Muted, lineHeight = 19.sp, modifier = Modifier.padding(vertical = 10.dp))
        TextButton(onClick = licenses) { Icon(Icons.Outlined.Info, null, Modifier.size(15.dp)); Spacer(Modifier.width(6.dp)); Text("开源许可", fontSize = 11.sp) }
    }
}

@Composable
private fun DetailRow(icon: ImageVector, title: String, description: String) {
    Row(Modifier.padding(vertical = 13.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).background(Color(0xFFEEEDE3), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Muted, modifier = Modifier.size(19.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(description, fontSize = 11.sp, lineHeight = 18.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun LicenseDialog(dismiss: () -> Unit) {
    val context = LocalContext.current
    val text = remember { runCatching { context.assets.open("third-party-notices.txt").bufferedReader().use { it.readText() } }.getOrDefault("开源声明读取失败，请查看随工程提供的 THIRD_PARTY_NOTICES.md") }
    AlertDialog(onDismissRequest = dismiss, title = { Text("开源许可") },
        text = { Text(text, fontSize = 11.sp, modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = dismiss) { Text("知道了") } })
}

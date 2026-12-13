/**
 * @file MainActivity.kt
 * @brief 安卓界面入口：应用暖白深绿主题，处理蓝牙权限与开启请求，将交互交给 ViewModel。
 */
package com.foodcam.app

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.foodcam.app.ui.FoodApp
import com.foodcam.app.ui.FoodTheme

class MainActivity : ComponentActivity() {
    private val model: FoodViewModel by viewModels()
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) scanWithBluetooth()
        else model.explain("需要附近设备权限才能连接摄像头，请在系统权限设置中允许")
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (model.bluetoothEnabled()) model.scan() else model.explain("蓝牙尚未开启")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.light(0xfffaf8f2.toInt(), 0xfffaf8f2.toInt()),
            SystemBarStyle.light(0xfffaf8f2.toInt(), 0xfffaf8f2.toInt()))
        setContent {
            FoodTheme {
                FoodApp(model, onScan = {
                    if (model.permitted()) scanWithBluetooth() else permissionRequest.launch(FoodViewModel.permissions())
                }, onSettings = { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) })
            }
        }
    }

    /** 只有用户点击扫描后才请求开启蓝牙，不自动修改热点或蓝牙设置。 */
    private fun scanWithBluetooth() {
        if (model.bluetoothEnabled()) model.scan()
        else runCatching { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            .onFailure { model.explain("无法打开蓝牙，请前往系统设置检查蓝牙功能") }
    }
}

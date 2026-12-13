# FoodCam｜ESP32-S3 食物识别

用 OV3660 对准食物，在手机上看实时画面并点「拍照识别」。ESP32-S3 拍下新照片，上传到 DeepSeek 视觉接口，再把识别结果通过蓝牙发回手机。安卓端会显示中文类别并保存本地记录。

## 安卓实机界面

<p align="center">
  <a href="media/android-report-screens.png"><img src="media/android-report-screens.png" alt="FoodCam 实机截图：饼的识别结果、大米饭的历史记录、设备连接与板载彩灯设置" width="900"></a>
</p>

从左到右是识别、记录和设备三个页面。图来自课程设计报告图 4-4。左图的实机结果为「饼」，中间有「大米饭」的识别记录，右图展示了 FoodCam-S3 的连接状态和板载彩灯设置。

## 系统架构

```mermaid
flowchart LR
    Camera["OV3660 摄像头"] -->|JPEG| Board["ESP32-S3 N16R8"]
    App["FoodCam 安卓 APP"] <-->|"BLE 拍照指令、结果和预览地址"| Board
    Board -->|"局域网 HTTP / MJPEG 预览"| App
    Board <-->|"手机热点、HTTPS 图片识别"| Cloud["DeepSeek 视觉模型"]
```

- **识别六类主食**。面条、馒头、饼、大米饭、大米粥和小米粥。图片送到云端推理，模糊或不属于已知类别的画面可以返回「无法确定」。
- **实时取景和蓝牙控制**。安卓 APP 通过 BLE 发出拍照指令、接收结果和控制彩灯。实时画面走局域网 MJPEG，识别结束后恢复预览。安卓 1.2.0 增加了预览录像。
- **两项实机调试**。在开发板上通过双帧缓冲保留最新帧，并优化 JPEG 和 TCP 发送。串口记录中，早期窗口多数约 2–5 FPS，优化后有一段约 30 秒达到 20–23 FPS。识别端把 `rice (大米饭)` 和 `flatbread (饼)` 等回复归一化，解决了模型认对、手机却报响应错误的问题。 [调试记录与代码导读](docs/implementation.md)

## 从源码运行

在 Windows 上，把仓库放在全英文路径下可避免工具链的路径编码错误。

**ESP32-S3 固件**使用 ESP-IDF 5.4.4。在 ESP-IDF 终端中运行：

```powershell
cd firmware
idf.py set-target esp32s3
idf.py menuconfig
idf.py build
```

在 `Food recognition settings` 中填写自己的 2.4 GHz 热点账号、密码和 DeepSeek API Key，模型使用 `deepseek-flash`。然后用 `idf.py -p COM口 flash monitor` 烧录和看日志。摄像头与 RGB 引脚以对应开发板及 [BSP 配置](firmware/bsp/)为准。 [DeepSeek 图片输入文档](https://api-docs.deepseek.com/guides/vision/)

**安卓 APP**使用 Kotlin、Jetpack Compose 和 Nordic BLE。用 Android Studio 打开 [android](android/) 目录，使用 JDK 17 和 Android SDK 35，或从终端构建：

```powershell
cd android
.\gradlew.bat :mobile:assembleDebug :mobile:testDebugUnitTest
```

手机开启 2.4 GHz 热点并在设备页连接 `FoodCam-S3`，然后回识别页取景和拍照。

[固件源码](firmware/) · [安卓源码](android/) · [实现与调试记录](docs/implementation.md) · [安卓第三方许可](android/THIRD_PARTY_NOTICES.md)

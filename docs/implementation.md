# FoodCam 实现与调试记录

## 拍照识别是怎么跑通的

1. **连接与取景。** 手机开 2.4 GHz 热点。ESP32-S3 连上热点后提供 HTTP `/stream`，安卓端通过 BLE 读出开发板地址，从局域网接收 VGA（640×480）MJPEG 视频。
2. **拍照与上传。** 点「拍照识别」后，APP 暂停预览并经 BLE 写入 `SNAP`。固件把请求放入 FreeRTOS 队列，派工作任务取一张新 JPEG，以 Base64 图片块随提示词通过 HTTPS 发送。早期方案接豆包，报告所对应的实机联调版用了 DeepSeek V4.1 Flash，模型 ID 为 `deepseek-flash`。 [DeepSeek 图片输入文档](https://api-docs.deepseek.com/guides/vision/)
3. **结果与恢复。** 模型返回标签后，固件检查 JSON 和结束状态，把中英文回复转成同一种标签，例如 `OK:rice`。APP 把标签显示为「大米饭」，写入本次识别历史并重新打开预览。合法的 `unknown` 会显示「无法确定」，网络失败或响应格式错误会收到明确的错误状态。

## 一次具体的调试

白米饭和饼经常在手机上显示失败。串口日志里，两次 HTTP 请求都成功，模型分别回了 `rice (大米饭)` 和 `flatbread (饼)`。旧解析器只接受纯英文标签，带括注的结果没通过校验。调整提示词后，再让固件接受白名单中的英文、中文和匹配的中英组合，APP 的 BLE 协议继续使用统一标签。

报告记录的端到端正确显示率从约 5%–9% 提升到 90% 以上。这是当时的人工试拍估计，按手机最终是否正确显示计数。

预览早期在不少窗口约 2–5 FPS。固件用 PSRAM 双缓冲保留最新帧，合并每帧的发送数据，调整 TCP 发送和预览 JPEG 压缩。优化日志中有一段约 30 秒达到 20–23 FPS，统计的是**开发板成功发送 MJPEG 帧的速率**。APP 识别时会暂停预览，结束后再连接。

## 源码入口

| 功能 | 代码 |
| --- | --- |
| BLE 命令队列、拍照任务、响应 | [main.c](../firmware/main/main.c) · [ble_link.c](../firmware/bsp/ble_link.c) |
| 相机和 MJPEG | [camera_board.c](../firmware/bsp/camera_board.c) · [preview_server.c](../firmware/bsp/preview_server.c) |
| 模型请求、标签校验与归一化 | [recognizer.c](../firmware/bsp/recognizer.c) · [food_result.c](../firmware/bsp/food_result.c) |
| 安卓页面、预览状态、结果记录 | [FoodApp.kt](../android/mobile/src/main/java/com/foodcam/app/ui/FoodApp.kt) · [FoodViewModel.kt](../android/mobile/src/main/java/com/foodcam/app/FoodViewModel.kt) · [HistoryStore.kt](../android/mobile/src/main/java/com/foodcam/app/data/HistoryStore.kt) |
| 安卓预览分帧和录像 | [MjpegReader.kt](../android/mobile/src/main/java/com/foodcam/app/preview/MjpegReader.kt) · [VideoRecording.kt](../android/mobile/src/main/java/com/foodcam/app/preview/VideoRecording.kt) |

项目采用乐鑫 ESP32 摄像头驱动与 ESP-IDF NimBLE，摄像头选脚参考 Freenove ESP32-S3 WROOM 板。安卓使用 Nordic BLE 管理 GATT 请求。 [ESP32 Camera](https://github.com/espressif/esp32-camera/tree/v2.1.3) · [Freenove](https://github.com/Freenove/Freenove_ESP32_S3_WROOM_Board) · [Nordic Android BLE Library](https://github.com/NordicSemiconductor/Android-BLE-Library)

## 发布前验证

在 Windows 的英文路径下，用公开配置完成了 ESP-IDF 5.4.4 固件构建和安卓 1.2.0 的调试 APK 构建。安卓协议、MJPEG 和 RGB 共 21 项单元测试通过，Lint 为零错误、3 条警告。历史实机结果来自报告和当时的联调记录。本轮验证覆盖编译和离线测试，未重新烧录、连接手机或调用云端识别接口。

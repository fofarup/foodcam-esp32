# 功能组件：编译相机、网络、云端识别、结果解析、RGB 灯与手机 BLE 模块。
# 当前目录的头文件作为公共接口，main 只需依赖 bsp。
idf_component_register(
    SRCS "camera_board.c" "network.c" "recognizer.c" "food_result.c" "ble_link.c" "preview_server.c" "rgb_light.c"
    INCLUDE_DIRS "."
    REQUIRES esp32-camera esp_wifi esp_event esp_netif nvs_flash
             esp_http_client esp_http_server esp-tls mbedtls json bt esp_psram esp_timer led_strip esp_driver_gpio)

/**
 * @file main.c
 * @brief 应用入口与流程调度。初始化系统和各功能模块，通过命令队列串行执行拍照识别，
 * 将结果或错误交给 BLE 模块发送，并记录本次处理耗时。
 */
#include <stdio.h>
#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "nvs_flash.h"
#include "camera_board.h"
#include "network.h"
#include "recognizer.h"
#include "food_result.h"
#include "ble_link.h"
#include "preview_server.h"
#include "rgb_light.h"
#include "sdkconfig.h"

static QueueHandle_t requests;
static portMUX_TYPE busy_lock = portMUX_INITIALIZER_UNLOCKED;
static bool busy;
static esp_err_t camera_status, network_status;
/**
 * 接受一次拍照请求；忙碌或入队失败返回 false。
 * 此函数在 BLE 回调中执行，只进行状态检查和非阻塞入队，不拍照或访问网络。
 */
static bool request_snapshot(void)
{
    // BLE 回调与识别任务会同时访问 busy，检查和置位必须在同一临界区内完成。
    portENTER_CRITICAL(&busy_lock);
    bool accepted = !busy;
    if (accepted) busy = true;
    portEXIT_CRITICAL(&busy_lock);
    if (!accepted) return false;
    food_camera_pause_preview(true);
    uint8_t command = 1;
    if (xQueueSend(requests, &command, 0) != pdTRUE) {
        portENTER_CRITICAL(&busy_lock); busy = false; portEXIT_CRITICAL(&busy_lock);
        food_camera_pause_preview(false);
        return false;
    }
    return true;
}
/** 工作任务：串行处理识别请求，所有成功/失败出口都归还相机帧并解除忙碌。 */
static void recognition_task(void *arg)
{
    uint8_t command;
    while (xQueueReceive(requests, &command, portMAX_DELAY) == pdTRUE) {
        int64_t start = esp_timer_get_time();
        camera_fb_t *fb = NULL;
        char label[24] = {0}, reply[21] = "ERR:API";
        int http_status = 0;
        // 先报告忙碌，再检查配置与网络；检查失败也会返回明确终态。
        food_ble_publish("BUSY");
        if (camera_status != ESP_OK) { snprintf(reply, sizeof(reply), "ERR:CAMERA"); goto done; }
        if (!strlen(CONFIG_FOOD_API_KEY) || !strlen(CONFIG_FOOD_MODEL)) {
            snprintf(reply, sizeof(reply), "ERR:CONFIG"); goto done;
        }
        if (network_status != ESP_OK || !food_network_wait(15000)) {
            snprintf(reply, sizeof(reply), "ERR:WIFI"); goto done;
        }
        // TLS 证书校验依赖有效时间，最多额外等待约 10 秒，不关闭证书校验。
        for (int i = 0; i < 100 && !food_network_time_ready(); i++) vTaskDelay(pdMS_TO_TICKS(100));
        if (!food_network_time_ready()) { snprintf(reply, sizeof(reply), "ERR:TIME"); goto done; }
        // 先归还可能较旧的缓冲帧，再取当前画面，减少场景切换后的旧图影响。
        fb = food_camera_acquire(true, 5000);
        if (!fb) { snprintf(reply, sizeof(reply), "ERR:CAPTURE"); goto done; }
        ESP_LOGI("foodcam", "JPEG %ux%u, %u bytes", (unsigned)fb->width,
                 (unsigned)fb->height, (unsigned)fb->len);
        esp_err_t err = food_recognize(fb, label, sizeof(label), &http_status);
        if (err == ESP_OK) {
            snprintf(reply, sizeof(reply), "OK:%.17s", label);
            ESP_LOGI("foodcam", "Result: %s (%s)", label, food_label_chinese(label));
        } else {
            if (http_status && http_status != 200) snprintf(reply, sizeof(reply), "ERR:HTTP_%d", http_status);
            else if (err == ESP_ERR_INVALID_RESPONSE) snprintf(reply, sizeof(reply), "ERR:RESPONSE");
            else snprintf(reply, sizeof(reply), "ERR:API");
            ESP_LOGW("foodcam", "Recognition failed: %s HTTP=%d", esp_err_to_name(err), http_status);
        }
// 无论在哪个阶段失败，都从这里统一清理本次持有的资源。
done:
        if (fb) food_camera_release(fb);
        food_camera_pause_preview(false);
        ESP_LOGI("foodcam", "Request duration: %lld ms", (esp_timer_get_time() - start) / 1000);
        portENTER_CRITICAL(&busy_lock); busy = false; portEXIT_CRITICAL(&busy_lock);
        // 先归还相机和恢复预览，再发布终态，APP 收到结果后可以立即重开视频流。
        food_ble_publish(reply);
    }
}
/** ESP-IDF 启动入口：按 NVS、RGB、相机、网络、识别任务、BLE 的顺序初始化。 */
void app_main(void)
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase()); err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);
    // 彩灯失败单独记录，不影响相机、网络和识别服务继续启动。
    esp_err_t rgb_status = food_rgb_init();
    ESP_LOGI("foodcam", "RGB initialization: %s", esp_err_to_name(rgb_status));
    requests = xQueueCreate(1, sizeof(uint8_t));
    if (!requests) { ESP_LOGE("foodcam", "Cannot create command queue"); return; }
    camera_status = food_camera_init();
    ESP_LOGI("foodcam", "Camera self-check: %s", esp_err_to_name(camera_status));
    network_status = food_network_init();
    ESP_LOGI("foodcam", "Wi-Fi initialization: %s", esp_err_to_name(network_status));
    if (network_status == ESP_OK && camera_status == ESP_OK) {
        esp_err_t preview = food_preview_start();
        ESP_LOGI("foodcam", "Preview initialization: %s", esp_err_to_name(preview));
    }
    // 先保证处理任务就绪，再开放 BLE 命令，避免请求无人消费。
    if (xTaskCreate(recognition_task, "recognition", 12288, NULL, 4, NULL) != pdPASS) {
        ESP_LOGE("foodcam", "Cannot create recognition task"); return;
    }
    ESP_ERROR_CHECK(food_ble_init(request_snapshot));
    food_ble_publish(camera_status == ESP_OK ? "READY" : "ERR:CAMERA");
    ESP_LOGI("foodcam", "BLE FoodCam-S3: subscribe to TX, write SNAP to RX");
}

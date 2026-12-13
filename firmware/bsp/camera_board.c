/**
 * @file camera_board.c
 * @brief OV3660 相机板级适配。集中维护相机 GPIO、JPEG 参数与 PSRAM 检查，
 * 双缓冲连续采集并保留最新帧，拍照按时间戳过滤旧帧；初始化后预热曝光和白平衡。
 */
#include "camera_board.h"
#include "esp_log.h"
#include "esp_psram.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/semphr.h"

enum { PREVIEW_JPEG_QUALITY = 16, SNAPSHOT_JPEG_QUALITY = 12 };

static SemaphoreHandle_t camera_mutex;
static bool initialized;
static bool preview_paused;
static portMUX_TYPE preview_lock = portMUX_INITIALIZER_UNLOCKED;

/** 初始化一次相机并预热；失败返回错误码，由应用层决定如何提示。 */
esp_err_t food_camera_init(void)
{
    // JPEG 帧缓冲放在外部内存中；容量不满足条件时不启动相机。
    if (!esp_psram_is_initialized() || esp_psram_get_size() < 4 * 1024 * 1024) {
        ESP_LOGE("camera", "PSRAM missing or too small; check N16R8 octal configuration");
        return ESP_ERR_NO_MEM;
    }
    // 相机引脚参考 Freenove/S3-EYE 配置，不代表实物板卡身份一致。
    // N16R8 + 商家资料对应接线；-1 表示没有独立连接的控制引脚。
    camera_config_t c = {
        .pin_pwdn = -1, .pin_reset = -1,
        .pin_xclk = 15, .pin_sccb_sda = 4, .pin_sccb_scl = 5,
        .pin_d0 = 11, .pin_d1 = 9, .pin_d2 = 8, .pin_d3 = 10,
        .pin_d4 = 12, .pin_d5 = 18, .pin_d6 = 17, .pin_d7 = 16,
        .pin_vsync = 6, .pin_href = 7, .pin_pclk = 13,
        .xclk_freq_hz = 20000000,
        .ledc_timer = LEDC_TIMER_0, .ledc_channel = LEDC_CHANNEL_0,
        // 直接采集 JPEG，避免 RGB 原图转换增加内存峰值。
        .pixel_format = PIXFORMAT_JPEG, .frame_size = FRAMESIZE_VGA,
        // 双缓冲让相机连续采集；LATEST 队列满时丢旧帧，避免排队增加预览延迟。
        .jpeg_quality = PREVIEW_JPEG_QUALITY, .fb_count = 2,
        .fb_location = CAMERA_FB_IN_PSRAM, .grab_mode = CAMERA_GRAB_LATEST,
    };
    esp_err_t err = esp_camera_init(&c);
    if (err != ESP_OK) return err;
    sensor_t *sensor = esp_camera_sensor_get();
    ESP_LOGI("camera", "Sensor PID=0x%04x, PSRAM=%u bytes; 2 frame buffers, grab latest",
             sensor->id.PID, (unsigned)esp_psram_get_size());
    // 丢弃预热帧，让自动曝光与白平衡有机会稳定后再接受识别。
    for (int i = 0; i < 3; i++) {
        camera_fb_t *fb = esp_camera_fb_get();
        if (!fb) { esp_camera_deinit(); return ESP_FAIL; }
        esp_camera_fb_return(fb);
        vTaskDelay(pdMS_TO_TICKS(100));
    }
    camera_mutex = xSemaphoreCreateMutex();
    if (!camera_mutex) { esp_camera_deinit(); return ESP_ERR_NO_MEM; }
    initialized = true;
    return ESP_OK;
}

/** 只更新标志，不等待相机锁，可安全地从 BLE 请求回调调用。 */
void food_camera_pause_preview(bool paused)
{
    portENTER_CRITICAL(&preview_lock);
    preview_paused = paused;
    portEXIT_CRITICAL(&preview_lock);
}

bool food_camera_preview_paused(void)
{
    portENTER_CRITICAL(&preview_lock);
    bool paused = preview_paused;
    portEXIT_CRITICAL(&preview_lock);
    return paused;
}

/** 锁覆盖帧的完整持有期，串行协调预览和识别两个消费者。 */
camera_fb_t *food_camera_acquire(bool fresh, unsigned timeout_ms)
{
    if (!initialized || xSemaphoreTake(camera_mutex, pdMS_TO_TICKS(timeout_ms)) != pdTRUE)
        return NULL;
    // 在相机锁内切换压缩参数。连续预览时无需重复写寄存器。
    sensor_t *sensor = esp_camera_sensor_get();
    int quality = fresh ? SNAPSHOT_JPEG_QUALITY : PREVIEW_JPEG_QUALITY;
    if (sensor->status.quality != quality && sensor->set_quality(sensor, quality) != 0) {
        ESP_LOGW("camera", "Failed to set JPEG quality to %d", quality);
        xSemaphoreGive(camera_mutex);
        return NULL;
    }
    if (!fresh) {
        camera_fb_t *frame = esp_camera_fb_get();
        if (!frame) xSemaphoreGive(camera_mutex);
        return frame;
    }
    // 双缓冲中可能同时存在排队旧帧和已经开始采集的另一帧，不能只丢一帧。
    // cutoff 只记录一次；timestamp 与 esp_timer 同源，表示该帧 DMA 采集开始时刻。
    int64_t cutoff_us = esp_timer_get_time();
    int64_t deadline_us = cutoff_us + (int64_t)timeout_ms * 1000;
    while (esp_timer_get_time() < deadline_us) {
        if (!esp_camera_available_frames()) {
            vTaskDelay(1);
            continue;
        }
        // available_frames 是快照。底层 get 自带约 4 秒等待，外层截止不能中断它。
        camera_fb_t *frame = esp_camera_fb_get();
        if (!frame) break;
        int64_t captured_us = (int64_t)frame->timestamp.tv_sec * 1000000 + frame->timestamp.tv_usec;
        if (captured_us >= cutoff_us && esp_timer_get_time() < deadline_us)
            return frame;
        esp_camera_fb_return(frame);
    }
    xSemaphoreGive(camera_mutex);
    return NULL;
}

void food_camera_release(camera_fb_t *frame)
{
    if (!frame) return;
    esp_camera_fb_return(frame);
    xSemaphoreGive(camera_mutex);
}

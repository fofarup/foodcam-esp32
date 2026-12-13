/**
 * @file preview_server.c
 * @brief 通过 HTTP /stream 输出目标 60 FPS 的 MJPEG；合并每帧数据并启用低延迟 TCP，
 * 复制 JPEG 后归还相机，避免慢客户端持有相机锁；记录取图、打包及发送耗时。
 * 识别期间终止预览连接，APP 在终态后重新打开预览。
 */
#include "preview_server.h"
#include "camera_board.h"
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <errno.h>
#include "esp_http_server.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "lwip/sockets.h"
#include "sdkconfig.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"

#define PREVIEW_LIMIT (512 * 1024)
#define PREVIEW_TARGET_FPS 60
// 向上取整为 16667 us；这是发送节奏上限，取图或网络较慢时不会补发积压帧。
#define PREVIEW_FRAME_INTERVAL_US ((1000000LL + PREVIEW_TARGET_FPS - 1) / PREVIEW_TARGET_FPS)
#define BOUNDARY "foodcam-frame"

typedef struct {
    int64_t started_us;
    unsigned frames;
    uint64_t acquire_us, copy_us, send_us, jpeg_bytes;
} preview_stats_t;

/** 每约 5 秒记录成功发送帧的平均开销，供实机区分相机等待和网络阻塞。 */
static void log_preview_stats(preview_stats_t *stats, int64_t now)
{
    unsigned fps_tenths = (unsigned)((int64_t)stats->frames * 10000000 / (now - stats->started_us));
    wifi_ap_record_t ap;
    char rssi[16] = "n/a";
    if (esp_wifi_sta_get_ap_info(&ap) == ESP_OK)
        snprintf(rssi, sizeof(rssi), "%ddBm", (int)ap.rssi);
    // copy 包含缓冲扩容、multipart 打包和归还相机；send 包含 TCP 发送等待。
    // 发送成功不等于手机已经解码或显示，不能据此声称屏幕达到了同样 FPS。
    double frame_ms = (double)stats->frames * 1000.0;
    ESP_LOGI("preview", "MJPEG send rate: %u.%u FPS; target %u; "
             "avg acquire=%.1fms copy=%.1fms send=%.1fms jpeg=%uB rssi=%s "
             "heap=%uB largest=%uB",
             fps_tenths / 10, fps_tenths % 10, (unsigned)PREVIEW_TARGET_FPS,
             (double)stats->acquire_us / frame_ms, (double)stats->copy_us / frame_ms,
             (double)stats->send_us / frame_ms, (unsigned)(stats->jpeg_bytes / stats->frames), rssi,
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
             (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
    *stats = (preview_stats_t){ .started_us = now };
}

/** 在 esp_timer 任务中唤醒预览任务；回调不取图、不发送网络数据。 */
static void frame_interval_elapsed(void *arg)
{
    xSemaphoreGive((SemaphoreHandle_t)arg);
}

/** 只有一个服务器任务消费相机预览；不设置跨网络重定向或无限缓冲。 */
static esp_err_t stream_handler(httpd_req_t *req)
{
    if (food_camera_preview_paused()) {
        httpd_resp_set_status(req, "503 Service Unavailable");
        return httpd_resp_send(req, "Recognition in progress", HTTPD_RESP_USE_STRLEN);
    }
    // 避免小块 HTTP 数据因 Nagle 合并而等待；选项失败时继续预览并保留诊断信息。
    int socket_fd = httpd_req_to_sockfd(req);
    int no_delay = 1;
    if (setsockopt(socket_fd, IPPROTO_TCP, TCP_NODELAY, &no_delay, sizeof(no_delay)) != 0)
        ESP_LOGW("preview", "Cannot enable TCP_NODELAY: errno=%d", errno);
    // 打印实际编译值，便于实机确认运行的是扩大 TCP 发送缓冲后的固件。
    ESP_LOGI("preview", "Transport: TCP sndbuf=%uB", (unsigned)CONFIG_LWIP_TCP_SND_BUF_DEFAULT);
    // 当前系统 tick 为 10 ms，使用微秒定时器等待，避免 16.67 ms 被 tick 截断。
    SemaphoreHandle_t interval_elapsed = xSemaphoreCreateBinary();
    if (!interval_elapsed)
        return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "Preview timer unavailable");
    esp_timer_handle_t interval_timer = NULL;
    esp_timer_create_args_t timer_config = {
        .callback = frame_interval_elapsed, .arg = interval_elapsed,
        .dispatch_method = ESP_TIMER_TASK, .name = "preview_frame",
    };
    esp_err_t err = esp_timer_create(&timer_config, &interval_timer);
    if (err != ESP_OK) {
        vSemaphoreDelete(interval_elapsed);
        return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "Preview timer unavailable");
    }
    httpd_resp_set_type(req, "multipart/x-mixed-replace;boundary=" BOUNDARY);
    httpd_resp_set_hdr(req, "Cache-Control", "no-store");
    uint8_t *packet = NULL;
    size_t capacity = 0;
    preview_stats_t stats = { .started_us = esp_timer_get_time() };
    while (!food_camera_preview_paused()) {
        int64_t frame_start = esp_timer_get_time();
        camera_fb_t *frame = food_camera_acquire(false, 250);
        if (!frame) { err = ESP_FAIL; break; }
        int64_t acquired_at = esp_timer_get_time();
        size_t length = frame->len;
        if (!length || length > PREVIEW_LIMIT || frame->format != PIXFORMAT_JPEG) {
            food_camera_release(frame); err = ESP_ERR_INVALID_SIZE; break;
        }
        char header[112];
        int count = snprintf(header, sizeof(header),
            "--" BOUNDARY "\r\nContent-Type: image/jpeg\r\nContent-Length: %u\r\n\r\n", (unsigned)length);
        if (count < 0 || (size_t)count >= sizeof(header)) {
            food_camera_release(frame); err = ESP_ERR_INVALID_SIZE; break;
        }
        size_t packet_length = (size_t)count + length + 2;
        if (packet_length > capacity) {
            uint8_t *larger = heap_caps_realloc(packet, packet_length, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            if (!larger) { food_camera_release(frame); err = ESP_ERR_NO_MEM; break; }
            packet = larger; capacity = packet_length;
        }
        // multipart 头、JPEG、CRLF 合为一次 HTTP chunk；JPEG 仍只复制一次。
        memcpy(packet, header, (size_t)count);
        memcpy(packet + count, frame->buf, length);
        memcpy(packet + count + length, "\r\n", 2);
        food_camera_release(frame);
        int64_t copied_at = esp_timer_get_time();
        // BLE 可能在复制期间接受 SNAP；暂停后不再主动发送新的一帧。
        if (food_camera_preview_paused()) break;
        err = httpd_resp_send_chunk(req, (const char *)packet, packet_length);
        if (err != ESP_OK) {
            // 失败帧不计入下方成功帧均值；半帧已可能上网，不能重发或继续拼下一帧。
            ESP_LOGW("preview", "Stream send failed: %s after %lldms; JPEG=%uB",
                     esp_err_to_name(err), (long long)((esp_timer_get_time() - copied_at) / 1000),
                     (unsigned)length);
            break;
        }
        int64_t now = esp_timer_get_time();
        stats.frames++;
        stats.acquire_us += acquired_at - frame_start;
        stats.copy_us += copied_at - acquired_at;
        stats.send_us += now - copied_at;
        stats.jpeg_bytes += length;
        if (now - stats.started_us >= 5000000) log_preview_stats(&stats, now);
        // 把取图、复制、发送和日志耗时计入帧周期，只等待剩余时间。
        int64_t remaining = PREVIEW_FRAME_INTERVAL_US - (esp_timer_get_time() - frame_start);
        if (remaining > 0) {
            err = esp_timer_start_once(interval_timer, (uint64_t)remaining);
            if (err != ESP_OK) break;
            xSemaphoreTake(interval_elapsed, portMAX_DELAY);
        }
    }
    esp_timer_stop(interval_timer);
    esp_timer_delete(interval_timer);
    vSemaphoreDelete(interval_elapsed);
    free(packet);
    if (err == ESP_OK) httpd_resp_send_chunk(req, NULL, 0);
    return err;
}

/** 网络栈初始化后调用；绑定所有接口，STA 断开重连后无需重新创建服务。 */
esp_err_t food_preview_start(void)
{
    httpd_config_t config = HTTPD_DEFAULT_CONFIG();
    config.server_port = 80;
    config.stack_size = 6144;
    config.max_open_sockets = 2;
    config.lru_purge_enable = true;
    config.send_wait_timeout = 2;
    config.recv_wait_timeout = 2;
    httpd_handle_t server = NULL;
    esp_err_t err = httpd_start(&server, &config);
    if (err != ESP_OK) return err;
    httpd_uri_t route = { .uri = "/stream", .method = HTTP_GET, .handler = stream_handler };
    err = httpd_register_uri_handler(server, &route);
    if (err != ESP_OK) httpd_stop(server);
    else ESP_LOGI("preview", "MJPEG service ready: http://<STA-IP>/stream");
    return err;
}

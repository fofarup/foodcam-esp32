/**
 * @file recognizer.h
 * @brief DeepSeek 云端识别接口。输入一张由调用方持有的 JPEG 帧，
 * 同步返回标准类别标签、ESP-IDF 错误码和 HTTP 状态码。
 */
#pragma once
#include <stddef.h>
#include "esp_err.h"
#include "esp_camera.h"
/**
 * @param fb 调用方持有的 JPEG 帧，本函数不会归还或释放它。
 * @param label 成功时写入英文标签的输出缓冲，建议至少 24 字节。
 * @param capacity label 缓冲容量，包含结尾 NUL。
 * @param http_status HTTP 状态输出指针；未收到状态时为 0。
 * @return ESP_OK 表示识别结果有效；其余为配置、资源、传输或解析错误。
 */
esp_err_t food_recognize(const camera_fb_t *fb, char *label, size_t capacity, int *http_status);

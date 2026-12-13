/**
 * @file preview_server.h
 * @brief 局域网 MJPEG 预览服务接口；仅提供画面，不接受识别命令或 API 密钥。
 */
#pragma once
#include "esp_err.h"
esp_err_t food_preview_start(void);

/**
 * @file rgb_light.h
 * @brief 板载 WS2812 彩灯接口。定义颜色、百分比亮度及开关设定，
 * 为 BLE 提供非阻塞提交和设定值读取；实际 RMT 刷新由独立任务完成。
 */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"

typedef struct {
    uint8_t red;
    uint8_t green;
    uint8_t blue;
    uint8_t brightness;  /**< 百分比，范围 0～100。 */
    bool enabled;
} food_rgb_state_t;

/** 启动时调用一次；创建 RMT 驱动并灭灯，失败由上层记录，不影响其他业务。 */
esp_err_t food_rgb_init(void);
/**
 * 非阻塞提交设定。队列只保留最新值，返回 ESP_OK 表示接受，不代表物理灯状态反馈。
 * 灯驱动未就绪、亮度越界或提交资源暂忙时返回错误。
 */
esp_err_t food_rgb_set(const food_rgb_state_t *state);
/** 非阻塞读取最后接受的设定；断开 BLE 后仍保留，重启恢复为灭灯。 */
esp_err_t food_rgb_get(food_rgb_state_t *state);

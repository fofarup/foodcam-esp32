/**
 * @file camera_board.h
 * @brief 相机初始化与帧管理接口。供入口自检及预览、识别任务使用，
 * 具体 GPIO、双缓冲配置和旧帧过滤由 camera_board.c 管理。
 */
#pragma once
#include <stdbool.h>
#include "esp_camera.h"
/** 启动时调用一次；完成 PSRAM 检查、相机初始化与曝光预热，返回初始化状态。 */
esp_err_t food_camera_init(void);
/** 非阻塞设置识别占用标志；预览在识别期间停止取图。 */
void food_camera_pause_preview(bool paused);
bool food_camera_preview_paused(void);
/**
 * 获取帧并持有相机锁，成功后必须由同一任务调用 release。
 * fresh=true 时只接受在本次取得锁后开始采集的帧，按时间戳丢弃缓存旧帧。
 * timeout_ms 分别限定锁等待及 fresh 筛选预算；底层 get 的约 4 秒等待无法被外层中断，
 * 因此这不是整个函数的严格截止时间。预览 fresh=false 使用驱动自身的取帧等待。
 */
camera_fb_t *food_camera_acquire(bool fresh, unsigned timeout_ms);
void food_camera_release(camera_fb_t *frame);

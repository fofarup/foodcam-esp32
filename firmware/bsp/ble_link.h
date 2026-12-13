/**
 * @file ble_link.h
 * @brief BLE 对外接口。定义拍照请求回调、初始化和短消息发布接口，
 * 将手机通信细节与识别流程分离；RGB 控制使用独立的读写特征，不进入识别 TX。
 */
#pragma once
#include <stdbool.h>
#include "esp_err.h"
/** BLE 任务内调用的非阻塞回调：true 表示请求已接受，false 表示忙碌或入队失败。 */
typedef bool (*food_snap_fn)(void);
/** 启动时调用一次；request 必须有效，且不能在回调里拍照或访问网络。 */
esp_err_t food_ble_init(food_snap_fn request);
/** 发布非空 ASCII 消息，调用方应限制在 20 字节内；手机未连接时仍保存供读取。 */
void food_ble_publish(const char *message);

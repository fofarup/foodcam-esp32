/**
 * @file network.h
 * @brief 网络模块接口。提供一次性网络初始化、限时等待联网及系统时间检查，
 * 调用方无需直接处理 Wi-Fi 事件与事件组。
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include "esp_err.h"
/** 启动网络与后台校时；ESP_OK 表示初始化成功，不表示已经联网。 */
esp_err_t food_network_init(void);
/** 最多等待指定毫秒数获得 IP，超时或未初始化返回 false。 */
bool food_network_wait(unsigned timeout_ms);
/** 判断系统时间是否已越过未校时阈值，供 HTTPS 调用前检查。 */
bool food_network_time_ready(void);
/** 读取当前 STA IPv4；未联网时输出空字符串，供 BLE 地址特征使用。 */
void food_network_get_ip(char *buffer, size_t capacity);

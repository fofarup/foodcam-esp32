/**
 * @file food_result.h
 * @brief 结果解析接口。声明响应校验与中英文类别映射函数，
 * 统一固件和手机协议所使用的标签含义。
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
/** 成功时向 label 写入白名单标签；容量含 NUL，失败时保持输出缓冲不变。 */
bool food_parse_response(const char *json, char *label, size_t capacity);
/** 传入非空标签字符串，返回静态只读中文名称，不需要释放。 */
const char *food_label_chinese(const char *label);

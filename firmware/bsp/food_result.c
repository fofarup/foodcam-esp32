/**
 * @file food_result.c
 * @brief 识别结果校验与名称映射。严格解析 Chat Completions 响应，
 * 接受正常结束的白名单标签及对应中文名，并提供中文显示名称；不负责网络通信。
 */
#include "food_result.h"
#include <string.h>
#include <ctype.h>
#include <stdio.h>
#include "cJSON.h"
#include "esp_log.h"
// 顺序必须与中文名称表一致；unknown 是合法拒识标签，不是传输错误。
static const char *labels[] = {"noodles", "steamed_bun", "flatbread", "rice",
                               "rice_porridge", "millet_porridge", "unknown"};
/** 返回只读中文名称；未知标签统一显示“无法确定”，调用方不得释放返回值。 */
const char *food_label_chinese(const char *label)
{
    static const char *names[] = {"面条", "馒头", "饼", "大米饭", "大米粥", "小米粥", "无法确定"};
    for (unsigned i = 0; i < sizeof(labels)/sizeof(labels[0]); i++)
        if (strcmp(label, labels[i]) == 0) return names[i];
    return names[6];
}
/** 严格验证完整 API 响应；失败不改写 label，成功时写入以 NUL 结尾的标签。 */
bool food_parse_response(const char *json, char *label, size_t capacity)
{
    bool ok = false;
    if (!json || !label || !capacity) return false;
    // 要求 JSON 后只有空白或终止符，拒绝有效 JSON 后拼接的额外内容。
    cJSON *root = cJSON_ParseWithOpts(json, NULL, true);
    if (!root) {
        ESP_LOGW("food_result", "Response is not valid JSON");
        return false;
    }
    cJSON *choice = cJSON_GetArrayItem(cJSON_GetObjectItemCaseSensitive(root, "choices"), 0);
    cJSON *finish = cJSON_GetObjectItemCaseSensitive(choice, "finish_reason");
    cJSON *message = cJSON_GetObjectItemCaseSensitive(choice, "message");
    cJSON *content = cJSON_GetObjectItemCaseSensitive(message, "content");
    // 被长度限制截断或没有正常结束的回答，不得作为正确识别输出。
    if (!cJSON_IsString(finish) || strcmp(finish->valuestring, "stop") ||
        !cJSON_IsString(content)) goto done;
    // 去掉首尾空白后，整段回复必须与一个已知类别匹配。
    const char *start = content->valuestring;
    while (isspace((unsigned char)*start)) start++;
    size_t n = strlen(start);
    while (n && isspace((unsigned char)start[n-1])) n--;
    for (unsigned i = 0; i < sizeof(labels)/sizeof(labels[0]); i++) {
        const char *canonical = labels[i];
        const char *chinese = food_label_chinese(canonical);
        char bilingual[64];
        snprintf(bilingual, sizeof(bilingual), "%s (%s)", canonical, chinese);
        const char *forms[] = {canonical, chinese, bilingual,
                               i == 3 ? "白米饭" : chinese, i == 3 ? "米饭" : chinese};
        for (unsigned j = 0; j < sizeof(forms) / sizeof(forms[0]); j++) {
            if (n == strlen(forms[j]) && memcmp(start, forms[j], n) == 0 &&
                capacity > strlen(canonical)) {
                strcpy(label, canonical);
                ok = true;
                goto done;
            }
        }
    }
done:
    if (!ok) {
        ESP_LOGW("food_result", "Invalid response: finish_reason=%.32s content=%.96s",
                 cJSON_IsString(finish) ? finish->valuestring : "(missing or not a string)",
                 cJSON_IsString(content) ? content->valuestring : "(missing or not a string)");
    }
    cJSON_Delete(root);
    return ok;
}

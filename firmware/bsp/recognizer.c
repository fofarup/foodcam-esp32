/**
 * @file recognizer.c
 * @brief DeepSeek 官方视觉 API 客户端。将 JPEG 编码为 Base64，构建 JSON 并经 HTTPS 发送，
 * 限制响应大小、检查 HTTP 状态，调用结果解析模块并统一释放请求资源。
 */
#include "recognizer.h"
#include "food_result.h"
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include "cJSON.h"
#include "esp_http_client.h"
#include "esp_crt_bundle.h"
#include "esp_heap_caps.h"
#include "mbedtls/base64.h"
#include "sdkconfig.h"

// 限制单次输入与响应大小，避免异常图像或服务响应耗尽内存。
#define MAX_JPEG (512 * 1024)
#define MAX_RESPONSE (32 * 1024)
typedef struct { char *data; size_t used; bool overflow; } response_t;
/** 按块累积 HTTP 响应；末尾保留 NUL 空间，溢出后不再写缓冲。 */
static esp_err_t http_event(esp_http_client_event_t *event)
{
    response_t *r = event->user_data;
    if (event->event_id == HTTP_EVENT_ON_DATA && event->data_len > 0) {
        if (r->used + event->data_len >= MAX_RESPONSE) {
            r->overflow = true;
            return ESP_ERR_NO_MEM;
        }
        memcpy(r->data + r->used, event->data, event->data_len);
        r->used += event->data_len;
        r->data[r->used] = 0;
    }
    return ESP_OK;
}
/**
 * 同步识别一张 JPEG，必须在工作任务中调用。
 * fb 及其数据始终由调用方持有；本函数仅清理自身创建的 JSON、编码缓存和连接。
 * HTTP 状态初始为 0；只有成功取得完整有效标签才返回 ESP_OK。
 */
esp_err_t food_recognize(const camera_fb_t *fb, char *label, size_t capacity, int *http_status)
{
    *http_status = 0;
    if (!strlen(CONFIG_FOOD_API_KEY) || !strlen(CONFIG_FOOD_MODEL)) return ESP_ERR_INVALID_STATE;
    if (strncmp(CONFIG_FOOD_API_URL, "https://", 8)) return ESP_ERR_INVALID_ARG;
    if (!fb || fb->format != PIXFORMAT_JPEG || fb->len == 0 || fb->len > MAX_JPEG)
        return ESP_ERR_INVALID_SIZE;
    esp_err_t err = ESP_ERR_NO_MEM;
    char *url = NULL, *body = NULL, *auth = NULL;
    cJSON *root = NULL;
    esp_http_client_handle_t client = NULL;
    response_t response = { .data = calloc(1, MAX_RESPONSE) };
    // Base64 每 3 字节转换为 4 字节；还需前缀和字符串终止符空间。
    size_t encoded_size = 4 * ((fb->len + 2) / 3), written = 0;
    const char *prefix = "data:image/jpeg;base64,";
    size_t prefix_len = strlen(prefix);
    // 大图片编码缓冲显式分配到 PSRAM，给协议栈保留内部堆。
    url = heap_caps_malloc(prefix_len + encoded_size + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!url || !response.data) goto done;
    memcpy(url, prefix, prefix_len);
    if (mbedtls_base64_encode((unsigned char *)url + prefix_len, encoded_size + 1,
                             &written, fb->buf, fb->len) != 0) goto done;
    url[prefix_len + written] = 0;
    root = cJSON_CreateObject();
    if (!root || !cJSON_AddStringToObject(root, "model", CONFIG_FOOD_MODEL) ||
        !cJSON_AddNumberToObject(root, "max_tokens", 256) ||
        !cJSON_AddBoolToObject(root, "stream", false)) goto done;
    // DeepSeek 默认启用思考；本任务只返回短标签，显式关闭以避免输出预算耗在推理上。
    // 使用非流式响应，保持与 food_parse_response() 的完整 JSON 解析方式一致。
    cJSON *thinking = cJSON_AddObjectToObject(root, "thinking");
    if (!thinking || !cJSON_AddStringToObject(thinking, "type", "disabled")) goto done;
    // 消息同时包含识别约束和图片，不上传到额外的图片存储服务器。
    cJSON *messages = cJSON_AddArrayToObject(root, "messages");
    cJSON *message = cJSON_CreateObject();
    if (!messages || !message) { cJSON_Delete(message); goto done; }
    cJSON_AddItemToArray(messages, message);
    if (!cJSON_AddStringToObject(message, "role", "user")) goto done;
    cJSON *content = cJSON_AddArrayToObject(message, "content");
    if (!content) goto done;
    cJSON *text = cJSON_CreateObject();
    if (!text) goto done;
    cJSON_AddItemToArray(content, text);
    if (!cJSON_AddStringToObject(text, "type", "text") ||
        !cJSON_AddStringToObject(text, "text",
        "Identify the dominant food in this image. Return exactly ONE English identifier from the list below. Parenthetical Chinese names are reference only: "
        "noodles (面条), steamed_bun (馒头), flatbread (饼), rice (大米饭), "
        "rice_porridge (大米粥), millet_porridge (小米粥), unknown. "
        "Use unknown for non-food, ambiguous images, mixed foods without a dominant "
        "class, or insufficient evidence. Do not guess. No punctuation or explanation.")) goto done;
    cJSON *image = cJSON_CreateObject();
    if (!image) goto done;
    cJSON_AddItemToArray(content, image);
    if (!cJSON_AddStringToObject(image, "type", "image_url")) goto done;
    cJSON *image_url = cJSON_AddObjectToObject(image, "image_url");
    if (!image_url || !cJSON_AddStringToObject(image_url, "url", url)) goto done;
    free(url); url = NULL;
    // JSON 序列化生成独立请求体后，即可释放树结构和其中的图片副本。
    body = cJSON_PrintUnformatted(root);
    cJSON_Delete(root); root = NULL;
    auth = malloc(strlen(CONFIG_FOOD_API_KEY) + 8);
    if (!body || !auth) goto done;
    sprintf(auth, "Bearer %s", CONFIG_FOOD_API_KEY);
    // 启用证书包校验，禁止自动重定向，避免鉴权头随跳转发往其他地址。
    esp_http_client_config_t config = {
        .url = CONFIG_FOOD_API_URL, .method = HTTP_METHOD_POST,
        .timeout_ms = 45000, .crt_bundle_attach = esp_crt_bundle_attach,
        .event_handler = http_event, .user_data = &response,
        .disable_auto_redirect = true, .buffer_size = 2048,
    };
    client = esp_http_client_init(&config);
    if (!client) goto done;
    if ((err = esp_http_client_set_header(client, "Content-Type", "application/json")) != ESP_OK ||
        (err = esp_http_client_set_header(client, "Authorization", auth)) != ESP_OK ||
        (err = esp_http_client_set_post_field(client, body, strlen(body))) != ESP_OK) goto done;
    // 本层不自动重试；即使请求结果丢失，云端也可能已经处理并计费。
    err = esp_http_client_perform(client);
    *http_status = esp_http_client_get_status_code(client);
    if (err != ESP_OK) goto done;
    if (response.overflow) { err = ESP_ERR_INVALID_SIZE; goto done; }
    if (*http_status != 200) { err = ESP_FAIL; goto done; }
    if (!food_parse_response(response.data, label, capacity)) err = ESP_ERR_INVALID_RESPONSE;
// 每条错误路径都进入这里，统一释放本函数拥有的资源。
done:
    if (client) esp_http_client_cleanup(client);
    cJSON_Delete(root);
    free(url); free(body); free(auth); free(response.data);
    return err;
}

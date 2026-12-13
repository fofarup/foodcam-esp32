/**
 * @file network.c
 * @brief 网络连接与时间同步。管理低延迟 Wi-Fi STA 连接、断线重连和联网事件位，
 * 启动 SNTP 校时，为 HTTPS 证书校验提供有效系统时间。
 */
#include "network.h"
#include <string.h>
#include <time.h>
#include <stdio.h>
#include "freertos/FreeRTOS.h"
#include "freertos/event_groups.h"
#include "esp_event.h"
#include "esp_netif.h"
#include "esp_wifi.h"
#include "esp_sntp.h"
#include "esp_log.h"
#include "sdkconfig.h"

// BIT0 仅表示已获得 IP，不代表外网、DNS 或云端服务一定可用。
static EventGroupHandle_t network_events;
static esp_netif_t *station_netif;
/** Wi-Fi/IP 事件回调：连接、失联清位并重连、获得 IP 后置位。 */
static void on_event(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    if (base == WIFI_EVENT && id == WIFI_EVENT_STA_START) {
        esp_wifi_connect();
    } else if (base == WIFI_EVENT && id == WIFI_EVENT_STA_DISCONNECTED) {
        xEventGroupClearBits(network_events, BIT0);
        esp_wifi_connect();
    } else if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) {
        xEventGroupSetBits(network_events, BIT0);
        ESP_LOGI("wifi", "Connected; synchronizing clock");
    }
}
/** 启动 Wi-Fi 和 SNTP；仅在应用启动时调用一次，连接过程异步完成。 */
esp_err_t food_network_init(void)
{
    network_events = xEventGroupCreate();
    if (!network_events) return ESP_ERR_NO_MEM;
    if (!strlen(CONFIG_FOOD_WIFI_SSID)) return ESP_ERR_INVALID_ARG;
    if (strlen(CONFIG_FOOD_WIFI_SSID) > 32 || strlen(CONFIG_FOOD_WIFI_PASSWORD) > 63)
        return ESP_ERR_INVALID_ARG;
    esp_err_t err = esp_netif_init();
    if (err != ESP_OK) return err;
    err = esp_event_loop_create_default();
    if (err != ESP_OK) return err;
    station_netif = esp_netif_create_default_wifi_sta();
    if (!station_netif) return ESP_ERR_NO_MEM;
    wifi_init_config_t init = WIFI_INIT_CONFIG_DEFAULT();
    if ((err = esp_wifi_init(&init)) != ESP_OK) return err;
    ESP_ERROR_CHECK(esp_event_handler_register(WIFI_EVENT, ESP_EVENT_ANY_ID, on_event, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP, on_event, NULL));
    wifi_config_t cfg = {0};
    // Wi-Fi 配置结构已清零；校验长度后复制，避免写出固定数组边界。
    memcpy(cfg.sta.ssid, CONFIG_FOOD_WIFI_SSID, strlen(CONFIG_FOOD_WIFI_SSID));
    memcpy(cfg.sta.password, CONFIG_FOOD_WIFI_PASSWORD, strlen(CONFIG_FOOD_WIFI_PASSWORD));
    cfg.sta.pmf_cfg.capable = true;
    cfg.sta.pmf_cfg.required = false;
    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_STA, &cfg));
    // 实时预览优先降低网络延迟；关闭 modem 省电会增加功耗，BLE 共存仍按时隙分配无线资源。
    if ((err = esp_wifi_set_ps(WIFI_PS_NONE)) != ESP_OK) return err;
    ESP_LOGI("wifi", "Modem power save disabled for low-latency preview");
    if ((err = esp_wifi_start()) != ESP_OK) return err;
    // 校时在后台进行；上层在真正发起 HTTPS 前等待时间有效。
    esp_sntp_setoperatingmode(SNTP_OPMODE_POLL);
    esp_sntp_setservername(0, "ntp.aliyun.com");
#if CONFIG_LWIP_SNTP_MAX_SERVERS > 1
    esp_sntp_setservername(1, "pool.ntp.org");
#endif
    esp_sntp_init();
    return ESP_OK;
}
/** 最多等待 timeout_ms 毫秒获得 IP；返回 true 也不保证云端可访问。 */
bool food_network_wait(unsigned timeout_ms)
{
    return network_events && (xEventGroupWaitBits(network_events, BIT0, pdFALSE,
                            pdTRUE, pdMS_TO_TICKS(timeout_ms)) & BIT0);
}
/** 以晚于 2024-01-01 的时间排除未初始化时钟，不代表精确授时校验。 */
bool food_network_time_ready(void)
{
    return time(NULL) > 1704067200;
}

/** 不在手机端猜测热点子网；直接传递 DHCP 实际分配的地址。 */
void food_network_get_ip(char *buffer, size_t capacity)
{
    if (!buffer || !capacity) return;
    buffer[0] = 0;
    if (!station_netif || !food_network_wait(0)) return;
    esp_netif_ip_info_t info;
    if (esp_netif_get_ip_info(station_netif, &info) == ESP_OK && info.ip.addr)
        snprintf(buffer, capacity, IPSTR, IP2STR(&info.ip));
}

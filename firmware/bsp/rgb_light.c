/**
 * @file rgb_light.c
 * @brief 板载单颗 WS2812 驱动。使用独立 RMT 发送 GRB 数据，不占相机 LEDC 时钟；
 * 校验 GPIO 和亮度，通过覆盖队列异步刷新彩灯，并在内存中保留最后接受的设定。
 */
#include "rgb_light.h"
#include "driver/gpio.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "led_strip.h"
#include "sdkconfig.h"

static led_strip_handle_t strip;
static QueueHandle_t commands;
static SemaphoreHandle_t setting_mutex;
static bool ready;
// 只保存设定值，不保存到 NVS；每次上电都从关闭状态开始。
static food_rgb_state_t setting = { .red = 255, .green = 255, .blue = 255,
                                    .brightness = 30, .enabled = false };

/** 排除相机、存储、USB、下载串口和启动绑带脚，避免误改配置破坏现有功能。 */
static bool usable_gpio(int gpio)
{
    if (!GPIO_IS_VALID_OUTPUT_GPIO(gpio)) return false;
    if ((gpio >= 26 && gpio <= 37) || gpio == 19 || gpio == 20 ||
        gpio == 43 || gpio == 44 || gpio == 0 || gpio == 3 || gpio == 45 || gpio == 46)
        return false;
    static const uint8_t camera_pins[] = {15, 4, 5, 11, 9, 8, 10, 12, 18, 17, 16, 6, 7, 13};
    for (unsigned i = 0; i < sizeof(camera_pins) / sizeof(camera_pins[0]); i++)
        if (gpio == camera_pins[i]) return false;
    return true;
}

/** 只由工作任务调用；原始 RGB 保留，亮度独立按百分比缩放。 */
static esp_err_t apply_setting(const food_rgb_state_t *state)
{
    if (!state->enabled || !state->brightness)
        return led_strip_clear(strip); // clear 内部发送灭灯数据，必须检查其返回值。
    uint32_t red = (uint32_t)state->red * state->brightness / 100;
    uint32_t green = (uint32_t)state->green * state->brightness / 100;
    uint32_t blue = (uint32_t)state->blue * state->brightness / 100;
    esp_err_t err = led_strip_set_pixel(strip, 0, red, green, blue);
    return err == ESP_OK ? led_strip_refresh(strip) : err;
}

/** 长度为一的覆盖队列不会积压滑块中间值；BLE 回调不等待灯珠发送。 */
static void rgb_task(void *arg)
{
    food_rgb_state_t state;
    while (xQueueReceive(commands, &state, portMAX_DELAY) == pdTRUE) {
        esp_err_t err = apply_setting(&state);
        if (err != ESP_OK)
            ESP_LOGW("rgb", "LED refresh failed: %s; setting was accepted, output is unconfirmed",
                     esp_err_to_name(err));
    }
    vTaskDelete(NULL);
}

esp_err_t food_rgb_init(void)
{
    if (ready) return ESP_ERR_INVALID_STATE;
    if (!usable_gpio(CONFIG_FOOD_RGB_GPIO)) {
        ESP_LOGE("rgb", "GPIO %d is invalid or reserved by existing hardware", CONFIG_FOOD_RGB_GPIO);
        return ESP_ERR_INVALID_ARG;
    }
    esp_err_t err = ESP_ERR_NO_MEM;
    setting_mutex = xSemaphoreCreateMutex();
    commands = xQueueCreate(1, sizeof(food_rgb_state_t));
    if (!setting_mutex || !commands) goto failed;
    led_strip_config_t led_config = {
        .strip_gpio_num = CONFIG_FOOD_RGB_GPIO,
        .max_leds = 1,
        .led_model = LED_MODEL_WS2812,
        .color_component_format = LED_STRIP_COLOR_COMPONENT_FMT_GRB,
        .flags = { .invert_out = false },
    };
    // 单颗灯的完整波形可放入硬件符号内存，不需要软件逐位翻转 GPIO。
    led_strip_rmt_config_t rmt_config = {
        .clk_src = RMT_CLK_SRC_DEFAULT, .resolution_hz = 10000000,
        .mem_block_symbols = 64, .flags = { .with_dma = false },
    };
    err = led_strip_new_rmt_device(&led_config, &rmt_config, &strip);
    if (err != ESP_OK) goto failed;
    err = led_strip_clear(strip);
    if (err != ESP_OK) goto failed;
    if (xTaskCreate(rgb_task, "rgb_light", 3072, NULL, 2, NULL) != pdPASS) {
        err = ESP_ERR_NO_MEM;
        goto failed;
    }
    ready = true;
    ESP_LOGI("rgb", "WS2812 ready: GPIO %d, 1 LED, GRB, power-on off", CONFIG_FOOD_RGB_GPIO);
    return ESP_OK;

failed:
    if (strip) {
        esp_err_t cleanup = led_strip_del(strip);
        if (cleanup != ESP_OK) ESP_LOGW("rgb", "LED cleanup failed: %s", esp_err_to_name(cleanup));
        strip = NULL;
    }
    if (commands) { vQueueDelete(commands); commands = NULL; }
    if (setting_mutex) { vSemaphoreDelete(setting_mutex); setting_mutex = NULL; }
    return err;
}

esp_err_t food_rgb_set(const food_rgb_state_t *state)
{
    if (!state || state->brightness > 100) return ESP_ERR_INVALID_ARG;
    if (!ready) return ESP_ERR_INVALID_STATE;
    // 同时序列化“接受队列”和“读取设定”，但不让 BLE 回调等待其他调用者。
    if (xSemaphoreTake(setting_mutex, 0) != pdTRUE) return ESP_ERR_TIMEOUT;
    BaseType_t accepted = xQueueOverwrite(commands, state);
    if (accepted == pdPASS) setting = *state;
    xSemaphoreGive(setting_mutex);
    return accepted == pdPASS ? ESP_OK : ESP_ERR_NO_MEM;
}

esp_err_t food_rgb_get(food_rgb_state_t *state)
{
    if (!state) return ESP_ERR_INVALID_ARG;
    if (!ready) return ESP_ERR_INVALID_STATE;
    if (xSemaphoreTake(setting_mutex, 0) != pdTRUE) return ESP_ERR_TIMEOUT;
    *state = setting;
    xSemaphoreGive(setting_mutex);
    return ESP_OK;
}

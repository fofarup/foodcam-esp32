/**
 * @file ble_link.c
 * @brief 手机 BLE 通信。使用 NimBLE 提供 Nordic UART UUID 的命令与结果特征，
 * 管理广播、连接、订阅、结果读取和通知；将 SNAP 交给应用层异步处理，
 * 通过独立的二进制 RGB 特征提交颜色、亮度及开关，避免污染识别结果消息。
 */
#include "ble_link.h"
#include <string.h>
#include <stdio.h>
#include "freertos/FreeRTOS.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "esp_log.h"
#include "network.h"
#include "rgb_light.h"

// 使用 Nordic UART UUID；NimBLE 的 128 位 UUID 字节数组采用小端顺序。
#define UUID_BYTES(n) 0x9e,0xca,0xdc,0x24,0x0e,0xe5,0xa9,0xe0,0x93,0xf3,0xa3,0xb5,n,0x00,0x40,0x6e
static const ble_uuid128_t service_uuid = BLE_UUID128_INIT(UUID_BYTES(0x01));
static const ble_uuid128_t command_uuid = BLE_UUID128_INIT(UUID_BYTES(0x02));
static const ble_uuid128_t result_uuid = BLE_UUID128_INIT(UUID_BYTES(0x03));
// 本项目扩展：只读 IPv4 字符串，不改变原有 RX/TX 协议。
static const ble_uuid128_t address_uuid = BLE_UUID128_INIT(UUID_BYTES(0x04));
static const ble_uuid128_t rgb_uuid = BLE_UUID128_INIT(UUID_BYTES(0x05));
static uint16_t result_handle;
static uint16_t connection = BLE_HS_CONN_HANDLE_NONE;
static bool subscribed;
static uint8_t address_type;
// 最新消息可主动读取；20 字节 ASCII 加终止符，兼容默认 ATT MTU。
static char latest[21] = "BOOT";
static portMUX_TYPE state_lock = portMUX_INITIALIZER_UNLOCKED;
static food_snap_fn snap_request;
static void advertise(void);

/** 保存最新短状态；若手机已订阅，则尝试通知，通知失败仍可主动读取。 */
void food_ble_publish(const char *message)
{
    char copy[21] = {0};
    snprintf(copy, sizeof(copy), "%s", message);
    // 共享状态在临界区内复制；协议栈调用放在临界区外，避免长时间占锁。
    portENTER_CRITICAL(&state_lock);
    memcpy(latest, copy, sizeof(latest));
    uint16_t conn = connection;
    bool send = subscribed;
    portEXIT_CRITICAL(&state_lock);
    ESP_LOGI("ble", "%s", copy);
    if (conn != BLE_HS_CONN_HANDLE_NONE && send) {
        // notify_custom 无论成功与否都会接管并释放 mbuf，不能再次释放。
        struct os_mbuf *buffer = ble_hs_mbuf_from_flat(copy, strlen(copy));
        if (buffer) {
            int rc = ble_gatts_notify_custom(conn, result_handle, buffer);
            if (rc) ESP_LOGW("ble", "Notify failed: %d; read result characteristic", rc);
        }
    }
}
/** GATT 回调：读取最新状态或解析 SNAP；耗时操作由应用工作任务处理。 */
static int access_cb(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    if (ctxt->op == BLE_GATT_ACCESS_OP_READ_CHR) {
        if (ble_uuid_cmp(ctxt->chr->uuid, &address_uuid.u) == 0) {
            char ip[16];
            food_network_get_ip(ip, sizeof(ip));
            return os_mbuf_append(ctxt->om, ip, strlen(ip)) ? BLE_ATT_ERR_INSUFFICIENT_RES : 0;
        }
        char copy[21];
        portENTER_CRITICAL(&state_lock);
        memcpy(copy, latest, sizeof(copy));
        portEXIT_CRITICAL(&state_lock);
        return os_mbuf_append(ctxt->om, copy, strlen(copy)) ? BLE_ATT_ERR_INSUFFICIENT_RES : 0;
    }
    if (ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        char command[16] = {0}; uint16_t length = 0;
        if (ble_hs_mbuf_to_flat(ctxt->om, command, sizeof(command)-1, &length))
            return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        // 接受调试客户端附带的 CR/LF；结果通知本身不附带换行。
        while (length && (command[length-1] == '\n' || command[length-1] == '\r')) command[--length] = 0;
        if (length == 4 && !memcmp(command, "SNAP", 4))
            return snap_request() ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
        return BLE_ATT_ERR_VALUE_NOT_ALLOWED;
    }
    return BLE_ATT_ERR_UNLIKELY;
}

/** RGB 包固定为 R、G、B、亮度百分比、开关共 5 字节；写响应只确认接受设定。 */
static int rgb_access_cb(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    if (ctxt->op == BLE_GATT_ACCESS_OP_READ_CHR) {
        food_rgb_state_t state;
        esp_err_t err = food_rgb_get(&state);
        if (err != ESP_OK)
            return err == ESP_ERR_TIMEOUT ? BLE_ATT_ERR_INSUFFICIENT_RES : BLE_ATT_ERR_UNLIKELY;
        const uint8_t packet[5] = {state.red, state.green, state.blue, state.brightness,
                                   state.enabled ? 1 : 0};
        return os_mbuf_append(ctxt->om, packet, sizeof(packet)) ? BLE_ATT_ERR_INSUFFICIENT_RES : 0;
    }
    if (ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        uint8_t packet[5];
        uint16_t length = 0;
        if (ble_hs_mbuf_to_flat(ctxt->om, packet, sizeof(packet), &length) || length != sizeof(packet))
            return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        if (packet[3] > 100 || packet[4] > 1) return BLE_ATT_ERR_VALUE_NOT_ALLOWED;
        food_rgb_state_t state = { .red = packet[0], .green = packet[1], .blue = packet[2],
                                   .brightness = packet[3], .enabled = packet[4] != 0 };
        esp_err_t err = food_rgb_set(&state);
        if (err == ESP_OK) return 0;
        if (err == ESP_ERR_TIMEOUT || err == ESP_ERR_NO_MEM) return BLE_ATT_ERR_INSUFFICIENT_RES;
        return err == ESP_ERR_INVALID_ARG ? BLE_ATT_ERR_VALUE_NOT_ALLOWED : BLE_ATT_ERR_UNLIKELY;
    }
    return BLE_ATT_ERR_UNLIKELY;
}

// RX 只接受带响应写入；TX 支持读取和通知，订阅状态由 GAP 事件维护。
static const struct ble_gatt_svc_def services[] = {
    { .type = BLE_GATT_SVC_TYPE_PRIMARY, .uuid = &service_uuid.u,
      .characteristics = (struct ble_gatt_chr_def[]) {
        { .uuid = &command_uuid.u, .access_cb = access_cb, .flags = BLE_GATT_CHR_F_WRITE },
        { .uuid = &result_uuid.u, .access_cb = access_cb,
          .val_handle = &result_handle, .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_NOTIFY },
        { .uuid = &address_uuid.u, .access_cb = access_cb, .flags = BLE_GATT_CHR_F_READ },
        { .uuid = &rgb_uuid.u, .access_cb = rgb_access_cb, .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_WRITE },
        {0} } }, {0}
};
/** 处理连接生命周期与 TX 订阅；断开或连接失败后恢复广播。 */
static int gap_event(struct ble_gap_event *event, void *arg)
{
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (!event->connect.status) {
            portENTER_CRITICAL(&state_lock);
            connection = event->connect.conn_handle; subscribed = false;
            portEXIT_CRITICAL(&state_lock);
        } else advertise();
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        portENTER_CRITICAL(&state_lock);
        connection = BLE_HS_CONN_HANDLE_NONE; subscribed = false;
        portEXIT_CRITICAL(&state_lock);
        advertise(); break;
    case BLE_GAP_EVENT_SUBSCRIBE:
        if (event->subscribe.attr_handle == result_handle) {
            portENTER_CRITICAL(&state_lock);
            subscribed = event->subscribe.cur_notify;
            portEXIT_CRITICAL(&state_lock);
        }
        break;
    case BLE_GAP_EVENT_ADV_COMPLETE: advertise(); break;
    default: break;
    }
    return 0;
}
/** 广播服务 UUID，设备名放在扫描响应中，避免超过传统广播载荷。 */
static void advertise(void)
{
    struct ble_hs_adv_fields fields = {0};
    fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    fields.uuids128 = (ble_uuid128_t *)&service_uuid;
    fields.num_uuids128 = 1; fields.uuids128_is_complete = 1;
    int rc = ble_gap_adv_set_fields(&fields);
    if (rc) { ESP_LOGE("ble", "Advertising fields: %d", rc); return; }
    struct ble_hs_adv_fields scan = {0};
    scan.name = (uint8_t *)"FoodCam-S3"; scan.name_len = strlen("FoodCam-S3"); scan.name_is_complete = 1;
    rc = ble_gap_adv_rsp_set_fields(&scan);
    if (rc) { ESP_LOGE("ble", "Scan response: %d", rc); return; }
    struct ble_gap_adv_params params = {0};
    params.conn_mode = BLE_GAP_CONN_MODE_UND; params.disc_mode = BLE_GAP_DISC_MODE_GEN;
    rc = ble_gap_adv_start(address_type, NULL, BLE_HS_FOREVER, &params, gap_event, NULL);
    if (rc) ESP_LOGE("ble", "Advertising start: %d", rc);
}
/** NimBLE 主机同步后确定本机地址，再启动首次广播。 */
static void sync_host(void)
{
    int rc = ble_hs_util_ensure_addr(0);
    if (!rc) rc = ble_hs_id_infer_auto(0, &address_type);
    if (!rc) advertise();
    else ESP_LOGE("ble", "Address setup: %d", rc);
}
/** 协议栈复位时清除旧连接及订阅状态，避免沿用失效连接。 */
static void reset_host(int reason)
{
    portENTER_CRITICAL(&state_lock);
    connection = BLE_HS_CONN_HANDLE_NONE; subscribed = false;
    portEXIT_CRITICAL(&state_lock);
    ESP_LOGW("ble", "Host reset: %d", reason);
}
/** NimBLE 事件循环任务，由 NimBLE 的 FreeRTOS 适配层启动。 */
static void host_task(void *arg)
{
    nimble_port_run();
    nimble_port_freertos_deinit();
}
/** 初始化一次 BLE 服务，保存请求回调后启动协议栈任务。 */
esp_err_t food_ble_init(food_snap_fn request)
{
    snap_request = request;
    esp_err_t err = nimble_port_init();
    if (err != ESP_OK) return err;
    ble_hs_cfg.sync_cb = sync_host;
    ble_hs_cfg.reset_cb = reset_host;
    ble_svc_gap_init(); ble_svc_gatt_init();
    int rc = ble_gatts_count_cfg(services);
    if (!rc) rc = ble_gatts_add_svcs(services);
    if (!rc) rc = ble_svc_gap_device_name_set("FoodCam-S3");
    if (rc) return ESP_FAIL;
    nimble_port_freertos_init(host_task);
    return ESP_OK;
}

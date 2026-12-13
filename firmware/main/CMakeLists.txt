# 应用组件：只编译入口 main.c，功能模块通过 bsp 组件公开接口提供。
idf_component_register(SRCS "main.c"
    INCLUDE_DIRS "."
    REQUIRES bsp nvs_flash esp_timer)

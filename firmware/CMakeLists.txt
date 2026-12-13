# 工程构建入口：注册根目录 bsp 组件，仅构建 main 及其实际依赖。
cmake_minimum_required(VERSION 3.16)

# Build the application and its declared dependencies only.
set(COMPONENTS main)
set(EXTRA_COMPONENT_DIRS "${CMAKE_CURRENT_LIST_DIR}/bsp")
include($ENV{IDF_PATH}/tools/cmake/project.cmake)
project(biao_ai_project)

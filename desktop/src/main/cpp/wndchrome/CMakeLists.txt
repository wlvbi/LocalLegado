cmake_minimum_required(VERSION 3.13)
project(legado_wndchrome C)

set(CMAKE_C_STANDARD 99)
add_definitions(-DUNICODE -D_UNICODE -DWIN32_LEAN_AND_MEAN)

add_library(legado_wndchrome SHARED wndchrome.c)

# 输出名固定 legado_wndchrome.dll (不要 lib 前缀); 输出目录由 gradle 传
# -DCMAKE_RUNTIME_OUTPUT_DIRECTORY / -DCMAKE_LIBRARY_OUTPUT_DIRECTORY
# WINDOWS_EXPORT_ALL_SYMBOLS: 本机 cmake 缓存是 Visual Studio 生成器 (装 MinGW 之前建的),
# MSVC 对没有 __declspec(dllexport) 的 SHARED 库一个符号都不导出 —— JNA Native.load 里
# GetProcAddress("lgchrome_set_message_hook") 会报 "找不到指定的程序", 组合在 AWT EDT 上
# 直接崩掉, 窗口停在最后一帧、所有按钮点不动。MinGW 默认全导出, 该属性对其无副作用。
set_target_properties(legado_wndchrome PROPERTIES
        PREFIX ""
        WINDOWS_EXPORT_ALL_SYMBOLS ON
)

# user32/gdi32: 窗口与绘制; comctl32: SetWindowSubclass (与 AWT 同机制); dwmapi: 按钮区尺寸查询;
# shell32: 任务栏 auto-hide 状态
target_link_libraries(legado_wndchrome PRIVATE user32 gdi32 comctl32 dwmapi shell32)

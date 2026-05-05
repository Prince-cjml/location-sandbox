cmake_minimum_required(VERSION 3.22.1)
project("robosandbox-native")

# Zygisk NDK module
add_library(zygisk_module SHARED
    src/main/cpp/zygisk_main.cpp
    src/main/cpp/location_hooks.cpp
    src/main/cpp/sensor_hooks.cpp
    src/main/cpp/ipc_server.cpp
    src/main/cpp/playback_engine.cpp
)

# Find Zygisk header (provided by Magisk)
find_path(ZYGISK_HEADER zygisk.hpp
    PATHS ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp/include
    /usr/local/include
    /data/local/tmp
)

if(NOT ZYGISK_HEADER)
    message(WARNING "zygisk.hpp not found — create include/zygisk.hpp manually")
    set(ZYGISK_HEADER ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp/include)
endif()

target_include_directories(zygisk_module PRIVATE
    ${ZYGISK_HEADER}
    ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp
)

target_link_libraries(zygisk_module PRIVATE
    log
    android
)

# Build settings
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

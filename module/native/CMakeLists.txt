cmake_minimum_required(VERSION 3.22.1)
project(robosandbox-module)

# Build the Zygisk native module (standalone, not part of the Android app)
add_library(robosandbox_zygisk SHARED
    src/zygisk_main.cpp
    src/location_hooks.cpp
    src/sensor_hooks.cpp
    src/ipc_server.cpp
    src/playback_engine.cpp
)

target_include_directories(robosandbox_zygisk PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
)

# Zygisk header — set this to your Magisk source checkout
set(ZYGISK_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp/include")
if(EXISTS "${ZYGISK_INCLUDE_DIR}/zygisk.hpp")
    target_include_directories(robosandbox_zygisk PRIVATE "${ZYGISK_INCLUDE_DIR}")
else()
    message(WARNING "zygisk.hpp not found at ${ZYGISK_INCLUDE_DIR}")
endif()

target_link_libraries(robosandbox_zygisk PRIVATE log android)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Install target — deploys to the Magisk module directory
install(TARGETS robosandbox_zygisk
    LIBRARY DESTINATION ${CMAKE_CURRENT_SOURCE_DIR}/../zygisk/arm64)

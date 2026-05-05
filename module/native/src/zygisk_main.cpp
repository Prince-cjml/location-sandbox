/**
 * zygisk_main.cpp — RoboSandbox Zygisk Module Entry Point
 *
 * This module is loaded into every Android app process by Zygisk.
 * It hooks LocationManager and SensorManager to inject noise-added
 * sensor data from a planned reference path.
 */

#include <android/log.h>
#include <cstring>
#include <jni.h>
#include <string>
#include <vector>

#include "ipc_server.h"
#include "location_hooks.h"
#include "playback_engine.h"
#include "sensor_hooks.h"
#include "zygisk.hpp"

#define LOG_TAG "RoboSandbox"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using namespace zygisk;

class RoboSandboxModule : public ModuleBase {
public:
    void onLoad(Api *api, JNIEnv *env) override {
        LOGI("Module loaded");
        this->api = api;
        this->env = env;

        // Start IPC server in a background thread
        ipc_server_start(&playback_engine);
    }

    void preAppSpecialize(Api *api, JNIEnv *env, jstring processName) override {
        const char *name = env->GetStringUTFChars(processName, nullptr);
        std::string process(name);
        env->ReleaseStringUTFChars(processName, name);

        // Only hook target packages (or all if none specified)
        if (!should_hook_process(process)) {
            LOGI("Skipping process: %s", process.c_str());
            return;
        }

        LOGI("Hooking process: %s", process.c_str());

        // Install Java method hooks
        LocationManagerHooks::install(env, api, &playback_engine);
        SensorManagerHooks::install(env, api, &playback_engine);
    }

    void postAppSpecialize(Api *api, JNIEnv *env, jstring processName) override {
        // Post-fork initialization if needed
    }

    void preServerSpecialize(Api *api, JNIEnv *env, jstring processName) override {}
    void postServerSpecialize(Api *api, JNIEnv *env, jstring processName) override {}

private:
    Api *api = nullptr;
    JNIEnv *env = nullptr;
    PlaybackEngine playback_engine;

    /** Check if this process should be hooked. */
    bool should_hook_process(const std::string &processName) {
        // Hook all packages by default
        // To restrict: return processName == "com.target.app"
        (void)processName;
        return true;
    }
};

REGISTER_ZYGISK_MODULE(RoboSandboxModule)

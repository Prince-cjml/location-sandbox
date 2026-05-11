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

        // Start the push thread that fires location/sensor callbacks
        // to registered listeners at ~1 Hz.
        playback_engine.startPushThread(env);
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

    /**
     * Decide whether to hook this process.
     *
     * By default, we hook all packages so location from any app is injected.
     * To target only specific apps (recommended for testing with a sports app),
     * uncomment the desired package name below.
     *
     * Common sports app package names:
     *   - Strava:        "com.strava"
     *   - Nike Run Club: "com.nike.plusgps"
     *   - Runkeeper:     "com.fitnesskeeper.runkeeper.pro"
     *   - Adidas Running: "com.runtastic.android"
     *   - Endomondo:     "com.endomondo.android"
     */
    bool should_hook_process(const std::string &processName) {
        // Hook ALL processes (default) — injected data flows to every app
        // that requests location or sensor data.
        // return true;

        // Uncomment ONE of the following to target a specific sports app:
        // return processName == "com.strava";
        // return processName == "com.nike.plusgps";
        // return processName == "com.fitnesskeeper.runkeeper.pro";

        // For now, hook all for maximum compatibility during testing:
        return true;
    }
};

REGISTER_ZYGISK_MODULE(RoboSandboxModule)

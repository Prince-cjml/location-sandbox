#pragma once

#include "playback_engine.h"
#include "zygisk.hpp"
#include <jni.h>

/**
 * Hooks into android.hardware.SensorManager to inject noisified
 * sensor data (accelerometer, gyroscope, step counter).
 */
class SensorManagerHooks {
public:
    static void install(JNIEnv *env, zygisk::Api *api, PlaybackEngine *engine);

private:
    static void *orig_registerListener;
    static void *orig_getDefaultSensor;
    static void *orig_unregisterListener;

    static jint hooK_registerListener(
        JNIEnv *env, jobject thiz, jobject listener,
        jobject sensor, jint samplingPeriodUs, jint maxBatchLatencyUs);

    static jobject hooK_getDefaultSensor(
        JNIEnv *env, jobject thiz, jint type);

    static void hooK_unregisterListener(
        JNIEnv *env, jobject thiz, jobject listener);

    static PlaybackEngine *s_engine;
};

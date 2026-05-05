/**
 * sensor_hooks.cpp — SensorManager method hooks
 *
 * Intercepts SensorManager.registerListener() to wrap the
 * SensorEventListener callback, injecting noisified sensor data
 * from the playback engine.
 */

#include "sensor_hooks.h"
#include <android/log.h>

#define LOG_TAG "RoboSandbox-Sens"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Static members
void *SensorManagerHooks::orig_registerListener = nullptr;
void *SensorManagerHooks::orig_getDefaultSensor = nullptr;
PlaybackEngine *SensorManagerHooks::s_engine = nullptr;

// Sensor types
constexpr int SENSOR_TYPE_ACCELEROMETER = 1;
constexpr int SENSOR_TYPE_GYROSCOPE = 4;
constexpr int SENSOR_TYPE_STEP_COUNTER = 19;
constexpr int SENSOR_TYPE_STEP_DETECTOR = 18;
constexpr int SENSOR_TYPE_GRAVITY = 9;
constexpr int SENSOR_TYPE_LINEAR_ACCELERATION = 10;

void SensorManagerHooks::install(JNIEnv *env, zygisk::Api *api, PlaybackEngine *engine) {
    s_engine = engine;

    // Hook registerListener
    api->hookJniNative(
        env,
        "android/hardware/SensorManager",
        "registerListener",
        "(Landroid/hardware/SensorEventListener;Landroid/hardware/Sensor;II)Z",
        (void *)hooK_registerListener,
        &orig_registerListener);

    // Hook getDefaultSensor
    api->hookJniNative(
        env,
        "android/hardware/SensorManager",
        "getDefaultSensor",
        "(I)Landroid/hardware/Sensor;",
        (void *)hooK_getDefaultSensor,
        &orig_getDefaultSensor);

    LOGI("SensorManager hooks installed");
}

jint SensorManagerHooks::hooK_registerListener(
    JNIEnv *env, jobject thiz, jobject listener,
    jobject sensor, jint samplingPeriodUs, jint maxBatchLatencyUs) {
    // Get sensor type from the sensor object
    jclass sensorClass = env->GetObjectClass(sensor);
    jmethodID getTypeId = env->GetMethodID(sensorClass, "getType", "()I");
    jint sensorType = env->CallIntMethod(sensor, getTypeId);

    LOGI("Sensor registered: type=%d, period=%d us", sensorType, samplingPeriodUs);

    // Register the listener in the playback engine for this sensor type
    s_engine->registerSensorListener(env, listener, sensorType, samplingPeriodUs);

    // Call original to maintain API contract
    auto func = reinterpret_cast<decltype(&hooK_registerListener)>(orig_registerListener);
    return func(env, thiz, listener, sensor, samplingPeriodUs, maxBatchLatencyUs);
}

jobject SensorManagerHooks::hooK_getDefaultSensor(JNIEnv *env, jobject thiz, jint type) {
    auto func = reinterpret_cast<decltype(&hooK_getDefaultSensor)>(orig_getDefaultSensor);
    jobject sensor = func(env, thiz, type);

    if (sensor == nullptr) {
        // If sensor doesn't exist, we can optionally create a mock
        LOGI("getDefaultSensor(%d) returned null", type);
    }

    return sensor;
}

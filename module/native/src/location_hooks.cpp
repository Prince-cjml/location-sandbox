/**
 * location_hooks.cpp — LocationManager method hooks
 *
 * Intercepts LocationManager calls and injects position data
 * from the playback engine (reference path + GPS noise).
 */

#include "location_hooks.h"
#include <android/log.h>

#define LOG_TAG "RoboSandbox-Loc"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Static member definitions
void *LocationManagerHooks::orig_getLastKnownLocation = nullptr;
void *LocationManagerHooks::orig_requestLocationUpdates = nullptr;
void *LocationManagerHooks::orig_removeUpdates = nullptr;
PlaybackEngine *LocationManagerHooks::s_engine = nullptr;

void LocationManagerHooks::install(JNIEnv *env, zygisk::Api *api, PlaybackEngine *engine) {
    s_engine = engine;

    // Hook getLastKnownLocation(String provider)
    api->hookJniNative(
        env,
        "android/location/LocationManager",
        "getLastKnownLocation",
        "(Ljava/lang/String;)Landroid/location/Location;",
        (void *)hooK_getLastKnownLocation,
        &orig_getLastKnownLocation);

    // Hook requestLocationUpdates(String, long, float, LocationListener)
    api->hookJniNative(
        env,
        "android/location/LocationManager",
        "requestLocationUpdates",
        "(Ljava/lang/String;JFLandroid/location/LocationListener;)V",
        (void *)hooK_requestLocationUpdates,
        &orig_requestLocationUpdates);

    // Hook removeUpdates(LocationListener)
    api->hookJniNative(
        env,
        "android/location/LocationManager",
        "removeUpdates",
        "(Landroid/location/LocationListener;)V",
        (void *)hooK_removeUpdates,
        &orig_removeUpdates);

    LOGI("LocationManager hooks installed");
}

jobject LocationManagerHooks::hooK_getLastKnownLocation(JNIEnv *env, jobject thiz, jstring provider) {
    // If playback is active, inject spoofed location
    PlaybackState state = s_engine->getState();
    if (state == PlaybackState::PLAYING) {
        auto loc = s_engine->getCurrentLocation(env);
        if (loc != nullptr) {
            LOGI("Injecting noisified location");
            return loc;
        }
    }

    // Fall through to original
    auto func = reinterpret_cast<decltype(&hooK_getLastKnownLocation)>(orig_getLastKnownLocation);
    return func(env, thiz, provider);
}

jobject LocationManagerHooks::hooK_requestLocationUpdates(
    JNIEnv *env, jobject thiz, jstring provider,
    jlong minTime, jfloat minDistance, jobject listener) {
    LOGI("requestLocationUpdates intercepted");

    // Register the listener in the playback engine so we can push updates
    s_engine->registerLocationListener(env, listener);

    // Call original to maintain API contract
    auto func = reinterpret_cast<decltype(&hooK_requestLocationUpdates)>(orig_requestLocationUpdates);
    return func(env, thiz, provider, minTime, minDistance, listener);
}

jobject LocationManagerHooks::hooK_removeUpdates(JNIEnv *env, jobject thiz, jobject listener) {
    s_engine->unregisterLocationListener(env, listener);
    auto func = reinterpret_cast<decltype(&hooK_removeUpdates)>(orig_removeUpdates);
    return func(env, thiz, listener);
}

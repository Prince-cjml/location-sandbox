#pragma once

#include "playback_engine.h"
#include "zygisk.hpp"
#include <jni.h>

/**
 * Hooks into android.location.LocationManager to inject noisified
 * position data from the reference path.
 */
class LocationManagerHooks {
public:
    /**
     * Install hooks on LocationManager methods.
     * Hooks: getLastKnownLocation, requestLocationUpdates, removeUpdates.
     * Also hooks Location.isFromMockProvider to return false.
     */
    static void install(JNIEnv *env, zygisk::Api *api, PlaybackEngine *engine);

private:
    // Original method pointers
    static void *orig_getLastKnownLocation;
    static void *orig_requestLocationUpdates;
    static void *orig_removeUpdates;
    static void *orig_isFromMockProvider;

    // Hooked method implementations
    static jobject hooK_getLastKnownLocation(
        JNIEnv *env, jobject thiz, jstring provider);

    static jobject hooK_requestLocationUpdates(
        JNIEnv *env, jobject thiz, jstring provider,
        jlong minTime, jfloat minDistance, jobject listener);

    static jobject hooK_removeUpdates(
        JNIEnv *env, jobject thiz, jobject listener);

    /** Override isFromMockProvider() to always return false. */
    static jboolean hooK_isFromMockProvider(JNIEnv *env, jobject thiz);

    static PlaybackEngine *s_engine;
};

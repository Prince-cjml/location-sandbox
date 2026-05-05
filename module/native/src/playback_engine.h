#pragma once

#include <atomic>
#include <cstdint>
#include <jni.h>
#include <mutex>
#include <string>
#include <vector>

enum class PlaybackState {
    IDLE,
    PLAYING,
    PAUSED
};

/**
 * Playback engine: maintains the playback state machine, the current
 * position along the reference path, and provides noisified sensor data
 * to the Zygisk hooks.
 */
class PlaybackEngine {
public:
    PlaybackEngine();
    ~PlaybackEngine();

    // ── State machine ──
    void loadPath(const std::string &pathJson);
    void start();
    void pause();
    void resume();
    void stop();
    PlaybackState getState() const;
    void setSpeedMultiplier(float speed);

    // ── Location data ──
    /** Returns a noisified Location object for the current playback time. */
    jobject getCurrentLocation(JNIEnv *env);

    // ── Sensor data ──
    /** Returns noisified sensor values for the given sensor type. */
    jfloatArray getCurrentSensorValues(JNIEnv *env, int sensorType);

    // ── Listener management (for push-based updates) ──
    void registerLocationListener(JNIEnv *env, jobject listener);
    void unregisterLocationListener(JNIEnv *env, jobject listener);
    void registerSensorListener(JNIEnv *env, jobject listener, int sensorType, int samplingPeriodUs);

    // ── Frame data from control app ──
    void onFrameReceived(const char *frameData);

private:
    // Time helpers
    static int64_t currentTimeMs();
    static int64_t getSystemTimeMs();
    static int64_t getElapsedRealtimeNs();
    struct LocationListenerEntry {
        jweak listener;
    };

    struct SensorListenerEntry {
        jweak listener;
        int sensorType;
        int samplingPeriodUs;
    };

    std::atomic<PlaybackState> state_;
    std::atomic<float> speedMultiplier_;
    std::atomic<int64_t> playbackStartTimeMs_;
    std::atomic<int64_t> pausedTimeMs_;

    // Path data (JSON parsed into frames)
    std::vector<std::string> frameQueue_;
    mutable std::mutex frameMutex_;

    // Registered listeners
    std::vector<LocationListenerEntry> locationListeners_;
    std::vector<SensorListenerEntry> sensorListeners_;
    mutable std::mutex listenerMutex_;

    // JVM reference for callbacks
    JavaVM *jvm_;
    bool hasJvm_;

    void ensureJvm(JNIEnv *env);
    void pushLocationToListeners(JNIEnv *env, jobject location);
    void pushSensorToListeners(JNIEnv *env, int sensorType, jfloatArray values);
};

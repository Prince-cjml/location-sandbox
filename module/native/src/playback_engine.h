#pragma once

#include <atomic>
#include <cstdint>
#include <jni.h>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

enum class PlaybackState {
    IDLE,
    PLAYING,
    PAUSED
};

/**
 * A single waypoint parsed from the reference_path.json route file.
 */
struct PathWaypoint {
    double lat;
    double lng;
    double alt;
    double timeOffsetSec;
    double speedMps;
    double headingDeg;
    int stepCount;
};

/**
 * A sensor frame pushed in real-time from the control app via IPC.
 */
struct SensorFrame {
    double latitude;
    double longitude;
    double altitude;
    float accel[3];
    float gyro[3];
    int stepCount;
    bool stepDetected;
};

/**
 * Playback engine: parses a reference_path.json, interpolates position
 * in real-time, and pushes noisified location/sensor data to registered
 * listeners (target app's LocationManager/SensorManager callbacks).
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
    /** Returns an interpolated Location object for the current playback time. */
    jobject getCurrentLocation(JNIEnv *env);

    // ── Sensor data ──
    /** Returns the latest sensor values for the given type. */
    jfloatArray getCurrentSensorValues(JNIEnv *env, int sensorType);

    // ── Listener management ──
    void registerLocationListener(JNIEnv *env, jobject listener);
    void unregisterLocationListener(JNIEnv *env, jobject listener);
    void registerSensorListener(JNIEnv *env, jobject listener, int sensorType, int samplingPeriodUs);

    // ── Frame data from control app ──
    void onFrameReceived(const char *frameData);

    // ── Push thread (fires location/sensor callbacks ~1 Hz) ──
    void startPushThread(JNIEnv *env);
    void stopPushThread();

private:
    // ── Internals ──
    void ensureJvm(JNIEnv *env);
    void parsePathJson(const std::string &json);
    void interpolateWaypoint(double elapsedSec, PathWaypoint &out) const;
    void pushLocationToListeners(JNIEnv *env, jobject location);
    void pushSensorToListeners(JNIEnv *env, int sensorType, jfloatArray values);
    void pushThreadLoop();

    // ── Time helpers ──
    static int64_t monotonicMs();
    static int64_t systemTimeMs();
    static int64_t elapsedRealtimeNs();
    static double lerpAngleDeg(double a, double b, double t);

    // ── Listener entries ──
    struct LocationListenerEntry {
        jweak listener;
    };
    struct SensorListenerEntry {
        jweak listener;
        int sensorType;
        int samplingPeriodUs;
    };

    // ── State ──
    std::atomic<PlaybackState> state_;
    std::atomic<float> speedMultiplier_;
    std::atomic<int64_t> playbackStartTimeMs_;
    std::atomic<int64_t> pausedTimeMs_;
    int64_t pauseDurationMs_{0};

    // ── Path data ──
    std::vector<PathWaypoint> waypoints_;
    double totalDurationSec_{0};
    double totalDistanceM_{0};
    mutable std::mutex pathMutex_;

    // ── Latest sensor frame (from IPC) ──
    SensorFrame latestFrame_;
    std::atomic<bool> hasFrame_{false};
    mutable std::mutex frameMutex_;

    // ── Registered listeners ──
    std::vector<LocationListenerEntry> locationListeners_;
    std::vector<SensorListenerEntry> sensorListeners_;
    mutable std::mutex listenerMutex_;

    // ── JVM / push thread ──
    JavaVM *jvm_{nullptr};
    bool hasJvm_{false};
    std::thread pushThread_;
    std::atomic<bool> pushThreadRunning_{false};
};

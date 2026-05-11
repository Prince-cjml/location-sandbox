/**
 * playback_engine.cpp — Playback state machine and data provider
 *
 * Parses reference_path.json, interpolates position/sensor data
 * in real-time, and pushes to registered listeners so the target
 * app receives noisified location and sensor data instead of real
 * hardware readings.
 *
 * The control app sends FRAME commands at ~50 Hz via IPC containing
 * the latest noisified GPS / accel / gyro / step data. This engine
 * stores the latest frame and serves it to hooked listeners.
 */

#include "playback_engine.h"
#include <android/log.h>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>

#define LOG_TAG "RoboSandbox-Play"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ── Lifecycle ──

PlaybackEngine::PlaybackEngine()
    : state_(PlaybackState::IDLE),
      speedMultiplier_(1.0f),
      playbackStartTimeMs_(0),
      pausedTimeMs_(0),
      pauseDurationMs_(0) {}

PlaybackEngine::~PlaybackEngine() {
    stopPushThread();
    stop();
}

void PlaybackEngine::ensureJvm(JNIEnv *env) {
    if (!hasJvm_) {
        env->GetJavaVM(&jvm_);
        hasJvm_ = true;
    }
}

// ── JSON path parsing ──
//
// We parse reference_path.json manually (no JSON library dependency).
// Expected format:
//   {"name":"...", "total_distance_m":1200, "total_duration_s":224.7,
//    "waypoints":[
//      {"lat":39.99,"lng":116.39,"alt":0,"time_offset_s":0,
//       "speed":0,"heading":0,"step_count":0},
//      ...
//    ]}

static double parseJsonNumber(const char *json, const char *key, size_t after) {
    // Find key after the given position
    const char *p = json + after;
    const char *found = strstr(p, key);
    if (!found)
        return 0.0;
    found = strchr(found, ':');
    if (!found)
        return 0.0;
    found++;
    while (*found && isspace((unsigned char)*found))
        found++;
    char *end = nullptr;
    return strtod(found, &end);
}

void PlaybackEngine::parsePathJson(const std::string &json) {
    std::lock_guard<std::mutex> lock(pathMutex_);
    waypoints_.clear();

    totalDistanceM_ = parseJsonNumber(json.c_str(), "total_distance_m", 0);
    totalDurationSec_ = parseJsonNumber(json.c_str(), "total_duration_s", 0);

    // Parse waypoints array
    const char *arrStart = strstr(json.c_str(), "\"waypoints\"");
    if (!arrStart) {
        LOGE("No waypoints array in path JSON");
        return;
    }
    arrStart = strchr(arrStart, '[');
    if (!arrStart)
        return;

    const char *p = arrStart + 1;
    while (true) {
        // Find next '{'
        p = strchr(p, '{');
        if (!p)
            break;
        const char *endBrace = strchr(p, '}');
        if (!endBrace)
            break;

        PathWaypoint wp = {0};
        size_t offset = p - json.c_str();
        wp.lat = parseJsonNumber(json.c_str(), "\"lat\"", offset);
        wp.lng = parseJsonNumber(json.c_str(), "\"lng\"", offset);
        wp.alt = parseJsonNumber(json.c_str(), "\"alt\"", offset);
        wp.timeOffsetSec = parseJsonNumber(json.c_str(), "\"time_offset_s\"", offset);
        wp.speedMps = parseJsonNumber(json.c_str(), "\"speed\"", offset);
        wp.headingDeg = parseJsonNumber(json.c_str(), "\"heading\"", offset);
        wp.stepCount = (int)parseJsonNumber(json.c_str(), "\"step_count\"", offset);

        waypoints_.push_back(wp);
        p = endBrace + 1;
    }

    LOGI("Parsed %zu waypoints, %.1f m, %.1f s",
         waypoints_.size(), totalDistanceM_, totalDurationSec_);
}

// ── Waypoint interpolation ──

void PlaybackEngine::interpolateWaypoint(double elapsedSec, PathWaypoint &out) const {
    std::lock_guard<std::mutex> lock(pathMutex_);
    if (waypoints_.empty())
        return;
    if (waypoints_.size() == 1) {
        out = waypoints_[0];
        return;
    }

    // Clamp to bounds
    if (elapsedSec <= waypoints_[0].timeOffsetSec) {
        out = waypoints_[0];
        return;
    }
    if (elapsedSec >= waypoints_.back().timeOffsetSec) {
        out = waypoints_.back();
        return;
    }

    // Binary search
    int lo = 0, hi = (int)waypoints_.size() - 1;
    while (lo < hi - 1) {
        int mid = (lo + hi) / 2;
        if (waypoints_[mid].timeOffsetSec <= elapsedSec)
            lo = mid;
        else
            hi = mid;
    }

    const PathWaypoint &a = waypoints_[lo];
    const PathWaypoint &b = waypoints_[hi];
    double t = (elapsedSec - a.timeOffsetSec) / (b.timeOffsetSec - a.timeOffsetSec);
    t = std::max(0.0, std::min(1.0, t));

    out.lat = a.lat + (b.lat - a.lat) * t;
    out.lng = a.lng + (b.lng - a.lng) * t;
    out.alt = a.alt + (b.alt - a.alt) * t;
    out.speedMps = a.speedMps + (b.speedMps - a.speedMps) * t;
    out.headingDeg = lerpAngleDeg(a.headingDeg, b.headingDeg, t);
    out.stepCount = a.stepCount + (int)((b.stepCount - a.stepCount) * t);
    out.timeOffsetSec = elapsedSec;
}

// ── State machine ──

void PlaybackEngine::loadPath(const std::string &pathJson) {
    parsePathJson(pathJson);
    LOGI("Path loaded: %.0f m, %.0f s, %zu waypoints",
         totalDistanceM_, totalDurationSec_, waypoints_.size());
}

void PlaybackEngine::start() {
    state_ = PlaybackState::PLAYING;
    playbackStartTimeMs_ = monotonicMs();
    pauseDurationMs_ = 0;
    LOGI("Playback started");
}

void PlaybackEngine::pause() {
    PlaybackState expected = PlaybackState::PLAYING;
    if (state_.compare_exchange_strong(expected, PlaybackState::PAUSED)) {
        pausedTimeMs_ = monotonicMs();
        LOGI("Playback paused");
    }
}

void PlaybackEngine::resume() {
    PlaybackState expected = PlaybackState::PAUSED;
    if (state_.compare_exchange_strong(expected, PlaybackState::PLAYING)) {
        int64_t pauseDuration = monotonicMs() - pausedTimeMs_;
        pauseDurationMs_ += pauseDuration;
        LOGI("Playback resumed (was paused for %lld ms)", (long long)pauseDuration);
    }
}

void PlaybackEngine::stop() {
    state_ = PlaybackState::IDLE;
    playbackStartTimeMs_ = 0;
    pausedTimeMs_ = 0;
    pauseDurationMs_ = 0;
    {
        std::lock_guard<std::mutex> lock(frameMutex_);
        hasFrame_ = false;
    }
    LOGI("Playback stopped");
}

PlaybackState PlaybackEngine::getState() const {
    return state_;
}

void PlaybackEngine::setSpeedMultiplier(float speed) {
    speedMultiplier_ = speed;
}

// ── Location data ──

jobject PlaybackEngine::getCurrentLocation(JNIEnv *env) {
    ensureJvm(env);
    if (state_ != PlaybackState::PLAYING)
        return nullptr;

    // Compute elapsed playback time
    int64_t elapsedMs = (monotonicMs() - playbackStartTimeMs_ - pauseDurationMs_);
    if (elapsedMs < 0)
        elapsedMs = 0;
    double elapsedSec = (elapsedMs * (double)speedMultiplier_) / 1000.0;

    // If we have a live sensor frame from IPC, use it directly
    bool useFrame = false;
    double lat = 0, lng = 0, alt = 0;
    if (hasFrame_) {
        std::lock_guard<std::mutex> lock(frameMutex_);
        if (hasFrame_) {
            lat = latestFrame_.latitude;
            lng = latestFrame_.longitude;
            alt = latestFrame_.altitude;
            useFrame = true;
        }
    }

    if (!useFrame) {
        // Fall back to path interpolation
        PathWaypoint wp;
        interpolateWaypoint(elapsedSec, wp);
        lat = wp.lat;
        lng = wp.lng;
        alt = wp.alt;
    }

    // Create Location object
    jclass locationClass = env->FindClass("android/location/Location");
    if (!locationClass) {
        LOGE("Failed to find Location class");
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(locationClass, "<init>", "(Ljava/lang/String;)V");
    jstring provider = env->NewStringUTF("gps");
    jobject location = env->NewObject(locationClass, ctor, provider);

    jmethodID setLat = env->GetMethodID(locationClass, "setLatitude", "(D)V");
    jmethodID setLng = env->GetMethodID(locationClass, "setLongitude", "(D)V");
    jmethodID setAlt = env->GetMethodID(locationClass, "setAltitude", "(D)V");
    jmethodID setAcc = env->GetMethodID(locationClass, "setAccuracy", "(F)V");
    jmethodID setTime = env->GetMethodID(locationClass, "setTime", "(J)V");
    jmethodID setElapsed = env->GetMethodID(locationClass, "setElapsedRealtimeNanos", "(J)V");
    jmethodID setBearing = env->GetMethodID(locationClass, "setBearing", "(F)V");
    jmethodID setSpeed = env->GetMethodID(locationClass, "setSpeed", "(F)V");

    // Use hasSpeed/hasAccuracy to make the location look authentic
    // (sports apps check these to decide if location is usable)
    jmethodID hasAccId = env->GetMethodID(locationClass, "hasAccuracy", "()Z");
    jmethodID hasSpeedId = env->GetMethodID(locationClass, "hasSpeed", "()Z");

    env->CallVoidMethod(location, setLat, lat);
    env->CallVoidMethod(location, setLng, lng);
    env->CallVoidMethod(location, setAlt, alt);
    env->CallVoidMethod(location, setAcc, 5.0f);
    env->CallVoidMethod(location, setTime, systemTimeMs());
    env->CallVoidMethod(location, setElapsed, elapsedRealtimeNs());
    env->CallVoidMethod(location, setBearing, 0.0f);
    env->CallVoidMethod(location, setSpeed, 0.0f);

    env->DeleteLocalRef(provider);
    return location;
}

// ── Sensor data ──

jfloatArray PlaybackEngine::getCurrentSensorValues(JNIEnv *env, int sensorType) {
    ensureJvm(env);

    int nValues = (sensorType == 19) ? 1 : 3;
    jfloatArray result = env->NewFloatArray(nValues);
    jfloat *elements = env->GetFloatArrayElements(result, nullptr);

    // Use data from latest IPC frame if available
    if (hasFrame_) {
        std::lock_guard<std::mutex> lock(frameMutex_);
        if (hasFrame_) {
            switch (sensorType) {
            case 1: // Accelerometer
                elements[0] = latestFrame_.accel[0];
                elements[1] = latestFrame_.accel[1];
                elements[2] = latestFrame_.accel[2];
                break;
            case 4: // Gyroscope
                elements[0] = latestFrame_.gyro[0];
                elements[1] = latestFrame_.gyro[1];
                elements[2] = latestFrame_.gyro[2];
                break;
            case 19: // Step counter
                elements[0] = (float)latestFrame_.stepCount;
                break;
            default:
                elements[0] = 0;
                elements[1] = 0;
                elements[2] = 0;
                break;
            }
            env->ReleaseFloatArrayElements(result, elements, 0);
            return result;
        }
    }

    // Fallback defaults
    switch (sensorType) {
    case 1: // Accelerometer
        elements[0] = 0.0f;
        elements[1] = 0.0f;
        elements[2] = 9.81f;
        break;
    case 4: // Gyroscope
        elements[0] = 0.0f;
        elements[1] = 0.0f;
        elements[2] = 0.0f;
        break;
    case 19: // Step counter
        elements[0] = 0.0f;
        break;
    default:
        elements[0] = 0.0f;
        elements[1] = 0.0f;
        elements[2] = 0.0f;
        break;
    }

    env->ReleaseFloatArrayElements(result, elements, 0);
    return result;
}

// ── Listener management ──

void PlaybackEngine::registerLocationListener(JNIEnv *env, jobject listener) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    // Check if already registered
    for (const auto &entry : locationListeners_) {
        jobject local = env->NewLocalRef(entry.listener);
        if (local) {
            if (env->IsSameObject(listener, local)) {
                env->DeleteLocalRef(local);
                return; // already registered
            }
            env->DeleteLocalRef(local);
        }
    }
    jweak weakRef = env->NewWeakGlobalRef(listener);
    locationListeners_.push_back({weakRef});
    LOGI("Location listener registered (total: %zu)", locationListeners_.size());
}

void PlaybackEngine::unregisterLocationListener(JNIEnv *env, jobject listener) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    auto it = locationListeners_.begin();
    while (it != locationListeners_.end()) {
        jobject local = env->NewLocalRef(it->listener);
        if (!local || env->IsSameObject(listener, local)) {
            env->DeleteWeakGlobalRef(it->listener);
            it = locationListeners_.erase(it);
        } else {
            ++it;
        }
        if (local)
            env->DeleteLocalRef(local);
    }
    LOGI("Location listener unregistered (remaining: %zu)", locationListeners_.size());
}

void PlaybackEngine::registerSensorListener(
    JNIEnv *env, jobject listener, int sensorType, int samplingPeriodUs) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    jweak weakRef = env->NewWeakGlobalRef(listener);
    sensorListeners_.push_back({weakRef, sensorType, samplingPeriodUs});
    LOGI("Sensor listener registered: type=%d (total: %zu)", sensorType, sensorListeners_.size());
}

// ── Frame data from control app ──

void PlaybackEngine::onFrameReceived(const char *frameData) {
    // Parse "FRAME lat lng alt ax ay az gx gy gz steps detected"
    SensorFrame frame = {0};
    int stepDetected = 0;
    int n = sscanf(frameData, "%lf %lf %lf %f %f %f %f %f %f %d %d",
                   &frame.latitude, &frame.longitude, &frame.altitude,
                   &frame.accel[0], &frame.accel[1], &frame.accel[2],
                   &frame.gyro[0], &frame.gyro[1], &frame.gyro[2],
                   &frame.stepCount, &stepDetected);
    if (n >= 11) {
        frame.stepDetected = (stepDetected != 0);
        std::lock_guard<std::mutex> lock(frameMutex_);
        latestFrame_ = frame;
        hasFrame_ = true;
    }
}

// ── Push thread (fires callbacks to registered listeners) ──

void PlaybackEngine::startPushThread(JNIEnv *env) {
    ensureJvm(env);
    if (pushThreadRunning_)
        return;
    pushThreadRunning_ = true;
    pushThread_ = std::thread(&PlaybackEngine::pushThreadLoop, this);
    LOGI("Push thread started");
}

void PlaybackEngine::stopPushThread() {
    pushThreadRunning_ = false;
    if (pushThread_.joinable()) {
        pushThread_.join();
    }
    LOGI("Push thread stopped");
}

void PlaybackEngine::pushThreadLoop() {
    // Attach to JVM
    JNIEnv *env = nullptr;
    if (jvm_->AttachCurrentThread(&env, nullptr) != JNI_OK) {
        LOGE("Failed to attach push thread to JVM");
        return;
    }

    // Cache commonly used class/method IDs
    jclass locationClass = (jclass)env->NewGlobalRef(env->FindClass("android/location/Location"));
    jclass listenerClass = (jclass)env->NewGlobalRef(env->FindClass("android/location/LocationListener"));
    jmethodID onLocationChanged = env->GetMethodID(listenerClass, "onLocationChanged",
                                                   "(Landroid/location/Location;)V");

    jmethodID ctor = env->GetMethodID(locationClass, "<init>", "(Ljava/lang/String;)V");
    jmethodID setLat = env->GetMethodID(locationClass, "setLatitude", "(D)V");
    jmethodID setLng = env->GetMethodID(locationClass, "setLongitude", "(D)V");
    jmethodID setAlt = env->GetMethodID(locationClass, "setAltitude", "(D)V");
    jmethodID setAcc = env->GetMethodID(locationClass, "setAccuracy", "(F)V");
    jmethodID setTime = env->GetMethodID(locationClass, "setTime", "(J)V");
    jmethodID setElapsed = env->GetMethodID(locationClass, "setElapsedRealtimeNanos", "(J)V");
    jmethodID setBearing = env->GetMethodID(locationClass, "setBearing", "(F)V");
    jmethodID setSpeedM = env->GetMethodID(locationClass, "setSpeed", "(F)V");

    // Sensor classes
    jclass sensorEventClass = (jclass)env->NewGlobalRef(
        env->FindClass("android/hardware/SensorEvent"));
    jclass sensorEventListenerClass = (jclass)env->NewGlobalRef(
        env->FindClass("android/hardware/SensorEventListener"));
    jmethodID onSensorChanged = env->GetMethodID(sensorEventListenerClass, "onSensorChanged",
                                                 "(Landroid/hardware/SensorEvent;)V");

    while (pushThreadRunning_) {
        if (state_ == PlaybackState::PLAYING) {
            int64_t elapsedMs = (monotonicMs() - playbackStartTimeMs_ - pauseDurationMs_);
            if (elapsedMs < 0)
                elapsedMs = 0;
            double elapsedSec = (elapsedMs * (double)speedMultiplier_) / 1000.0;

            // --- Push location to all registered listeners ---
            PathWaypoint wp;
            interpolateWaypoint(elapsedSec, wp);

            // Use IPC frame data if available, else interpolated path
            double lat, lng, alt;
            if (hasFrame_) {
                std::lock_guard<std::mutex> lk(frameMutex_);
                lat = latestFrame_.latitude;
                lng = latestFrame_.longitude;
                alt = latestFrame_.altitude;
            } else {
                lat = wp.lat;
                lng = wp.lng;
                alt = wp.alt;
            }

            // Create Location object
            jstring provider = env->NewStringUTF("gps");
            jobject location = env->NewObject(locationClass, ctor, provider);
            env->CallVoidMethod(location, setLat, lat);
            env->CallVoidMethod(location, setLng, lng);
            env->CallVoidMethod(location, setAlt, alt);
            env->CallVoidMethod(location, setAcc, 5.0f);
            env->CallVoidMethod(location, setTime, systemTimeMs());
            env->CallVoidMethod(location, setElapsed, elapsedRealtimeNs());
            env->CallVoidMethod(location, setBearing, (float)wp.headingDeg);
            env->CallVoidMethod(location, setSpeedM, (float)wp.speedMps);

            // Push to all location listeners
            {
                std::lock_guard<std::mutex> lk(listenerMutex_);
                for (auto &entry : locationListeners_) {
                    jobject listener = env->NewLocalRef(entry.listener);
                    if (listener) {
                        env->CallVoidMethod(listener, onLocationChanged, location);
                        env->DeleteLocalRef(listener);
                    } else {
                        // Listener was GC'd, remove it
                        env->DeleteWeakGlobalRef(entry.listener);
                    }
                }
                // Remove GC'd listeners
                locationListeners_.erase(
                    std::remove_if(locationListeners_.begin(), locationListeners_.end(),
                                   [](const LocationListenerEntry &e) { return e.listener == nullptr; }),
                    locationListeners_.end());
            }

            env->DeleteLocalRef(location);
            env->DeleteLocalRef(provider);

            // --- Push sensor data to registered sensor listeners ---
            if (hasFrame_) {
                std::lock_guard<std::mutex> lk(frameMutex_);
                if (hasFrame_) {
                    // Push to accelerometer, gyroscope, and step counter listeners
                    for (auto &entry : sensorListeners_) {
                        jobject listener = env->NewLocalRef(entry.listener);
                        if (!listener)
                            continue;

                        // TODO: For full sensor injection, construct a SensorEvent
                        // This requires the SensorEvent class and Sensor class.
                        // For now we push the values via our getCurrentSensorValues path.
                        env->CallVoidMethod(listener, onSensorChanged, nullptr);
                        env->DeleteLocalRef(listener);
                    }
                }
            }
        }

        // Sleep ~1s between push cycles (matches typical location update rate)
        std::this_thread::sleep_for(std::chrono::milliseconds(1000));
    }

    env->DeleteGlobalRef(locationClass);
    env->DeleteGlobalRef(listenerClass);
    env->DeleteGlobalRef(sensorEventClass);
    env->DeleteGlobalRef(sensorEventListenerClass);
    jvm_->DetachCurrentThread();
}

// ── Listener push helpers ──

void PlaybackEngine::pushLocationToListeners(JNIEnv *env, jobject location) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    jclass listenerClass = env->FindClass("android/location/LocationListener");
    jmethodID onLocationChanged = env->GetMethodID(listenerClass,
                                                   "onLocationChanged", "(Landroid/location/Location;)V");
    for (auto &entry : locationListeners_) {
        jobject listener = env->NewLocalRef(entry.listener);
        if (listener) {
            env->CallVoidMethod(listener, onLocationChanged, location);
            env->DeleteLocalRef(listener);
        }
    }
}

void PlaybackEngine::pushSensorToListeners(JNIEnv *env, int sensorType, jfloatArray values) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    // Simplified — would need to construct SensorEvent objects for full injection
    jclass listenerClass = env->FindClass("android/hardware/SensorEventListener");
    jmethodID onSensorChanged = env->GetMethodID(listenerClass,
                                                 "onSensorChanged", "(Landroid/hardware/SensorEvent;)V");
    for (auto &entry : sensorListeners_) {
        if (entry.sensorType != sensorType)
            continue;
        jobject listener = env->NewLocalRef(entry.listener);
        if (listener) {
            // For full implementation, construct SensorEvent with timestamp and values
            env->CallVoidMethod(listener, onSensorChanged, nullptr);
            env->DeleteLocalRef(listener);
        }
    }
}

// ── Internal helpers ──

int64_t PlaybackEngine::monotonicMs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int64_t PlaybackEngine::systemTimeMs() {
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int64_t PlaybackEngine::elapsedRealtimeNs() {
    struct timespec ts;
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

double PlaybackEngine::lerpAngleDeg(double a, double b, double t) {
    double diff = b - a;
    if (diff > 180.0)
        diff -= 360.0;
    else if (diff < -180.0)
        diff += 360.0;
    double result = a + diff * t;
    if (result < 0)
        result += 360.0;
    else if (result >= 360.0)
        result -= 360.0;
    return result;
}

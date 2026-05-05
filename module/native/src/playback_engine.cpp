/**
 * playback_engine.cpp — Playback state machine and data provider
 */

#include "playback_engine.h"
#include <android/log.h>
#include <cstring>
#include <ctime>

#define LOG_TAG "RoboSandbox-Play"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

PlaybackEngine::PlaybackEngine()
    : state_(PlaybackState::IDLE), speedMultiplier_(1.0f), playbackStartTimeMs_(0), pausedTimeMs_(0), hasJvm_(false) {
    jvm_ = nullptr;
}

PlaybackEngine::~PlaybackEngine() {
    stop();
}

void PlaybackEngine::ensureJvm(JNIEnv *env) {
    if (!hasJvm_) {
        env->GetJavaVM(&jvm_);
        hasJvm_ = true;
    }
}

// ── State machine ──

void PlaybackEngine::loadPath(const std::string &pathJson) {
    std::lock_guard<std::mutex> lock(frameMutex_);
    frameQueue_.clear();
    // Parse the path JSON and pre-compute noisy frames
    // For simplicity, store the JSON and parse on-the-fly
    frameQueue_.push_back(pathJson);
    LOGI("Path loaded (%zu bytes)", pathJson.size());
}

void PlaybackEngine::start() {
    state_ = PlaybackState::PLAYING;
    playbackStartTimeMs_ = currentTimeMs();
    LOGI("Playback started");
}

void PlaybackEngine::pause() {
    if (state_ == PlaybackState::PLAYING) {
        pausedTimeMs_ = currentTimeMs();
        state_ = PlaybackState::PAUSED;
        LOGI("Playback paused");
    }
}

void PlaybackEngine::resume() {
    if (state_ == PlaybackState::PAUSED) {
        // Adjust start time to account for pause duration
        int64_t pauseDuration = currentTimeMs() - pausedTimeMs_;
        playbackStartTimeMs_ += pauseDuration;
        state_ = PlaybackState::PLAYING;
        LOGI("Playback resumed");
    }
}

void PlaybackEngine::stop() {
    state_ = PlaybackState::IDLE;
    playbackStartTimeMs_ = 0;
    pausedTimeMs_ = 0;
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

    // Get current playback time (simplified — real impl would interpolate waypoints)
    if (state_ != PlaybackState::PLAYING)
        return nullptr;

    int64_t elapsed = (currentTimeMs() - playbackStartTimeMs_) * speedMultiplier_;

    // Create Location object
    jclass locationClass = env->FindClass("android/location/Location");
    jmethodID ctor = env->GetMethodID(locationClass, "<init>", "(Ljava/lang/String;)V");
    jstring provider = env->NewStringUTF("gps");
    jobject location = env->NewObject(locationClass, ctor, provider);

    // Set fields with noisified data
    // (In production, read from frame queue / interpolated path)
    jmethodID setLat = env->GetMethodID(locationClass, "setLatitude", "(D)V");
    jmethodID setLng = env->GetMethodID(locationClass, "setLongitude", "(D)V");
    jmethodID setAlt = env->GetMethodID(locationClass, "setAltitude", "(D)V");
    jmethodID setAcc = env->GetMethodID(locationClass, "setAccuracy", "(F)V");
    jmethodID setTime = env->GetMethodID(locationClass, "setTime", "(J)V");
    jmethodID setElapsed = env->GetMethodID(locationClass,
                                            "setElapsedRealtimeNanos", "(J)V");

    // Mock values — replaced by frame data in full implementation
    env->CallVoidMethod(location, setLat, 39.9042 + (elapsed % 1000) * 0.00001);
    env->CallVoidMethod(location, setLng, 116.4074 + (elapsed % 1000) * 0.00001);
    env->CallVoidMethod(location, setAlt, 50.0);
    env->CallVoidMethod(location, setAcc, 5.0f);
    env->CallVoidMethod(location, setTime, getSystemTimeMs());
    env->CallVoidMethod(location, setElapsed, getElapsedRealtimeNs());

    env->DeleteLocalRef(provider);
    return location;
}

// ── Sensor data ──

jfloatArray PlaybackEngine::getCurrentSensorValues(JNIEnv *env, int sensorType) {
    ensureJvm(env);

    int nValues = 3; // Most sensors have 3 values
    if (sensorType == 19)
        nValues = 1; // Step counter: 1 value

    jfloatArray result = env->NewFloatArray(nValues);
    jfloat *elements = env->GetFloatArrayElements(result, nullptr);

    // Default values — replaced by frame data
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
    // Use weak reference to avoid preventing GC
    jweak weakRef = env->NewWeakGlobalRef(listener);
    locationListeners_.push_back({weakRef});
}

void PlaybackEngine::unregisterLocationListener(JNIEnv *env, jobject listener) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    // In production, compare and remove matching entry
    for (auto &entry : locationListeners_) {
        env->DeleteWeakGlobalRef(entry.listener);
    }
    locationListeners_.clear();
}

void PlaybackEngine::registerSensorListener(
    JNIEnv *env, jobject listener, int sensorType, int samplingPeriodUs) {
    std::lock_guard<std::mutex> lock(listenerMutex_);
    jweak weakRef = env->NewWeakGlobalRef(listener);
    sensorListeners_.push_back({weakRef, sensorType, samplingPeriodUs});
}

// ── Frame data ──

void PlaybackEngine::onFrameReceived(const char *frameData) {
    std::lock_guard<std::mutex> lock(frameMutex_);
    frameQueue_.push_back(frameData);
}

// ── Internal helpers ──

int64_t PlaybackEngine::currentTimeMs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int64_t PlaybackEngine::getSystemTimeMs() {
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int64_t PlaybackEngine::getElapsedRealtimeNs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

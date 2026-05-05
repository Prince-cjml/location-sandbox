# RoboSandbox — Implementation Document

> **Project**: Android Motion Planning Simulator — Noise-Injected Route Tracking
> **Course**: Robotics / Sensor Fusion (educational)
> **Language**: Kotlin (app) + C++ NDK (Zygisk module) + Python (tools)
> **Target**: Android 8.0+ (API 26), AVD or rooted physical device

---

## Table of Contents

1. [Project Overview](#1-project-overview)
2. [File Structure](#2-file-structure)
3. [Component Breakdown](#3-component-breakdown)
   - [Android App (Kotlin + Compose)](#31-android-app-kotlin--compose)
   - [Sensor Engine (Kotlin)](#32-sensor-engine-kotlin)
   - [Zygisk Module (C++ NDK)](#33-zygisk-module-c-ndk)
   - [Python Desktop Tools](#34-python-desktop-tools)
4. [Build Instructions](#4-build-instructions)
5. [Deployment](#5-deployment)
6. [Testing Guide](#6-testing-guide)
7. [Verification](#7-verification)
8. [Migrating to a New Workstation](#8-migrating-to-a-new-workstation)
9. [Known Limitations](#9-known-limitations)

---

## 1. Project Overview

RoboSandbox is a three-component system:

```
┌──────────────────────┐       ┌──────────────────────────────────────────┐
│  Python Desktop Tool  │───┐   │  Android Device (AVD / Rooted Phone)    │
│  (motion_planner/)    │   │   │                                          │
│                       │   │   │  ┌──────────────────────────────────┐   │
│  planner.py           │   ├──→│  │  Control App (Kotlin)            │   │
│    ↓ OSRM API         │   │   │  │                                  │   │
│    ↓ reference_path   │   │   │  │  MotionPlanner.kt  NoiseModel.kt│   │
│    ↓ .json export     │   │   │  │  RouteListScreen   PlaybackCtrl │   │
│                       │   │   │  │  PathVisualizer    StatusPanel  │   │
│  noise_analysis.py    │   │   │  └────────────┬─────────────────┘   │   │
│    ↓ Monte Carlo      │   │   │               │ IPC (Unix socket)   │   │
│    ↓ Deviation plots  │   │   │               ▼                      │   │
└──────────────────────┘   │   │  ┌──────────────────────────────────┐   │
                           │   │  │  Zygisk Module (C++ .so)         │   │
                           └──→│  │                                  │   │
                               │  │  zygisk_main.cpp (entry)         │   │
                               │  │  location_hooks.cpp (LocationMgr)│   │
                               │  │  sensor_hooks.cpp (SensorMgr)    │   │
                               │  │  ipc_server.cpp (socket)         │   │
                               │  │  playback_engine.cpp (state)     │   │
                               │  └──────────────────────────────────┘   │
                               └──────────────────────────────────────────┘
```

**Data flow**:
1. Python tool fetches a route from OSRM (Open Source Routing Machine), applies time parameterization, exports `reference_path.json`
2. JSON is pushed to the Android device via ADB
3. Control app loads the JSON, displays the reference path on a canvas
4. `SimulationService` runs in the background: samples waypoints in time, adds GPS/IMU/step noise via `NoiseModel`
5. If the Zygisk module is installed, the noisified data is pushed via Unix socket IPC to `location_hooks.cpp` and `sensor_hooks.cpp`, which inject it into `LocationManager` and `SensorManager` callbacks
6. The Python `noise_analysis.py` can run offline Monte Carlo simulations on the same route for report-quality plots

---

## 2. File Structure

```
location-sandbox/
│
├── build.gradle.kts                     # Root Gradle build
├── settings.gradle.kts                  # Gradle settings
├── gradle.properties                    # Gradle JVM/Android config
├── gradle/libs.versions.toml            # Version catalog
├── README.md                            # Quick-start guide
├── IMPLEMENTATION.md                    # THIS FILE
│
├── app/                                 # ===== ANDROID APP MODULE =====
│   ├── build.gradle.kts                 # App build config (Kotlin + Compose + NDK)
│   ├── proguard-rules.pro               # ProGuard rules
│   └── src/main/
│       ├── AndroidManifest.xml          # Permissions + Activity + Service
│       ├── res/values/strings.xml       # App strings
│       ├── res/values/themes.xml        # Material theme
│       │
│       ├── cpp/                         # Native C++ (Zygisk module source)
│       │   ├── CMakeLists.txt           # NDK CMake build
│       │   └── include/zygisk.hpp       # Zygisk API header stub
│       │
│       └── java/com/robosandbox/
│           ├── data/
│           │   ├── Waypoint.kt          # Single waypoint data class
│           │   ├── ReferencePath.kt     # Full path + time-interpolated sampling
│           │   ├── NoiseConfig.kt       # All configurable noise parameters
│           │   └── RouteRepository.kt   # JSON file I/O via Gson
│           │
│           ├── engine/
│           │   ├── MotionPlanner.kt     # Cubic Hermite spline interpolation
│           │   └── NoiseModel.kt        # GPS/IMU/step noise generators
│           │
│           ├── ipc/
│           │   └── ModuleClient.kt      # Unix socket client → Zygisk module
│           │
│           ├── service/
│           │   └── SimulationService.kt # Foreground service driving playback
│           │
│           └── ui/
│               ├── MainActivity.kt      # Entry point + nav host
│               ├── theme/Theme.kt       # Material3 theme
│               ├── RouteListScreen.kt   # Route list with refresh
│               ├── PlaybackControls.kt  # Start/stop + noise sliders
│               ├── PathVisualizer.kt    # Canvas drawing: ref vs noisy path
│               └── StatusPanel.kt       # Real-time metrics display
│
├── module/                              # ===== MAGISK/ZIGISK MODULE =====
│   ├── module.prop                      # Module metadata (name, version, author)
│   ├── customize.sh                     # Install script (sets permissions)
│   ├── META-INF/                        # (empty, for Magisk packaging)
│   │
│   └── native/                          # C++ source (compiled separately from app)
│       ├── CMakeLists.txt               # Standalone CMake build for Zygisk .so
│       └── src/
│           ├── zygisk_main.cpp          # Module entry: onLoad, preAppSpecialize
│           ├── location_hooks.h         # Header for LocationManager hooks
│           ├── location_hooks.cpp       # Hook getLastKnownLocation, requestLocationUpdates
│           ├── sensor_hooks.h           # Header for SensorManager hooks
│           ├── sensor_hooks.cpp         # Hook registerListener, getDefaultSensor
│           ├── ipc_server.h             # Header for IPC server
│           ├── ipc_server.cpp           # Unix domain socket listener
│           ├── playback_engine.h        # Header for playback state machine
│           └── playback_engine.cpp      # State machine + data provider
│
├── motion_planner/                      # ===== PYTHON DESKTOP TOOLS =====
│   ├── requirements.txt                 # requests, numpy, matplotlib, scipy
│   ├── planner.py                       # OSRM route fetch + time param + JSON export
│   ├── noise_analysis.py                # Monte Carlo GPS noise analysis + plots
│   └── output/                          # Generated reference_path.json files
│
└── tests/                               # ===== TESTS =====
    ├── sample_route.json                # Small test route (16 waypoints)
    └── integration/
        ├── test_location_injection.sh   # ADB-based location injection test
        └── test_sensor_injection.sh     # ADB-based sensor injection test
```

---

## 3. Component Breakdown

### 3.1 Android App (Kotlin + Compose)

#### **Data Layer** (`data/`)

| File | Purpose |
|------|---------|
| `Waypoint.kt` | Single point: lat, lng, alt, time_offset, speed, heading, step_count. All fields are pre-computed by the Python planner. |
| `ReferencePath.kt` | Holds a list of `Waypoint`s + metadata (name, mode, total distance, total duration). Provides `sampleAtTime(timeSec)` which does binary search + linear interpolation between adjacent waypoints. Includes `lerpAngle()` for correct heading interpolation across the 0°/360° boundary. |
| `NoiseConfig.kt` | Data class with 25 configurable float parameters grouped into GPS, accelerometer, gyroscope, and step counter noise. Defaults are set to typical real-world values. |
| `RouteRepository.kt` | Loads `reference_path.json` files from `/sdcard/Android/data/com.robosandbox/files/routes/`. Uses Gson for deserialization. Exposes `listRoutes()` and `loadRoute(name)` as suspend functions. |

**Key code — `ReferencePath.sampleAtTime()`**:
```kotlin
fun sampleAtTime(timeSec: Double): Waypoint? {
    if (waypoints.isEmpty()) return null
    // Clamp to bounds
    if (timeSec <= waypoints.first().timeOffsetSec) return waypoints.first()
    if (timeSec >= waypoints.last().timeOffsetSec) return waypoints.last()
    // Binary search for segment, then linear interpolation (lat, lng, alt, speed, heading, steps)
}
```

#### **UI Layer** (`ui/`)

| File | Purpose |
|------|---------|
| `MainActivity.kt` | Sets up Compose with `NavHost` navigating between route list and playback screens. |
| `RouteListScreen.kt` | `LazyColumn` of available routes. Shows refresh FAB and ADB instructions when empty. |
| `PlaybackControls.kt` | Main control surface: route summary card, Start/Stop button, speed slider (0.5×–10×), and four noise parameter sliders (GPS σ, accel bias, gyro bias, step jitter). Launches `SimulationService` on start. |
| `PathVisualizer.kt` | Custom `Canvas` composable that draws the reference path as a blue line with green (start) and red (end) markers. Optionally overlays a noisy trace in orange. Uses lat/lng bounding box to scale to canvas size. |
| `StatusPanel.kt` | Real-time card showing current noisy position, speed, deviation from reference, step count, and a `LinearProgressIndicator`. Updates via coroutine every 200 ms. |

#### **Service Layer** (`service/`)

| File | Purpose |
|------|---------|
| `SimulationService.kt` | Android foreground service (`FOREGROUND_SERVICE_LOCATION`) that drives the route playback. Key behavior: |
| | - Receives the full `ReferencePath` JSON via intent extra |
| | - Pre-computes smooth waypoints via `MotionPlanner.generateSmoothWaypoints()` |
| | - Runs a coroutine loop at ~50 Hz: samples current waypoint → adds GPS/IMU/step noise via `NoiseModel` → pushes frame to Zygisk module via IPC → logs |
| | - Respects pause/resume and speed multiplier |

#### **IPC Layer** (`ipc/`)

| File | Purpose |
|------|---------|
| `ModuleClient.kt` | Connects to the Zygisk module's Unix domain socket at `@robosandbox` (abstract namespace). Protocol: plain text, newline-terminated. Commands: `START <json>`, `PAUSE`, `RESUME`, `STOP`, `SET_SPEED <float>`, `FRAME <lat> <lng> <alt> <ax> <ay> <az> <gx> <gy> <gz> <steps> <step_detected>`. |

---

### 3.2 Sensor Engine (Kotlin)

#### `MotionPlanner.kt`

Implements **cubic Hermite spline interpolation** (Catmull-Rom tangents) between reference waypoints. Key methods:

| Method | Purpose |
|--------|---------|
| `generateSmoothWaypoints()` | Iterates over all segments, subdivides each into sub-segments of at most `maxSegmentDurationMs` (default 100 ms = 10 Hz), applies Hermite interpolation to lat/lng/alt/heading. |
| `tangentAt(i)` | Centered finite difference for tangent at waypoint `i`. |
| `hermiteInterpolate(a, b, m0, m1, t)` | Cubic Hermite basis functions `h00, h10, h01, h11` applied to position vector. |
| `haversineMeters(a, b)` | Haversine formula for great-circle distance. |
| `angleDiff(a, b)` | Shortest angular difference (handles 0°/360° wrap). |

#### `NoiseModel.kt`

The core contribution of this project. Implements 4 noise models with persistent state (correlated across samples). Key methods:

| Method | Purpose |
|--------|---------|
| `addGpsNoise(wp, dtSec)` | Returns `NoisyGpsReading(lat, lng, alt, hdop)`. Applies: (1) zero-mean Gaussian σ=configurable, (2) Ornstein-Uhlenbeck auto-correlated drift with state `(ouX, ouY)` that evolves as `dX = -θ·X·dt + σ·dW`, (3) multipath outliers with configurable probability and magnitude. |
| `addAccelNoise(idealX, idealY, idealZ, dtSec)` | Returns `float[3]`. Applies: (1) constant per-axis bias, (2) bias instability via random walk (`σ = 0.01 m/s²/√Hz`), (3) scale factor error (±1-3%), (4) cross-axis sensitivity (1.5%), (5) velocity random walk. |
| `addGyroNoise(idealX, idealY, idealZ, dtSec)` | Returns `float[3]`. Applies: (1) constant per-axis bias, (2) angular random walk, (3) scale factor error. |
| `computeSteps(speedMps, dtSec)` | Returns `StepResult(count, detected)`. Derives step frequency from `speed / strideLength`. Applies: (1) timing jitter (CV ~10%), (2) missed steps (Bernoulli 5%), (3) false positives at rest (1%), (4) acceleration-dependent jitter. |
| `reset()` | Resets all persistent state (OU position, bias drift states, step counter). Call on route restart. |

**Key algorithmic detail — OU process**:
```kotlin
// Ornstein-Uhlenbeck: dX = -θ·X·dt + σ·dW
ouX += -theta * ouX * dt + sigma * sqrt(dt) * nextGaussian()
```
This produces auto-correlated noise (unlike white noise), simulating real GPS drift that doesn't jump randomly between independent samples.

---

### 3.3 Zygisk Module (C++ NDK)

#### Overview

The Zygisk module is a native `.so` library injected into every Android app process by Magisk's Zygisk. It hooks Java methods at runtime to intercept location and sensor data.

**Files compiled together**:

| File | Lines | Purpose |
|------|-------|---------|
| `zygisk_main.cpp` | ~60 | Module entry point. `preAppSpecialize()` decides which processes to hook, then installs `LocationManagerHooks` and `SensorManagerHooks`. |
| `location_hooks.cpp` | ~100 | Hooks `LocationManager.getLastKnownLocation()`, `requestLocationUpdates()`, `removeUpdates()`. When playback is active, returns noisified `Location` objects from the engine. |
| `sensor_hooks.cpp` | ~90 | Hooks `SensorManager.registerListener()`, `getDefaultSensor()`. Registers listeners in the engine so sensor data can be injected. |
| `ipc_server.cpp` | ~130 | Creates a Unix domain socket in the abstract namespace (`@robosandbox`). Accepts commands in a background thread: START/PAUSE/RESUME/STOP/SET_SPEED/FRAME. |
| `playback_engine.h/cpp` | ~180 | State machine (IDLE → PLAYING → PAUSED). Maintains timer, speed multiplier, frame queue, and registered location/sensor listeners. Pushes data to listeners via JNI. |

**Hook mechanism** — using Zygisk API:
```cpp
api->hookJniNative(
    env,
    "android/location/LocationManager",      // class name
    "getLastKnownLocation",                   // method name
    "(Ljava/lang/String;)Landroid/location/Location;",  // signature
    (void*)hooK_getLastKnownLocation,         // replacement
    &orig_getLastKnownLocation                // original pointer
);
```

**IPC protocol** (plain text, newline-terminated):
```
→ START {"name":"...", "waypoints":[...], ...}
← OK

→ PAUSE
← OK

→ FRAME 39.9042 116.4074 50.0 0.1 -0.2 9.81 0.01 -0.01 0.0 1234 1
← OK
```

#### Building the Zygisk Module

```bash
# Prerequisites: NDK r26+ installed, or standalone CMake with Android toolchain
cd module/native

# Method 1: Using Android NDK's CMake
cmake -B build \
    -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-26
cmake --build build

# The .so is at: build/librobosandbox_zygisk.so
```

#### Packaging as Magisk Module

```
module/
├── module.prop                  # Module metadata
├── customize.sh                 # Post-install script
├── zygisk/arm64/                # <-- place the compiled .so here
│   └── librobosandbox_zygisk.so
└── META-INF/                    # (empty)
```

Package:
```bash
cd module
zip -r robosandbox.zip . -x "native/*"
# Sign and sideload, or use Magisk Manager
adb push robosandbox.zip /sdcard/
adb shell magisk --install-module /sdcard/robosandbox.zip
adb reboot
```

---

### 3.4 Python Desktop Tools

#### `planner.py`

A command-line tool that:

1. **Resolves locations**: accepts either `"lat,lng"` strings or place names (geocoded via Nominatim)
2. **Fetches route**: calls OSRM public API (`/route/v1/{profile}/{start};{end}`) to get road-network waypoints
3. **Time-parameterizes**: assigns timestamps to each waypoint based on a speed profile:
   - `constant`: fixed speed throughout
   - `trapezoidal`: accelerate for 20%, cruise, decelerate for 20%
   - `sinusoidal`: sinusoidal variation of ±30% around the set speed
4. **Exports JSON**: `reference_path.json` with all required fields

Usage:
```bash
cd motion_planner
pip install -r requirements.txt

# By coordinates
python planner.py "39.9042,116.4074" "39.9350,116.4300" --mode walking -o output/beijing.json

# By place name (requires internet)
python planner.py "Tiananmen Square" "Olympic Park, Beijing" --speed 1.4 --profile trapezoidal

# All options
python planner.py --help
```

Output schema (`reference_path.json`):
```json
{
  "name": "39.9042,116.4074→39.9350,116.4300",
  "mode": "walking",
  "total_distance_m": 4592.3,
  "total_duration_s": 3280.2,
  "waypoints": [
    {
      "lat": 39.9042,
      "lng": 116.4074,
      "alt": 0.0,
      "time_offset_s": 0.0,
      "speed": 1.4,
      "heading": 45.0,
      "step_count": 0
    },
    "..."
  ]
}
```

#### `noise_analysis.py`

A Monte Carlo simulation tool for offline analysis:

1. Loads a `reference_path.json`
2. Runs N independent noisy simulations (default 100)
3. Tracks per-waypoint deviation (CDF, mean, std, max)
4. Generates a 4-panel figure:
   - **Top-left**: Deviation envelope (±1σ shaded, mean, max)
   - **Top-right**: Histogram of mean deviations
   - **Bottom-left**: Reference path + 3 noisy sample traces
   - **Bottom-right**: CDF curve with median and 95th percentile markers

Usage:
```bash
python noise_analysis.py output/beijing.json --runs 200 --sigma 5.0 -o noise_report.png
```

Output: `noise_report.png` + terminal summary statistics.

---

## 4. Build Instructions

### Prerequisites

| Tool | Version | Notes |
|------|---------|-------|
| Android Studio | Hedgehog (2023.1.1+) | For SDK/NDK management |
| Android SDK | 34 | `sdkmanager "platforms;android-34"` |
| Android NDK | r26 (26.1.10909125) | `sdkmanager "ndk;26.1.10909125"` |
| Gradle | 8.2+ (wrapper included) | Auto-downloaded |
| JDK | 17 | Included in Android Studio |
| Python | 3.11+ | For motion planner tools |
| ADB | Latest | Platform tools |

### SDK/NDK Setup

Ensure `local.properties` exists at project root:
```
sdk.dir=C:\\Users\\<user>\\AppData\\Local\\Android\\Sdk
```

Or let Android Studio auto-configure it on first open.

### Build the Android App

```bash
# Clean build
./gradlew clean :app:assembleDebug

# Build and install on connected device/emulator
./gradlew :app:installDebug
```

### Build the Zygisk Module

```bash
# Using CMake directly (standalone build)
cd module/native

# Set ANDROID_NDK_HOME to your NDK path
set ANDROID_NDK_HOME=C:\Users\<user>\AppData\Local\Android\Sdk\ndk\26.1.10909125

cmake -B build ^
    -DCMAKE_TOOLCHAIN_FILE=%ANDROID_NDK_HOME%/build/cmake/android.toolchain.cmake ^
    -DANDROID_ABI=arm64-v8a ^
    -DANDROID_PLATFORM=android-26

cmake --build build

# The .so is at build/librobosandbox_zygisk.so
```

### Common Build Issues

| Issue | Fix |
|-------|-----|
| `SDK location not found` | Create `local.properties` with `sdk.dir=...` |
| `Failed to find CMake` | Install CMake via SDK Manager or add to PATH |
| `zygisk.hpp not found` | Copy official header from Magisk source to `app/src/main/cpp/include/` |
| `compileSdk 34 not installed` | Run `sdkmanager "platforms;android-34"` |
| `Kotlin compiler version mismatch` | Check `composeCompiler` version in `libs.versions.toml` matches Kotlin version |

---

## 5. Deployment

### 5.1 Development Environment (AVD)

1. **Create AVD** in Android Studio:
   - Device: Pixel 6
   - Image: **AOSP API 33** (not Google Play — AOSP has root access)
   - RAM: 2048 MB
   - Storage: 2 GB

2. **Verify AVD is working**:
   ```bash
   adb devices
   adb root                     # Should return "adbd is already running as root"
   adb shell dumpsys location   # Should show location service running
   ```

3. **Push a route**:
   ```bash
   python motion_planner/planner.py "39.9042,116.4074" "39.9350,116.4300" -o motion_planner/output/test.json
   adb shell mkdir -p /sdcard/Android/data/com.robosandbox/files/routes/
   adb push motion_planner/output/test.json /sdcard/Android/data/com.robosandbox/files/routes/
   ```

4. **Build and install**:
   ```bash
   ./gradlew :app:installDebug
   adb shell am start -n com.robosandbox/.ui.MainActivity
   ```

### 5.2 Zygisk Module (Rooted Device)

1. **Install Magisk** on the device (requires unlocked bootloader)
2. **Build the Zygisk .so** (see Section 4)
3. **Package the Magisk module** (see Section 3.3)
4. **Install** via Magisk Manager or ADB sideload
5. **Reboot** the device
6. **Verify** the module appears in Magisk Manager modules list

### 5.3 BlueStacks (Not Recommended)

BlueStacks does not support system-level hooking. The app's standalone mode (without Zygisk) will log noise-injected data to logcat and display the noisy path on the canvas, but will **not** inject data into other apps' location/sensor APIs.

---

## 6. Testing Guide

### 6.1 Unit Tests (Manual)

Run these verification steps after any change to the engine:

```kotlin
// In your head or in a test file:
// 1. MotionPlanner accuracy
val path = ReferencePath(...)
val planner = MotionPlanner(path)
val smooth = planner.generateSmoothWaypoints()
// Verify: smooth[0] ≈ path.waypoints[0] within 1m
// Verify: smooth.last ≈ path.waypoints.last within 1m
// Verify: number of smooth waypoints >= original (subdivision)

// 2. NoiseModel statistics
val model = NoiseModel(NoiseConfig())
val samples = mutableListOf<Double>()
repeat(10000) {
    val (noisyLat, _, _, _, _) = model.addGpsNoise(
        Waypoint(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0), 1.0
    )
    samples.add(noisyLat * 111320.0)  // convert degrees → meters
}
// Verify: mean ≈ 0, std dev ≈ σ (within 10% tolerance)
// Verify: distribution is approximately Gaussian

// 3. Physical consistency
val accel = model.addAccelNoise(0f, 0f, 9.81f, 0.02)
val magnitude = sqrt(accel[0]^2 + accel[1]^2 + accel[2]^2)
// Verify: magnitude ∈ [8, 12] m/s²
```

### 6.2 Integration Tests (ADB)

#### Location Injection Test

```bash
tests/integration/test_location_injection.sh
```

This script:
1. Verifies ADB connection
2. Pushes `sample_route.json` to the device
3. Launches RoboSandbox
4. Starts playback via intent
5. Checks `adb shell dumpsys location` for injected coordinates
6. Verifies app process is running

**Expected output**:
```
[1] Checking ADB connection... OK
[2] Pushing sample route... OK
[3] Launching RoboSandbox... OK
[4] Checking initial location state... (empty)
[5] Triggering playback... OK
[6] Verifying location injection...
    PASS: Location data detected
    latitude = 39.99...
    longitude = 116.39...
[7] Checking app process... PASS: App running
```

#### Sensor Injection Test

```bash
tests/integration/test_sensor_injection.sh
```

This script:
1. Starts the simulation service with a test route
2. Checks `adb logcat -s RoboSandbox` for accel/gyro/step log lines
3. Optionally checks `adb shell dumpsys sensorservice` (requires root)
4. Verifies the service is running

**Expected output**:
```
[3] Checking logcat for sensor output...
    Accel: 0.12, -0.08, 9.81  Gyro: 0.01, -0.01, 0.00  Steps: 42
    Accel: 0.15, -0.10, 9.79  Gyro: 0.02, -0.01, 0.00  Steps: 43
```

### 6.3 AVD Sensor Simulation (Alternative without Zygisk)

The Android Emulator has built-in sensor controls:

```bash
# Set GPS location
adb emu geo fix 116.4074 39.9042

# Set sensor values (requires telnet)
telnet localhost 5554
> sensor set acceleration 0:0:9.81
> sensor set gyroscope 0:0:0
> sensor set magnetic-field 20:5:-45
> quit
```

### 6.4 Python Tools Test

```bash
# Test the planner generates valid JSON
cd motion_planner
python planner.py "39.9,116.4" "40.0,116.5" -o output/test_route.json
python -c "import json; d=json.load(open('output/test_route.json')); print(len(d['waypoints']), 'waypoints')"

# Test the noise analysis runs without error
python noise_analysis.py output/test_route.json --runs 10 --sigma 3.0 -o output/test_analysis.png
```

---

## 7. Verification

After deployment, confirm each component works:

### 7.1 App Standalone Mode

| Check | Method | Expected |
|-------|--------|----------|
| App launches | `adb shell am start -n ...` | Route list screen appears |
| Route loads | Tap a route | Route summary + path canvas shown |
| Playback starts | Tap "Start" | Notification appears, position updates in StatusPanel |
| Noise visible | Watch canvas | Orange noisy trace diverges from blue reference |
| Parameters change | Drag sliders | Noise amplitude changes in real-time |

### 7.2 With Zygisk Module

| Check | Method | Expected |
|-------|--------|----------|
| Module installed | Magisk Manager | "RoboSandbox" listed, enabled |
| Location injection | `adb shell dumpsys location` | Coordinates match route (with noise) |
| Sensor injection | `adb shell dumpsys sensorservice` | Accel/gyro values present |
| Steps inject | In a fitness app (if testing) | Step counter increments during playback |
| `isFromMockProvider()` | Via test app | Returns `false` (Zygisk hooks before this check) |

### 7.3 Python Tools

| Check | Method | Expected |
|-------|--------|----------|
| Route fetch | `planner.py` with coordinates | Valid JSON with 100+ waypoints |
| Time param | Check `time_offset_s` field | Monotonically increasing |
| Noise analysis | `noise_analysis.py --runs 100` | 4-panel PNG saved, statistics printed |

---

## 8. Migrating to a New Workstation

To move this project to another computer:

### 8.1 Minimal Transfer

Copy these files/folders:

```
location-sandbox/
├── app/                          # Full app source
├── module/                       # Zygisk module source
├── motion_planner/               # Python tools
├── tests/                        # Test scripts
├── build.gradle.kts              # Root build
├── settings.gradle.kts           # Gradle settings
├── gradle.properties             # Gradle config
├── gradle/                       # Version catalog + wrapper
└── gradlew / gradlew.bat         # Gradle wrapper scripts
```

**Do NOT copy** (will be regenerated):
- `build/` directories
- `.gradle/` cache
- `local.properties` (machine-specific SDK path)
- `app/build/` output
- `module/native/build/`
- `__pycache__/` directories
- `.idea/` (optional, can share for project settings)

### 8.2 Setup on New Machine

```bash
# 1. Clone or copy the project

# 2. Install Python dependencies
cd motion_planner
pip install -r requirements.txt

# 3. Open in Android Studio
#    - File → Open → select location-sandbox/
#    - Let Gradle sync complete
#    - If NDK is not found, install via SDK Manager

# 4. Create local.properties (or let Android Studio do it)
echo "sdk.dir=C:\\Users\\%USERNAME%\\AppData\\Local\\Android\\Sdk" > local.properties

# 5. Create an AVD (if needed)
#    - Pixel 6, AOSP API 33

# 6. Verify build
./gradlew :app:assembleDebug
```

### 8.3 Verifying the Migration

```bash
# 1. Build works
./gradlew :app:assembleDebug
echo "Exit code: $?"  # Should be 0

# 2. Python tools work
cd motion_planner
python planner.py "39.9,116.4" "40.0,116.5" -o output/test_migration.json
python noise_analysis.py output/test_migration.json --runs 10 -o output/test_migration.png

# 3. ADB works (if device connected)
adb devices
```

---

## 9. Known Limitations

1. **Zygisk module incomplete**: The `playback_engine.cpp`'s `getCurrentLocation()` returns mock coordinates rather than interpolating from the loaded path. The full implementation needs to parse the loaded JSON, maintain a time cursor, and interpolate between waypoints.

2. **`zygisk.hpp` is a stub**: The file at `app/src/main/cpp/include/zygisk.hpp` is a minimal interface definition. For actual compilation, replace it with the official header from the Magisk source repository (`Magisk/native/jni/zygisk/zygisk.hpp`).

3. **No unit test framework**: Tests are manual shell scripts. For production use, add JUnit 4/5 tests for `MotionPlanner` and `NoiseModel`, and Robolectric tests for the ViewModel layer.

4. **Path visualization is lat/lng only**: The `PathVisualizer` uses a simple canvas without map tiles. For a more polished view, integrate osmdroid or Google Maps.

5. **Single-threaded IPC**: The IPC server handles one connection at a time. For multiple concurrent clients, add threading or use a socket pair per connection.

6. **No fallback Zygisk module**: If the module is not installed, the app runs in standalone mode (logs only, no system injection). This is intentional but should be documented in the UI (show a badge when module is connected).

7. **Altitude noise is basic**: Currently uses simple Gaussian noise. A more realistic model would correlate altitude with terrain data from a DEM (Digital Elevation Model).

8. **Step counter doesn't persist across reboots**: Real Android step counters survive reboots. The simulation resets on each playback start. To match real behavior, save/load the base step count to SharedPreferences.

9. **No per-app filtering in Zygisk module**: The module hooks ALL processes by default. For targeted use, modify `should_hook_process()` in `zygisk_main.cpp` to only hook specific package names.

10. **Python geocoding requires internet**: The Nominatim geocoding in `planner.py` needs an internet connection. Use coordinate strings (`lat,lng`) for offline operation.

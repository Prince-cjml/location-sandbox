# RoboSandbox — Android Motion Planning Simulator

A robotics/sensor-fusion educational project that demonstrates **motion planning with noise simulation** on Android. Generates a planned reference path using waypoint interpolation, then adds realistic sensor noise (GPS jitter, accelerometer drift, gyro bias, step timing jitter) to simulate the gap between a planned path and real-world sensor readings.

## Architecture

```
Python Desktop Tool              Android Device (AVD / Rooted Phone)
┌────────────────────┐          ┌─────────────────────────────────────┐
│ motion_planner.py  │──ADB──→  │ Control App (Kotlin + Compose)      │
│ - OSRM route fetch │          │  - Route selection & playback UI    │
│ - Time param.      │          │  - MotionPlanner (cubic spline)     │
│ - Export JSON      │          │  - NoiseModel (GPS/IMU/steps)       │
│ noise_analysis.py  │          │  - PathVisualizer canvas            │
│ - Monte Carlo sim  │          │                                     │
│ - Deviation plots  │          │ Zygisk Module (C++ NDK)             │
└────────────────────┘          │  - LocationManager hooks            │
                                │  - SensorManager hooks              │
                                │  - Unix socket IPC                  │
                                │  - Playback engine                  │
                                └─────────────────────────────────────┘
```

## Getting Started

### Prerequisites

- **Android Studio** (with SDK 34, NDK r26+)
- **Python 3.11+** with `pip install -r motion_planner/requirements.txt`
- **AVD** (Pixel 6 API 33 AOSP system image — root access enabled)

### 1. Generate a Route

```bash
cd motion_planner
python planner.py "39.9042,116.4074" "39.9350,116.4300" --mode walking --output route.json
```

Or by place name:
```bash
python planner.py "Tiananmen Square, Beijing" "Olympic Park, Beijing" -o beijing.json
```

### 2. Push Route to Device

```bash
adb shell mkdir -p /sdcard/Android/data/com.robosandbox/files/routes/
adb push motion_planner/output/route.json /sdcard/Android/data/com.robosandbox/files/routes/
```

### 3. Build & Run

```bash
# Build the APK
./gradlew :app:assembleDebug

# Install and launch
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.robosandbox/.ui.MainActivity
```

### 4. Install Zygisk Module (for system-level sensor injection)

```bash
# Build the module .so
cd module/native
cmake -B build && cmake --build build

# Package the Magisk module
# Copy the .so to module/zygisk/arm64/
# Zip it: cd module && zip -r robosandbox.zip *
# Sideload: adb push robosandbox.zip /sdcard/ && adb shell magisk --install-module robosandbox.zip
```

### 5. Run Noise Analysis

```bash
cd motion_planner
python noise_analysis.py output/route.json --runs 100 --sigma 5.0
```

## Project Structure

```
location-sandbox/
├── app/                          # Android app (Kotlin + Compose)
│   └── src/main/java/com/robosandbox/
│       ├── ui/                   # Screens (RouteList, Playback, Visualizer)
│       ├── data/                 # Models (ReferencePath, Waypoint, NoiseConfig)
│       ├── engine/               # Core (MotionPlanner, NoiseModel)
│       ├── service/              # SimulationService (background playback)
│       └── ipc/                  # ModuleClient (Unix socket → Zygisk)
├── module/                       # Magisk/Zygisk module (C++ NDK)
│   ├── module.prop               # Module metadata
│   ├── customize.sh              # Install script
│   └── native/src/               # C++ source
│       ├── zygisk_main.cpp       # Entry point
│       ├── location_hooks.cpp    # LocationManager hooks
│       ├── sensor_hooks.cpp      # SensorManager hooks
│       ├── ipc_server.cpp        # Unix domain socket
│       └── playback_engine.cpp   # State machine
├── motion_planner/               # Python desktop tools
│   ├── planner.py                # OSRM route planner
│   ├── noise_analysis.py         # Monte Carlo analysis + plots
│   └── requirements.txt
└── tests/                        # Integration tests
    └── integration/
        ├── test_location_injection.sh
        └── test_sensor_injection.sh
```

## Noise Models

| Sensor | Noise Types | Parameters |
|--------|-------------|------------|
| GPS | Gaussian + Ornstein-Uhlenbeck + multipath outliers | σ_pos, θ, σ_OU, p_outlier |
| Accelerometer | Bias + drift + random walk + scale error + cross-axis | b, σ_RW, s, c_cross |
| Gyroscope | Bias + angular random walk + scale error | b, σ_ARW, s |
| Step Counter | Stride model + timing jitter + missed/spurious | stride_len, CV, p_miss, p_false |

## Verification

```bash
# Location injection
adb shell dumpsys location

# Sensor injection
adb shell dumpsys sensorservice

# App logs
adb logcat -s RoboSandbox
```

## License

Educational project for robotics coursework.

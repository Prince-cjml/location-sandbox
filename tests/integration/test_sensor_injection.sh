#!/bin/bash
# Integration test: verify sensor data injection.
# Requires: AVD with root access and a running app process.

set -e

PACKAGE="com.robosandbox"

echo "=== RoboSandbox — Sensor Injection Test ==="

# 1. Check device
echo "[1] Checking device..."
adb get-state || { echo "FAIL: No device connected"; exit 1; }

# 2. Launch app with a test route
echo "[2] Starting playback service..."
adb shell am start-foreground-service \
    -a com.robosandbox.START \
    --es path_json "{\"name\":\"sensor_test\",\"total_distance_m\":500,\"total_duration_s\":30,\"waypoints\":[{\"lat\":39.9,\"lng\":116.4,\"time_offset_s\":0,\"speed\":1.4,\"heading\":0,\"step_count\":0},{\"lat\":39.905,\"lng\":116.405,\"time_offset_s\":30,\"speed\":1.4,\"heading\":30,\"step_count\":42}]}"
sleep 2

# 3. Check logcat for sensor data
echo "[3] Checking logcat for sensor output..."
adb logcat -d -s "RoboSandbox" | grep -i "accel\|gyro\|step" | tail -10

# 4. Check dumpsys sensorservice
echo "[4] Checking dumpsys sensorservice..."
adb shell dumpsys sensorservice 2>/dev/null | head -20 || echo "  WARN: sensorservice not accessible"

# 5. Check the service is alive
echo "[5] Checking service status..."
adb shell dumpsys activity services "$PACKAGE" | head -10

echo ""
echo "=== Test Complete ==="

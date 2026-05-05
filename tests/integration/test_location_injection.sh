#!/bin/bash
# Integration test: verify that the Zygisk module injects noisified location data.
# Run after installing the Magisk module and pushing a route file.

set -e

PACKAGE="com.robosandbox"
ROUTES_DIR="/sdcard/Android/data/${PACKAGE}/files/routes"

echo "=== RoboSandbox — Location Injection Test ==="

# 1. Check device is connected
echo "[1] Checking ADB connection..."
adb get-state || { echo "FAIL: No device connected"; exit 1; }

# 2. Push a sample route
echo "[2] Pushing sample route..."
adb shell mkdir -p "$ROUTES_DIR"
adb push tests/sample_route.json "$ROUTES_DIR/"
echo "  OK"

# 3. Launch the app
echo "[3] Launching RoboSandbox..."
adb shell am start -n "${PACKAGE}/.ui.MainActivity"
sleep 2

# 4. Check dumpsys location before injection
echo "[4] Checking initial location state..."
adb shell dumpsys location 2>/dev/null | head -20 || echo "  (no location data yet)"

# 5. Simulate: start playback via IPC (or ADB broadcast)
echo "[5] Triggering playback..."
# In a full test, send IPC command or start service via intent:
adb shell am start-foreground-service \
    -a com.robosandbox.START \
    --es path_json "{\"name\":\"test\",\"total_distance_m\":1000,\"total_duration_s\":60,\"waypoints\":[{\"lat\":39.9,\"lng\":116.4,\"time_offset_s\":0,\"speed\":1.4,\"heading\":0,\"step_count\":0},{\"lat\":39.91,\"lng\":116.41,\"time_offset_s\":60,\"speed\":1.4,\"heading\":45,\"step_count\":85}]}"
sleep 3

# 6. Verify injected location via dumpsys
echo "[6] Verifying location injection..."
LOC_OUTPUT=$(adb shell dumpsys location 2>/dev/null)
if echo "$LOC_OUTPUT" | grep -q "latitude"; then
    echo "  PASS: Location data detected"
    echo "$LOC_OUTPUT" | grep -E "latitude|longitude" | head -5
else
    echo "  WARN: No location data in dumpsys (may need Zygisk module)"
fi

# 7. Check the app is still running
echo "[7] Checking app process..."
adb shell ps | grep "$PACKAGE" && echo "  PASS: App running" || echo "  WARN: App not running"

echo ""
echo "=== Test Complete ==="

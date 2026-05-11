#!/usr/bin/env python3
"""
Real-time GPS injection for RoboSandbox.
Injects track coordinates into the Android emulator's LocationManager.
"""
import json, math, random, subprocess, sys, time

def gaussian():
    u1 = random.random()
    u2 = random.random()
    return math.sqrt(-2 * math.log(u1)) * math.cos(2 * math.pi * u2)

def add_gps_noise(lat, lng, sigma_m=1.5, ou_state=(0.0, 0.0), dt=1.0):
    wx = gaussian() * sigma_m
    wy = gaussian() * sigma_m
    ou_x, ou_y = ou_state
    theta, ou_sigma = 0.05, 0.5
    sqrt_dt = math.sqrt(min(dt, 0.1))
    ou_x += -theta * ou_x * dt + ou_sigma * sqrt_dt * gaussian()
    ou_y += -theta * ou_y * dt + ou_sigma * sqrt_dt * gaussian()
    noisy_lat = lat + (wx + ou_x) / 111_320.0
    lat_rad = math.radians(lat)
    noisy_lng = lng + (wy + ou_y) / (111_320.0 * math.cos(lat_rad))
    return noisy_lat, noisy_lng, (ou_x, ou_y)

# Load the BEIDA track
track_path = "/home/xiyao/Documents/Projects/location-sandbox/motion_planner/output/beida_wusi_track.json"
with open(track_path) as f:
    track = json.load(f)

wps = track['waypoints']
print(f"Injecting: {track['name']}, {track['total_distance_m']:.0f}m at 北京大学五四体育场")
print("Check Google Maps or dumpsys location to verify.")
print()

ou_state = (0.0, 0.0)
prev_time = 0.0
idx = 0

try:
    while True:
        for wp in wps:
            dt = wp['time_offset_s'] - prev_time if idx > 0 else 1.0
            prev_time = wp['time_offset_s']
            idx += 1
            noisy_lat, noisy_lng, ou_state = add_gps_noise(
                wp['lat'], wp['lng'], ou_state=ou_state, dt=max(dt, 0.1)
            )
            subprocess.run(
                ['adb', 'emu', 'geo fix', f'{noisy_lng:.6f}', f'{noisy_lat:.6f}'],
                capture_output=True, timeout=3
            )
            time.sleep(max(dt / 5.0, 0.02))
        print(" Lap complete, restarting...")
        idx = 0; prev_time = 0.0; ou_state = (0.0, 0.0)
except KeyboardInterrupt:
    print("\nStopped.")

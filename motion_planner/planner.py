#!/usr/bin/env python3
"""
RoboSandbox — Motion Planner (Desktop Tool)

Fetches a route from the OSRM public API, time-parameterizes it,
and exports a reference_path.json for use by the Android app.

Usage:
    python planner.py "Beijing, China" "Shanghai, China" --mode walking --output beijing_shanghai.json
    python planner.py 39.9042,116.4074 31.2304,121.4737 --speed 1.4 --output route.json
"""

import argparse
import json
import math
import sys
import time
from typing import Callable, List, Tuple

import requests

OSRM_BASE = "https://router.project-osrm.org"


def geocode(query: str) -> Tuple[float, float]:
    """Resolve a place name to (lat, lng) using Nominatim."""
    url = "https://nominatim.openstreetmap.org/search"
    params = {"q": query, "format": "json", "limit": 1}
    headers = {"User-Agent": "RoboSandbox/1.0"}
    resp = requests.get(url, params=params, headers=headers)
    resp.raise_for_status()
    data = resp.json()
    if not data:
        raise ValueError(f"Could not geocode: {query}")
    return float(data[0]["lat"]), float(data[0]["lon"])


def parse_coord(s: str) -> Tuple[float, float]:
    """Parse a 'lat,lng' string."""
    parts = s.split(",")
    return float(parts[0].strip()), float(parts[1].strip())


def fetch_osrm_route(
    start: Tuple[float, float], end: Tuple[float, float], mode: str = "walking"
) -> List[Tuple[float, float, float]]:
    """
    Fetch a route from OSRM.
    Returns list of (lat, lng, distance_from_start_m) tuples.
    """
    profile = {"walking": "foot", "driving": "car", "cycling": "bike"}.get(mode, "foot")
    url = f"{OSRM_BASE}/route/v1/{profile}/{start[1]},{start[0]};{end[1]},{end[0]}"
    params = {
        "overview": "full",
        "geometries": "geojson",
        "steps": "true",
        "alternatives": "false",
    }
    resp = requests.get(url, params=params)
    resp.raise_for_status()
    data = resp.json()

    if data["code"] != "Ok" or not data["routes"]:
        raise RuntimeError(f"OSRM routing failed: {data.get('message', 'unknown')}")

    route = data["routes"][0]
    coords = route["geometry"]["coordinates"]  # [[lng, lat], ...]
    total_distance = route["distance"]  # meters

    # Convert to (lat, lng, dist) tuples
    waypoints: List[Tuple[float, float, float]] = []
    dist_so_far = 0.0
    prev = None
    for coord in coords:
        lng, lat = coord
        if prev is not None:
            dist_so_far += haversine(prev, (lat, lng))
        waypoints.append((lat, lng, dist_so_far))
        prev = (lat, lng)

    return waypoints


def haversine(a: Tuple[float, float], b: Tuple[float, float]) -> float:
    """Haversine distance in meters."""
    R = 6_371_000.0
    dlat = math.radians(b[0] - a[0])
    dlng = math.radians(b[1] - a[1])
    sin_lat = math.sin(dlat / 2)
    sin_lng = math.sin(dlng / 2)
    A = sin_lat * sin_lat + math.cos(math.radians(a[0])) * math.cos(math.radians(b[0])) * sin_lng * sin_lng
    A = max(0.0, min(1.0, A))
    return R * 2 * math.atan2(math.sqrt(A), math.sqrt(1 - A))


def time_parameterize(
    waypoints: List[Tuple[float, float, float]],
    speed_mps: float = 1.4,
    speed_profile: str = "constant",
) -> List[dict]:
    """
    Assign timestamps to waypoints based on a speed profile.

    Profiles:
        - "constant": fixed speed throughout
        - "trapezoidal": accelerate, cruise, decelerate
        - "sinusoidal": smooth sinusoidal speed variation
    """
    if not waypoints:
        return []

    total_dist = waypoints[-1][2]

    result = []
    for i, (lat, lng, dist) in enumerate(waypoints):
        # Speed profile
        fraction = dist / total_dist if total_dist > 0 else 0

        if speed_profile == "trapezoidal":
            # Accel for first 20%, cruise, decel for last 20%
            if fraction < 0.2:
                speed = speed_mps * (fraction / 0.2)
            elif fraction > 0.8:
                speed = speed_mps * ((1.0 - fraction) / 0.2)
            else:
                speed = speed_mps
        elif speed_profile == "sinusoidal":
            speed = speed_mps * (0.7 + 0.3 * math.sin(fraction * math.pi * 2))
        else:
            speed = speed_mps

        # Time offset (cumulative)
        if i == 0:
            time_sec = 0.0
        else:
            seg_dist = dist - waypoints[i - 1][2]
            # Average speed over segment
            prev_speed = result[-1]["speed"]
            avg_speed = (speed + prev_speed) / 2
            if avg_speed > 0:
                time_sec = result[-1]["time_offset_s"] + seg_dist / avg_speed
            else:
                time_sec = result[-1]["time_offset_s"]

        # Heading (bearing from previous point)
        if i == 0:
            heading = 0.0
        else:
            heading = bearing(
                (waypoints[i - 1][0], waypoints[i - 1][1]),
                (lat, lng),
            )

        # Step count (approximate)
        step_len = 1.0  # meters per step (runner's typical stride)
        steps = int(dist / step_len) if i > 0 else 0

        result.append({
            "lat": round(lat, 6),
            "lng": round(lng, 6),
            "alt": 0.0,
            "time_offset_s": round(time_sec, 3),
            "speed": round(speed, 3),
            "heading": round(heading, 1),
            "step_count": steps,
        })

    return result


def bearing(a: Tuple[float, float], b: Tuple[float, float]) -> float:
    """Bearing from a to b in degrees."""
    d_lng = math.radians(b[1] - a[1])
    lat1 = math.radians(a[0])
    lat2 = math.radians(b[0])
    x = math.sin(d_lng) * math.cos(lat2)
    y = math.cos(lat1) * math.sin(lat2) - math.sin(lat1) * math.cos(lat2) * math.cos(d_lng)
    return (math.degrees(math.atan2(x, y)) + 360) % 360


# ─────────────────────────────────────────────────────────
# Track geometry generator (400m standard sports field)
# ─────────────────────────────────────────────────────────

# IAAF standard 400m track parameters
TRACK_RUNNING_RADIUS_M = 36.8   # lane 1 running line: 36.5 + 0.30m offset
TRACK_LANE_WIDTH_M = 1.22       # width per lane
TRACK_STRAIGHT_M = 84.39        # straight length


def generate_track_waypoints(
    center_lat: float = 39.99,
    center_lng: float = 116.39,
    lane: int = 1,
    laps: int = 1,
    step_dist: float = 0.5,
) -> Tuple[List[Tuple[float, float, float]], float]:
    """
    Generate a parametric 400m standard oval track.

    Returns (waypoints, total_distance_m) where waypoints is a list of
    (lat, lng, cumulative_distance_from_start_m).

    Track aligned north-south, run counter-clockwise:
      1. Left straight (south → north)  at x = -radius
      2. Top curve      (left → right)  center at (0, +straight/2)
      3. Right straight (north → south) at x = +radius
      4. Bottom curve   (right → left)  center at (0, -straight/2)

    Start/finish: bottom of left straight = (-radius, -straight/2)
    """
    radius = TRACK_RUNNING_RADIUS_M + (lane - 1) * TRACK_LANE_WIDTH_M
    half_s = TRACK_STRAIGHT_M / 2.0

    # Convert local meters to lat/lng deltas
    def to_lat_lng(x_m: float, y_m: float) -> Tuple[float, float]:
        dlat = x_m / 111_320.0
        dlng = y_m / (111_320.0 * math.cos(math.radians(center_lat)))
        return center_lat + dlat, center_lng + dlng

    pts: List[Tuple[float, float, float]] = []
    cum_dist = 0.0

    def add(x: float, y: float) -> None:
        nonlocal cum_dist
        if pts:
            dx = x - pts[-1][0]
            dy = y - pts[-1][1]
            seg = math.hypot(dx, dy)
            if seg < 1e-4:
                return
            cum_dist += seg
        lat, lng = to_lat_lng(x, y)
        pts.append((x, y, cum_dist))  # store local coords for speed

    def flush_pts() -> None:
        """Convert stored local coords to final lat/lng tuples."""
        nonlocal pts
        result: List[Tuple[float, float, float]] = []
        cum = 0.0
        prev_x, prev_y = None, None
        for x, y, _ in pts:
            if prev_x is not None:
                dx = x - prev_x
                dy = y - prev_y
                cum += math.hypot(dx, dy)
            lat, lng = to_lat_lng(x, y)
            result.append((lat, lng, cum))
            prev_x, prev_y = x, y
        pts = result

    pts.clear()

    for _ in range(laps):
        # --- 1. Left straight: south → north ---
        # x = -radius, y: -half_s → +half_s
        n = max(2, int(TRACK_STRAIGHT_M / step_dist))
        for i in range(n + 1):
            t = i / n
            add(-radius, -half_s + t * TRACK_STRAIGHT_M)

        # --- 2. Top curve: left → right (counter-clockwise) ---
        # Center at (0, +half_s), θ: π → 0
        arc = math.pi * radius
        n = max(8, int(arc / step_dist))
        for i in range(1, n + 1):
            theta = math.pi * (1.0 - i / n)  # π → 0
            cx = radius * math.cos(theta)
            cy = half_s + radius * math.sin(theta)
            add(cx, cy)

        # --- 3. Right straight: north → south ---
        # x = +radius, y: +half_s → -half_s
        n = max(2, int(TRACK_STRAIGHT_M / step_dist))
        for i in range(1, n + 1):
            t = i / n
            add(+radius, half_s - t * TRACK_STRAIGHT_M)

        # --- 4. Bottom curve: right → left (counter-clockwise) ---
        # Center at (0, -half_s), θ: 0 → -π
        arc = math.pi * radius
        n = max(8, int(arc / step_dist))
        for i in range(1, n + 1):
            theta = -math.pi * (i / n)  # 0 → -π
            cx = radius * math.cos(theta)
            cy = -half_s + radius * math.sin(theta)
            add(cx, cy)

    flush_pts()
    total_dist = pts[-1][2] if pts else 0.0
    return pts, total_dist


def racing_speed(
    dist_m: float,
    total_dist: float,
    lap_dist: float,
    speed_mps: float,
) -> float:
    """
    Realistic running speed profile around a 400m track.
    - Block start: accelerate from 0 over ~30m (≈ 3s at 2.5 m/s²)
    - Straights: maintain target speed
    - Curves: slow down ~5% (centripetal limit)
    - Fatigue after lap 1: ~2% per lap speed drop
    """
    lap_num = int(dist_m / lap_dist) + 1
    fatigue = 1.0 - 0.02 * (lap_num - 1)
    pos_in_lap = dist_m % lap_dist
    half_s = TRACK_STRAIGHT_M / 2.0
    radius = TRACK_RUNNING_RADIUS_M  # approximate for speed profile
    curve_len = math.pi * radius

    # Determine position: left straight, top curve, right straight, or bottom curve
    left_straight_len = TRACK_STRAIGHT_M
    top_curve_start = left_straight_len
    top_curve_end = top_curve_start + curve_len
    right_straight_start = top_curve_end
    right_straight_end = right_straight_start + TRACK_STRAIGHT_M

    base_speed = speed_mps * fatigue

    if pos_in_lap < 30.0:
        # Acceleration phase (first 30m of lap = block start)
        return (pos_in_lap / 30.0) * base_speed
    elif pos_in_lap < left_straight_len:
        # Left straight: full speed
        return base_speed
    elif pos_in_lap < top_curve_end:
        # Top curve: slow down for the curve
        t = (pos_in_lap - top_curve_start) / curve_len
        curve_factor = 1.0 - 0.05 * math.sin(t * math.pi)  # smooth slowdown and speed-up
        return base_speed * curve_factor
    elif pos_in_lap < right_straight_end:
        # Right straight: full speed
        return base_speed
    else:
        # Bottom curve: slow down
        t = (pos_in_lap - right_straight_start) / curve_len
        curve_factor = 1.0 - 0.05 * math.sin(t * math.pi)
        return base_speed * curve_factor


def time_parameterize_custom(
    waypoints: List[Tuple[float, float, float]],
    speed_func: Callable[[float], float],
) -> List[dict]:
    """
    Assign timestamps to waypoints using a custom speed function.
    speed_func(dist_m) returns the speed in m/s at that cumulative distance.
    """
    if not waypoints:
        return []

    result = []
    for i, (lat, lng, dist) in enumerate(waypoints):
        speed = speed_func(dist)

        # Time offset (cumulative)
        if i == 0:
            time_sec = 0.0
        else:
            seg_dist = dist - waypoints[i - 1][2]
            prev_speed = result[-1]["speed"]
            avg_speed = (speed + prev_speed) / 2
            if avg_speed > 0:
                time_sec = result[-1]["time_offset_s"] + seg_dist / avg_speed
            else:
                time_sec = result[-1]["time_offset_s"]

        # Heading (bearing from previous point)
        if i == 0:
            heading = 0.0
        else:
            heading = bearing(
                (waypoints[i - 1][0], waypoints[i - 1][1]),
                (lat, lng),
            )

        # Step count (approximate)
        step_len = 1.0  # meters per step (runner's typical stride)
        steps = int(dist / step_len) if i > 0 else 0

        result.append({
            "lat": round(lat, 6),
            "lng": round(lng, 6),
            "alt": 0.0,
            "time_offset_s": round(time_sec, 3),
            "speed": round(speed, 3),
            "heading": round(heading, 1),
            "step_count": steps,
        })

    return result


def main():
    parser = argparse.ArgumentParser(description="RoboSandbox Motion Planner")
    parser.add_argument("start", nargs="?", default=None,
                        help="Start location (lat,lng or place name). Not used with --track.")
    parser.add_argument("end", nargs="?", default=None,
                        help="End location (lat,lng or place name). Not used with --track.")
    parser.add_argument("--mode", choices=["walking", "driving", "cycling"], default="walking")
    parser.add_argument("--speed", type=float, default=7.0,
                        help="Speed in m/s (default: 7.0 ≈ 25 km/h, suitable for running)")
    parser.add_argument("--profile", choices=["constant", "trapezoidal", "sinusoidal", "racing"],
                        default="constant")
    parser.add_argument("--output", "-o", default="route.json", help="Output JSON file")
    parser.add_argument("--name", default=None, help="Route name (default: auto-generated)")

    # Track generation options
    parser.add_argument("--track", action="store_true",
                        help="Generate a parametric 400m standard oval track instead of OSRM route")
    parser.add_argument("--center", default=None,
                        help="Track center (lat,lng). Default: Beijing Olympic Park area (39.99,116.39)")
    parser.add_argument("--lane", type=int, default=1, choices=range(1, 9),
                        help="Lane number 1-8 (default: 1, innermost)")
    parser.add_argument("--laps", type=int, default=1,
                        help="Number of laps (default: 1)")

    args = parser.parse_args()

    if args.track:
        # ── Track mode: generate parametric oval ──
        if args.center:
            try:
                center = parse_coord(args.center)
            except ValueError:
                print(f"Geocoding center: {args.center}...", file=sys.stderr)
                center = geocode(args.center)
        else:
            center = (39.99, 116.39)  # Beijing Olympic Park area

        print(f"Generating {args.laps}-lap track (lane {args.lane})", file=sys.stderr)
        print(f"  Center: ({center[0]:.4f}, {center[1]:.4f})", file=sys.stderr)
        print(f"  Speed: {args.speed:.1f} m/s ({args.speed * 3.6:.1f} km/h)", file=sys.stderr)
        print(f"  Profile: {args.profile}", file=sys.stderr)

        # Generate track geometry (~0.5m spacing)
        track_pts, total_dist = generate_track_waypoints(
            center_lat=center[0],
            center_lng=center[1],
            lane=args.lane,
            laps=args.laps,
            step_dist=0.5,
        )
        print(f"  Track: {len(track_pts)} points, {total_dist:.1f} m", file=sys.stderr)

        # Time-parameterize with racing profile
        lap_dist = 2 * TRACK_STRAIGHT_M + 2 * math.pi * (
            TRACK_RUNNING_RADIUS_M + (args.lane - 1) * TRACK_LANE_WIDTH_M
        )
        if args.profile == "racing":
            # Use the custom racing speed profile
            def speed_func(dist_m: float) -> float:
                return racing_speed(dist_m, total_dist, lap_dist, args.speed)

            time_pts = time_parameterize_custom(track_pts, speed_func)
        else:
            time_pts = time_parameterize(track_pts, args.speed, args.profile)

        total_time = time_pts[-1]["time_offset_s"] if time_pts else 0

        route_name = args.name or f"Track_Lane{args.lane}_{args.laps}lap"

        output = {
            "name": route_name,
            "mode": "running",
            "total_distance_m": round(total_dist, 1),
            "total_duration_s": round(total_time, 1),
            "waypoints": time_pts,
        }
    else:
        # ── OSRM mode: fetch route from map ──
        if not args.start or not args.end:
            parser.error("start and end locations are required (or use --track)")

        # Parse coordinates or geocode
        try:
            start = parse_coord(args.start)
        except ValueError:
            print(f"Geocoding start: {args.start}...", file=sys.stderr)
            start = geocode(args.start)

        try:
            end = parse_coord(args.end)
        except ValueError:
            print(f"Geocoding end: {args.end}...", file=sys.stderr)
            end = geocode(args.end)

        print(f"Route: ({start[0]:.4f}, {start[1]:.4f}) → ({end[0]:.4f}, {end[1]:.4f})", file=sys.stderr)
        print(f"Fetching from OSRM ({args.mode})...", file=sys.stderr)

        waypoints = fetch_osrm_route(start, end, args.mode)
        print(f"Got {len(waypoints)} waypoints, {waypoints[-1][2]:.0f} m", file=sys.stderr)

        time_pts = time_parameterize(waypoints, args.speed, args.profile)

        total_time = time_pts[-1]["time_offset_s"] if time_pts else 0

        route_name = args.name or f"{args.start}→{args.end}"

        output = {
            "name": route_name,
            "mode": args.mode,
            "total_distance_m": round(waypoints[-1][2], 1),
            "total_duration_s": round(total_time, 1),
            "waypoints": time_pts,
        }

    with open(args.output, "w") as f:
        json.dump(output, f, indent=2)

    print(f"\nOutput written to {args.output}", file=sys.stderr)
    print(f"  Distance: {output['total_distance_m']:.0f} m ({output['total_distance_m']/1000:.2f} km)")
    print(f"  Duration: {output['total_duration_s']:.0f} s ({output['total_duration_s']/60:.1f} min)")
    print(f"  Waypoints: {len(output['waypoints'])}")


if __name__ == "__main__":
    main()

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
from typing import List, Tuple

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
            dist_so_far += haversine((prev[1], prev[0]), (lat, lng))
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
                time_sec = result[-1]["time"] + seg_dist / avg_speed
            else:
                time_sec = result[-1]["time"]

        # Heading (bearing from previous point)
        if i == 0:
            heading = 0.0
        else:
            heading = bearing(
                (waypoints[i - 1][0], waypoints[i - 1][1]),
                (lat, lng),
            )

        # Step count (approximate)
        step_len = 0.7  # meters per step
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


def main():
    parser = argparse.ArgumentParser(description="RoboSandbox Motion Planner")
    parser.add_argument("start", help="Start location (lat,lng or place name)")
    parser.add_argument("end", help="End location (lat,lng or place name)")
    parser.add_argument("--mode", choices=["walking", "driving", "cycling"], default="walking")
    parser.add_argument("--speed", type=float, default=1.4, help="Speed in m/s (default: 1.4 ≈ 5 km/h)")
    parser.add_argument("--profile", choices=["constant", "trapezoidal", "sinusoidal"], default="constant")
    parser.add_argument("--output", "-o", default="route.json", help="Output JSON file")
    parser.add_argument("--name", default=None, help="Route name (default: start→end)")

    args = parser.parse_args()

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

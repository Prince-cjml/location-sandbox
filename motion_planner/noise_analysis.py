#!/usr/bin/env python3
"""
RoboSandbox — Noise Analysis & Visualization

Runs Monte Carlo simulations of the noise models on a reference path,
producing deviation envelopes and statistical metrics for the robotics class report.

Usage:
    python noise_analysis.py reference_path.json --runs 100 --output analysis.png
"""

import argparse
import json
import math
import sys
from typing import List, Tuple

import numpy as np
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt


def load_path(path: str) -> dict:
    with open(path) as f:
        return json.load(f)


def haversine(a: Tuple[float, float], b: Tuple[float, float]) -> float:
    R = 6_371_000.0
    dlat = math.radians(b[0] - a[0])
    dlng = math.radians(b[1] - a[1])
    sin_lat = math.sin(dlat / 2)
    sin_lng = math.sin(dlng / 2)
    A = sin_lat * sin_lat + math.cos(math.radians(a[0])) * math.cos(
        math.radians(b[0])
    ) * sin_lng * sin_lng
    A = max(0.0, min(1.0, A))  # clamp to avoid floating-point domain errors
    return R * 2 * math.atan2(math.sqrt(A), math.sqrt(1 - A))


def add_gps_noise(
    lat: float,
    lng: float,
    sigma_m: float = 5.0,
    ou_theta: float = 0.1,
    ou_sigma: float = 3.0,
    outlier_prob: float = 0.01,
    outlier_mag: float = 30.0,
    ou_state: Tuple[float, float] = (0.0, 0.0),
    dt: float = 1.0,
) -> Tuple[float, float, float, float, Tuple[float, float]]:
    """Add GPS noise. Returns (noisy_lat, noisy_lng, dev_m, step_m, new_ou_state)."""
    wx = np.random.normal(0, sigma_m)
    wy = np.random.normal(0, sigma_m)

    ou_x, ou_y = ou_state
    sqrt_dt = math.sqrt(dt)
    ou_x += -ou_theta * ou_x * dt + ou_sigma * sqrt_dt * np.random.normal()
    ou_y += -ou_theta * ou_y * dt + ou_sigma * sqrt_dt * np.random.normal()

    total_x = wx + ou_x
    total_y = wy + ou_y

    noisy_lat = lat + total_x / 111_320.0
    lat_rad = math.radians(lat)
    noisy_lng = lng + total_y / (111_320.0 * math.cos(lat_rad))

    # Outlier
    if np.random.random() < outlier_prob:
        angle = np.random.uniform(0, 2 * math.pi)
        jump_lat = outlier_mag * math.cos(angle) / 111_320.0
        jump_lng = outlier_mag * math.sin(angle) / (111_320.0 * math.cos(lat_rad))
        noisy_lat += jump_lat
        noisy_lng += jump_lng

    dev_m = haversine((lat, lng), (noisy_lat, noisy_lng))
    step_m = math.sqrt(total_x**2 + total_y**2)

    return noisy_lat, noisy_lng, dev_m, step_m, (ou_x, ou_y)


def monte_carlo_gps(
    waypoints: List[dict],
    n_runs: int = 100,
    sigma_m: float = 5.0,
) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """
    Run Monte Carlo on a path and return deviation statistics per waypoint.
    Returns (mean_deviation, std_deviation, max_deviation) arrays.
    """
    n = len(waypoints)
    deviations = np.zeros((n_runs, n))

    for run in range(n_runs):
        ou_state = (0.0, 0.0)
        for i, wp in enumerate(waypoints):
            # Subdivide large gaps into 1-second steps to avoid OU divergence
            if i == 0:
                dt = 1.0
            else:
                dt = wp["time_offset_s"] - waypoints[i - 1]["time_offset_s"]
            # Step the noise process in smaller increments for large gaps
            if dt > 2.0 and i > 0:
                n_steps = max(2, int(round(dt)))
                step_dt = dt / n_steps
                for _ in range(n_steps):
                    _, _, _, _, ou_state = add_gps_noise(
                        wp["lat"], wp["lng"], sigma_m=sigma_m, ou_state=ou_state, dt=step_dt
                    )
            # Apply noise at the waypoint
            _, _, dev_m, _, ou_state = add_gps_noise(
                wp["lat"], wp["lng"], sigma_m=sigma_m, ou_state=ou_state, dt=min(dt, 2.0)
            )
            deviations[run, i] = dev_m

    mean_dev = np.mean(deviations, axis=0)
    std_dev = np.std(deviations, axis=0)
    max_dev = np.max(deviations, axis=0)

    return mean_dev, std_dev, max_dev


def plot_analysis(
    path: dict,
    mean_dev: np.ndarray,
    std_dev: np.ndarray,
    max_dev: np.ndarray,
    sigma_m: float,
    output: str,
):
    """Generate an analysis figure with subplots."""
    waypoints = path["waypoints"]
    times = [wp["time_offset_s"] / 60 for wp in waypoints]  # minutes
    dist_km = path["total_distance_m"] / 1000

    fig, axes = plt.subplots(2, 2, figsize=(12, 8))
    fig.suptitle(
        f"GPS Noise Analysis: {path['name']}\n"
        f"σ = {sigma_m} m, Distance = {dist_km:.2f} km, "
        f"Duration = {path['total_duration_s']/60:.1f} min",
        fontsize=14,
    )

    # 1. Deviation envelope
    ax = axes[0, 0]
    ax.fill_between(
        times,
        (mean_dev - std_dev).clip(0),
        mean_dev + std_dev,
        alpha=0.3,
        label="±1σ",
    )
    ax.plot(times, mean_dev, "b-", label="Mean deviation")
    ax.plot(times, max_dev, "r--", label="Max deviation", alpha=0.7)
    ax.set_xlabel("Time (min)")
    ax.set_ylabel("Deviation (m)")
    ax.set_title("Position Deviation from Reference Path")
    ax.legend()
    ax.grid(True, alpha=0.3)

    # 2. Histogram of mean deviations
    ax = axes[0, 1]
    ax.hist(mean_dev, bins=30, alpha=0.7, edgecolor="black")
    ax.set_xlabel("Mean Deviation (m)")
    ax.set_ylabel("Frequency")
    ax.set_title(f"Mean: {mean_dev.mean():.1f} m, Max: {max_dev.max():.1f} m")
    ax.grid(True, alpha=0.3)

    # 3. Waypoint density plot
    ax = axes[1, 0]
    lats = [wp["lat"] for wp in waypoints]
    lngs = [wp["lng"] for wp in waypoints]
    ax.plot(lngs, lats, "b-", linewidth=2, label="Reference path")
    # Add a few noisy samples
    for _ in range(3):
        noisy_lats, noisy_lngs = [], []
        ou_state = (0.0, 0.0)
        for i, wp in enumerate(waypoints):
            if i == 0:
                dt = 1.0
            else:
                dt = wp["time_offset_s"] - waypoints[i - 1]["time_offset_s"]
            if dt > 2.0 and i > 0:
                n_steps = max(2, int(round(dt)))
                step_dt = dt / n_steps
                for _ in range(n_steps):
                    _, _, _, _, ou_state = add_gps_noise(
                        wp["lat"], wp["lng"], sigma_m=sigma_m, ou_state=ou_state, dt=step_dt
                    )
            nl, nln, _, _, ou_state = add_gps_noise(
                wp["lat"], wp["lng"], sigma_m=sigma_m, ou_state=ou_state, dt=min(dt, 2.0)
            )
            noisy_lats.append(nl)
            noisy_lngs.append(nln)
        ax.plot(noisy_lngs, noisy_lats, "r-", alpha=0.2, linewidth=1)
    ax.set_xlabel("Longitude")
    ax.set_ylabel("Latitude")
    ax.set_title("Reference Path + Noisy Samples")
    ax.legend()
    ax.set_aspect("equal", adjustable="datalim")

    # 4. CDF of deviations
    ax = axes[1, 1]
    all_devs = np.sort(mean_dev)
    cdf = np.arange(1, len(all_devs) + 1) / len(all_devs)
    ax.plot(all_devs, cdf, "b-", linewidth=2)
    ax.axhline(0.5, color="gray", linestyle="--", alpha=0.5)
    ax.axhline(0.95, color="gray", linestyle=":", alpha=0.5)
    median_dev = np.median(mean_dev)
    p95_dev = np.percentile(mean_dev, 95)
    ax.axvline(median_dev, color="orange", linestyle="--", alpha=0.7,
               label=f"Median: {median_dev:.1f} m")
    ax.axvline(p95_dev, color="red", linestyle=":", alpha=0.7,
               label=f"95th: {p95_dev:.1f} m")
    ax.set_xlabel("Deviation (m)")
    ax.set_ylabel("CDF")
    ax.set_title("Cumulative Distribution")
    ax.legend()
    ax.grid(True, alpha=0.3)

    plt.tight_layout()
    plt.savefig(output, dpi=150)
    print(f"Saved analysis plot: {output}")

    # Print summary statistics
    print("\n=== Noise Analysis Summary ===")
    print(f"  Mean deviation:  {mean_dev.mean():.1f} m")
    print(f"  Std deviation:   {mean_dev.std():.1f} m")
    print(f"  Median deviation:{np.median(mean_dev):.1f} m")
    print(f"  95th percentile: {np.percentile(mean_dev, 95):.1f} m")
    print(f"  Max deviation:   {max_dev.max():.1f} m")


def main():
    parser = argparse.ArgumentParser(
        description="RoboSandbox — Monte Carlo Noise Analysis"
    )
    parser.add_argument("path", help="Path to reference_path.json")
    parser.add_argument("--runs", type=int, default=100, help="MC runs (default: 100)")
    parser.add_argument(
        "--sigma", type=float, default=5.0, help="GPS σ in meters (default: 5.0)"
    )
    parser.add_argument(
        "--output", "-o", default="noise_analysis.png", help="Output plot file"
    )

    args = parser.parse_args()

    print(f"Loading path: {args.path}", file=sys.stderr)
    path = load_path(args.path)
    print(
        f"Path: {path['name']}, {len(path['waypoints'])} waypoints, "
        f"{path['total_distance_m']/1000:.2f} km",
        file=sys.stderr,
    )

    print(f"Running {args.runs} Monte Carlo simulations...", file=sys.stderr)
    mean_dev, std_dev, max_dev = monte_carlo_gps(
        path["waypoints"], n_runs=args.runs, sigma_m=args.sigma
    )

    plot_analysis(path, mean_dev, std_dev, max_dev, args.sigma, args.output)


if __name__ == "__main__":
    main()

package com.robosandbox.data

/**
 * Configurable noise model parameters.
 * Each field maps to a slider in the UI for real-time adjustment.
 */
data class NoiseConfig(
    // ── GPS noise ──
    // Realistic for open track with clear sky view: 1-3m typical.
    // On a 400m track (73m wide), noise >5m would put the runner off-track.
    val gpsPositionSigma: Float = 1.5f,           // m, standard deviation (was 5.0)
    val gpsOrtTheta: Float = 0.05f,               // OU mean-reversion rate (was 0.1 — slower drift)
    val gpsOrtSigma: Float = 0.5f,                // OU diffusion (was 3.0 — ~1/6th the drift)
    val gpsOutlierProb: Float = 0.001f,           // multipath probability (was 0.01 — rare in open)
    val gpsOutlierMagnitude: Float = 5.0f,        // m, jump size (was 30.0)
    val gpsAltitudeSigma: Float = 3.0f,           // m (was 10.0)

    // ── Accelerometer noise ──
    val accelBiasX: Float = 0.05f,                // m/s² (was 0.2)
    val accelBiasY: Float = 0.05f,
    val accelBiasZ: Float = 0.1f,                 // (was 0.3)
    val accelRandomWalkSigma: Float = 0.03f,      // m/s²/√Hz (was 0.1)
    val accelScaleErrorX: Float = 0.01f,          // fraction 1% (was 2%)
    val accelScaleErrorY: Float = 0.01f,
    val accelScaleErrorZ: Float = 0.015f,         // (was 3%)
    val accelCrossAxis: Float = 0.01f,            // fraction 1% (was 1.5%)

    // ── Gyroscope noise ──
    val gyroBiasX: Float = 0.1f,                  // °/s (was 0.3)
    val gyroBiasY: Float = 0.1f,
    val gyroBiasZ: Float = 0.05f,                 // (was 0.1)
    val gyroAngularRandomWalk: Float = 0.01f,     // °/√s (was 0.03)
    val gyroScaleError: Float = 0.01f,            // fraction 1% (was 2%)

    // ── Step counter noise ──
    val stepStrideLength: Float = 1.0f,           // m per step (~1 stride/sec at 1m/s walk)
    val stepJitterCv: Float = 0.05f,              // CV on interval (was 0.10 — half the jitter)
    val stepMissProb: Float = 0.02f,              // step miss probability (was 0.05)
    val stepFalsePositiveProb: Float = 0.005f     // spurious step at rest (was 0.01)
)

package com.robosandbox.data

/**
 * Configurable noise model parameters.
 * Each field maps to a slider in the UI for real-time adjustment.
 */
data class NoiseConfig(
    // ── GPS noise ──
    val gpsPositionSigma: Float = 5.0f,           // m, standard deviation
    val gpsOrtTheta: Float = 0.1f,                // Ornstein-Uhlenbeck mean-reversion rate
    val gpsOrtSigma: Float = 3.0f,                // OU diffusion coefficient
    val gpsOutlierProb: Float = 0.01f,            // probability of a multipath jump
    val gpsOutlierMagnitude: Float = 30.0f,       // m, jump size when outlier occurs
    val gpsAltitudeSigma: Float = 10.0f,          // m

    // ── Accelerometer noise ──
    val accelBiasX: Float = 0.2f,                 // m/s²
    val accelBiasY: Float = 0.2f,
    val accelBiasZ: Float = 0.3f,
    val accelRandomWalkSigma: Float = 0.1f,       // m/s²/√Hz
    val accelScaleErrorX: Float = 0.02f,          // fraction (2%)
    val accelScaleErrorY: Float = 0.02f,
    val accelScaleErrorZ: Float = 0.03f,
    val accelCrossAxis: Float = 0.015f,           // fraction (1.5%)

    // ── Gyroscope noise ──
    val gyroBiasX: Float = 0.3f,                  // °/s
    val gyroBiasY: Float = 0.3f,
    val gyroBiasZ: Float = 0.1f,
    val gyroAngularRandomWalk: Float = 0.03f,     // °/√s
    val gyroScaleError: Float = 0.02f,            // fraction

    // ── Step counter noise ──
    val stepStrideLength: Float = 0.7f,           // m per step
    val stepJitterCv: Float = 0.10f,              // coefficient of variation on interval
    val stepMissProb: Float = 0.05f,              // probability of dropping a step
    val stepFalsePositiveProb: Float = 0.01f      // spurious step at rest
)

package com.robosandbox.engine

import com.robosandbox.data.NoiseConfig
import com.robosandbox.data.Waypoint
import kotlin.math.*
import java.util.Random

/**
 * Noise model engine: adds realistic sensor noise to a reference path.
 *
 * Implements:
 *  - GPS: Gaussian noise + Ornstein-Uhlenbeck process + multipath outliers
 *  - Accelerometer: bias + scale error + cross-axis + random walk
 *  - Gyroscope: bias + angular random walk + scale error
 *  - Step counter: stride model + timing jitter + missed/spurious steps
 *
 * All noise models are configurable via [NoiseConfig].
 */
class NoiseModel(private val config: NoiseConfig) {

    private val rng = java.util.Random()

    // Ornstein-Uhlenbeck state (persistent across samples for auto-correlated noise)
    private var ouX: Double = 0.0
    private var ouY: Double = 0.0
    private var ouZ: Double = 0.0

    // Accelerometer bias random walk state
    private var accelBiasDriftX: Float = 0.0f
    private var accelBiasDriftY: Float = 0.0f
    private var accelBiasDriftZ: Float = 0.0f

    // Gyroscope bias random walk state
    private var gyroBiasDriftX: Float = 0.0f
    private var gyroBiasDriftY: Float = 0.0f
    private var gyroBiasDriftZ: Float = 0.0f

    // Step counter state
    private var accumulatedStepCount: Int = 0
    private var lastStepTime: Double = Double.NEGATIVE_INFINITY
    private var previousSpeed: Double = 0.0

    // ─────────────────────────────────────────────────────────
    // GPS noise
    // ─────────────────────────────────────────────────────────

    /**
     * Add GPS noise to a waypoint's position.
     * @param dtSec time since last sample (for OU step size)
     */
    fun addGpsNoise(wp: Waypoint, dtSec: Double): NoisyGpsReading {
        val (latNoise, lngNoise) = sampleGpsNoise2d(dtSec)

        // FIXED: latNoise/lngNoise are in meters; dividing by 111320 gives degrees directly.
        // No Math.toDegrees() needed — that would multiply by 57.3, amplifying noise 57×!
        val noisyLat = wp.latitude + latNoise / 111_320.0
        val latRad = Math.toRadians(wp.latitude)
        val noisyLng = wp.longitude + lngNoise / (111_320.0 * cos(latRad))

        val altNoise = rng.nextGaussian() * config.gpsAltitudeSigma
        val noisyAlt = wp.altitude + altNoise

        // Outlier check (jumpM / 111320 is already in degrees — no Math.toDegrees needed)
        val (finalLat, finalLng) = if (rng.nextFloat() < config.gpsOutlierProb) {
            val angle = rng.nextDouble() * 2 * PI
            val jumpM = config.gpsOutlierMagnitude.toDouble()
            val dLat = jumpM * cos(angle) / 111_320.0
            val dLng = jumpM * sin(angle) / (111_320.0 * cos(latRad))
            Pair(noisyLat + dLat, noisyLng + dLng)
        } else {
            Pair(noisyLat, noisyLng)
        }

        val hdop = 1.0 + abs(rng.nextGaussian()) * 0.5  // simulated HDOP

        return NoisyGpsReading(finalLat, finalLng, noisyAlt, hdop.toFloat())
    }

    private fun sampleGpsNoise2d(dtSec: Double): Pair<Double, Double> {
        // White noise component
        val wx = rng.nextGaussian() * config.gpsPositionSigma
        val wy = rng.nextGaussian() * config.gpsPositionSigma

        // Ornstein-Uhlenbeck (auto-correlated drift)
        val theta = config.gpsOrtTheta.toDouble()
        val sigma = config.gpsOrtSigma.toDouble()
        // Cap dt to prevent OU divergence when dt is unexpectedly large
        val safeDt = minOf(dtSec, 0.1)
        val sqrtDt = sqrt(safeDt)

        ouX += -theta * ouX * safeDt + sigma * sqrtDt * rng.nextGaussian()
        ouY += -theta * ouY * safeDt + sigma * sqrtDt * rng.nextGaussian()

        val totalX = wx + ouX
        val totalY = wy + ouY
        return Pair(totalX, totalY)
    }

    // ─────────────────────────────────────────────────────────
    // Accelerometer noise
    // ─────────────────────────────────────────────────────────

    /**
     * Generate a noisy accelerometer reading (3-axis, m/s²).
     * Base reading should be the ideal acceleration at the current state.
     */
    fun addAccelNoise(idealX: Float, idealY: Float, idealZ: Float, dtSec: Double): FloatArray {
        // Bias drift (slow random walk)
        val sqrtDt = sqrt(dtSec).toFloat()
        accelBiasDriftX += (rng.nextGaussian().toFloat() * 0.01f * sqrtDt)
        accelBiasDriftY += (rng.nextGaussian().toFloat() * 0.01f * sqrtDt)
        accelBiasDriftZ += (rng.nextGaussian().toFloat() * 0.01f * sqrtDt)

        val totalBiasX = config.accelBiasX + accelBiasDriftX
        val totalBiasY = config.accelBiasY + accelBiasDriftY
        val totalBiasZ = config.accelBiasZ + accelBiasDriftZ

        // Scale error
        val sx = 1.0f + config.accelScaleErrorX
        val sy = 1.0f + config.accelScaleErrorY
        val sz = 1.0f + config.accelScaleErrorZ

        // Cross-axis sensitivity
        val cross = config.accelCrossAxis
        val mx = idealX * sx + idealY * cross + idealZ * cross
        val my = idealX * cross + idealY * sy + idealZ * cross
        val mz = idealX * cross + idealY * cross + idealZ * sz

        // Velocity random walk (white noise)
        val rw = config.accelRandomWalkSigma / sqrtDt.coerceAtLeast(1e-6f)
        val nx = mx + totalBiasX + rng.nextGaussian().toFloat() * rw
        val ny = my + totalBiasY + rng.nextGaussian().toFloat() * rw
        val nz = mz + totalBiasZ + rng.nextGaussian().toFloat() * rw

        return floatArrayOf(nx, ny, nz)
    }

    // ─────────────────────────────────────────────────────────
    // Gyroscope noise
    // ─────────────────────────────────────────────────────────

    /**
     * Generate a noisy gyroscope reading (3-axis, rad/s).
     * Base reading should be the ideal angular velocity.
     */
    fun addGyroNoise(idealX: Float, idealY: Float, idealZ: Float, dtSec: Double): FloatArray {
        val sqrtDt = sqrt(dtSec).toFloat()

        // Bias drift
        gyroBiasDriftX += (rng.nextGaussian().toFloat() * 0.005f * sqrtDt)
        gyroBiasDriftY += (rng.nextGaussian().toFloat() * 0.005f * sqrtDt)
        gyroBiasDriftZ += (rng.nextGaussian().toFloat() * 0.005f * sqrtDt)

        val totalBiasX = config.gyroBiasX + gyroBiasDriftX
        val totalBiasY = config.gyroBiasY + gyroBiasDriftY
        val totalBiasZ = config.gyroBiasZ + gyroBiasDriftZ

        // Scale error
        val sx = 1.0f + config.gyroScaleError
        val sy = 1.0f + config.gyroScaleError
        val sz = 1.0f + config.gyroScaleError

        val mx = idealX * sx + totalBiasX
        val my = idealY * sy + totalBiasY
        val mz = idealZ * sz + totalBiasZ

        // Angular random walk
        val arw = config.gyroAngularRandomWalk / sqrtDt.coerceAtLeast(1e-6f)
        val nx = mx + rng.nextGaussian().toFloat() * arw
        val ny = my + rng.nextGaussian().toFloat() * arw
        val nz = mz + rng.nextGaussian().toFloat() * arw

        return floatArrayOf(nx, ny, nz)
    }

    // ─────────────────────────────────────────────────────────
    // Step counter noise
    // ─────────────────────────────────────────────────────────

    /**
     * Compute step count and step detector events for the current time.
     * @param speedMps current speed from reference path
     * @param dtSec time since last sample
     */
    fun computeSteps(speedMps: Double, dtSec: Double): StepResult {
        if (speedMps < 0.8) {
            // At rest: only false-positive steps
            var falseSteps = 0
            if (rng.nextFloat() < config.stepFalsePositiveProb) {
                falseSteps = 1
            }
            previousSpeed = speedMps
            return StepResult(
                stepCount = accumulatedStepCount + falseSteps,
                stepDetected = falseSteps > 0
            )
        }

        // Nominal step frequency
        val stepFreq = speedMps / config.stepStrideLength  // Hz
        if (stepFreq <= 0) {
            previousSpeed = speedMps
            return StepResult(accumulatedStepCount, false)
        }

        // Expected number of steps in this interval
        val expectedSteps = stepFreq * dtSec

        // Add timing jitter (Poisson-like with jitter)
        val jitteredSteps = expectedSteps * (1.0 + rng.nextGaussian() * config.stepJitterCv)

        // Missed steps
        val missed = if (rng.nextFloat() < config.stepMissProb) 1 else 0
        val actualSteps = max(0, (jitteredSteps + 0.5).toInt() - missed)

        // Speed change detection (smooth transition)
        val accel = (speedMps - previousSpeed) / dtSec.coerceAtLeast(0.1)
        // Steps feel more "jittery" during acceleration
        val accelJitter = abs(accel) * 0.05
        val finalSteps = max(0, actualSteps + (rng.nextGaussian() * accelJitter).toInt())

        accumulatedStepCount += finalSteps
        val detected = finalSteps > 0
        previousSpeed = speedMps

        return StepResult(accumulatedStepCount, detected)
    }

    /** Reset all persistent noise state (for route restart). */
    fun reset() {
        ouX = 0.0; ouY = 0.0; ouZ = 0.0
        accelBiasDriftX = 0f; accelBiasDriftY = 0f; accelBiasDriftZ = 0f
        gyroBiasDriftX = 0f; gyroBiasDriftY = 0f; gyroBiasDriftZ = 0f
        accumulatedStepCount = 0
        lastStepTime = Double.NEGATIVE_INFINITY
        previousSpeed = 0.0
    }

    // ─────────────────────────────────────────────────────────
    // Data classes
    // ─────────────────────────────────────────────────────────

    data class NoisyGpsReading(
        val latitude: Double,
        val longitude: Double,
        val altitude: Double,
        val hdop: Float
    )

    data class StepResult(
        val stepCount: Int,
        val stepDetected: Boolean
    )
}

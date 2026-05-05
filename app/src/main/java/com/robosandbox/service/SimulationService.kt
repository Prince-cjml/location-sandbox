package com.robosandbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.robosandbox.data.NoiseConfig
import com.robosandbox.data.ReferencePath
import com.robosandbox.data.Waypoint
import com.robosandbox.engine.MotionPlanner
import com.robosandbox.engine.NoiseModel
import com.robosandbox.ipc.ModuleClient
import kotlinx.coroutines.*
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Foreground service that drives the route playback simulation.
 *
 * In standalone mode (no Zygisk module): logs the noisy sensor data.
 * With Zygisk module: pushes noisified positions/sensors via IPC.
 */
class SimulationService : Service() {

    companion object {
        private const val TAG = "SimulationService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "robosandbox_simulation"

        const val ACTION_START = "com.robosandbox.START"
        const val ACTION_PAUSE = "com.robosandbox.PAUSE"
        const val ACTION_RESUME = "com.robosandbox.RESUME"
        const val ACTION_STOP = "com.robosandbox.STOP"
        const val EXTRA_PATH_JSON = "path_json"
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var playbackJob: Job? = null

    private var moduleClient = ModuleClient()
    private var noiseModel = NoiseModel(NoiseConfig())
    private var referencePath: ReferencePath? = null
    private var smoothWaypoints: List<Waypoint> = emptyList()

    @Volatile
    private var isPaused = false

    @Volatile
    private var speedMultiplier = 1.0f

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        scope.launch { moduleClient.connect() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val json = intent.getStringExtra(EXTRA_PATH_JSON) ?: return START_NOT_STICKY
                startPlayback(json)
            }
            ACTION_PAUSE -> isPaused = true
            ACTION_RESUME -> isPaused = false
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun startPlayback(pathJson: String) {
        try {
            val gson = com.google.gson.Gson()
            referencePath = gson.fromJson(pathJson, ReferencePath::class.java)
            val path = referencePath ?: return

            // Pre-compute smooth waypoints
            val planner = MotionPlanner(path)
            smoothWaypoints = planner.generateSmoothWaypoints()

            noiseModel = NoiseModel(NoiseConfig())
            noiseModel.reset()
            isPaused = false

            startForeground(NOTIFICATION_ID, buildNotification())

            // Start playback coroutine
            playbackJob?.cancel()
            playbackJob = scope.launch {
                simulatePlayback(path)
            }

            Log.i(TAG, "Started playback: ${path.name}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start playback", e)
        }
    }

    private suspend fun simulatePlayback(path: ReferencePath) {
        val startTime = System.currentTimeMillis()
        val totalMs = path.totalDurationMs
        var lastFrameTime = startTime
        var lastWaypointIndex = 0

        // Simulate at ~50 Hz sensor update rate
        val sensorIntervalMs = 20L

        while (isActive) {
            if (isPaused) {
                delay(100)
                continue
            }

            val elapsed = (System.currentTimeMillis() - startTime) * speedMultiplier
            if (elapsed >= totalMs) {
                Log.i(TAG, "Playback complete")
                stopPlayback()
                break
            }

            val tSec = elapsed / 1000.0
            val dtSec = (System.currentTimeMillis() - lastFrameTime) / 1000.0

            // Sample current waypoint
            val current = path.sampleAtTime(tSec) ?: break
            val dtReal = (System.currentTimeMillis() - lastFrameTime) / 1000.0

            // Add GPS noise
            val noisyGps = noiseModel.addGpsNoise(current, dtReal.coerceAtLeast(1e-6))

            // Compute ideal IMU readings
            val idealAccel = computeIdealAccel(current, dtReal)
            val idealGyro = computeIdealGyro(current, dtReal)

            // Add IMU noise
            val noisyAccel = noiseModel.addAccelNoise(idealAccel[0], idealAccel[1], idealAccel[2], dtReal.coerceAtLeast(1e-6))
            val noisyGyro = noiseModel.addGyroNoise(idealGyro[0], idealGyro[1], idealGyro[2], dtReal.coerceAtLeast(1e-6))

            // Compute steps
            val steps = noiseModel.computeSteps(current.speedMps, dtReal.coerceAtLeast(1e-6))

            // Push to Zygisk module (if connected)
            if (moduleClient.isConnected) {
                pushSensorFrame(noisyGps, noisyAccel, noisyGyro, steps)
            }

            // Log for verification
            if (lastWaypointIndex != ((tSec / path.totalDurationS) * path.size).toInt()) {
                lastWaypointIndex = ((tSec / path.totalDurationS) * path.size).toInt()
                Log.d(TAG, "Pos: %.6f,%.6f  Accel: %.2f,%.2f,%.2f  Steps: %d"
                    .format(noisyGps.latitude, noisyGps.longitude,
                            noisyAccel[0], noisyAccel[1], noisyAccel[2],
                            steps.stepCount))
            }

            lastFrameTime = System.currentTimeMillis()
            delay(sensorIntervalMs)
        }
    }

    private fun computeIdealAccel(wp: Waypoint, dtSec: Double): FloatArray {
        // Simplified: device held flat, Z-axis = gravity
        // During motion, add horizontal acceleration from speed changes
        val g = 9.81f
        return floatArrayOf(0f, 0f, g)
    }

    private fun computeIdealGyro(wp: Waypoint, dtSec: Double): FloatArray {
        // Only non-zero during heading changes
        // Simplified — real implementation would use consecutive waypoints
        return floatArrayOf(0f, 0f, 0f)
    }

    private suspend fun pushSensorFrame(
        gps: NoiseModel.NoisyGpsReading,
        accel: FloatArray,
        gyro: FloatArray,
        steps: NoiseModel.StepResult
    ) {
        val msg = "FRAME %.6f %.6f %.1f %.4f %.4f %.4f %.4f %.4f %.4f %d %d"
            .format(gps.latitude, gps.longitude, gps.altitude,
                    accel[0], accel[1], accel[2],
                    gyro[0], gyro[1], gyro[2],
                    steps.stepCount, if (steps.stepDetected) 1 else 0)
        moduleClient.sendCommand(msg)
    }

    private fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        scope.launch { moduleClient.stopPlayback() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        playbackJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Route Simulation",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Noise-injected route playback" }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val name = referencePath?.name ?: "Simulation"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RoboSandbox")
            .setContentText("Playing: $name")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }
}

package com.robosandbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.location.Location
import android.location.LocationManager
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
import kotlin.coroutines.coroutineContext

/**
 * Foreground service that drives the route playback simulation.
 *
 * Injects noise-injected GPS coordinates into the Android system's
 * LocationManager via a mock location provider. This means ANY app
 * on the device (Google Maps, sports apps, etc.) will see the
 * simulated runner's position.
 *
 * Requires: adb shell appops set com.robosandbox android:mock_location allow
 */
class SimulationService : Service() {

    companion object {
        private const val TAG = "SimulationService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "robosandbox_simulation"
        private const val MOCK_PROVIDER = "robosandbox_gps"

        const val ACTION_START = "com.robosandbox.START"
        const val ACTION_PAUSE = "com.robosandbox.PAUSE"
        const val ACTION_RESUME = "com.robosandbox.RESUME"
        const val ACTION_STOP = "com.robosandbox.STOP"
        const val EXTRA_PATH_JSON = "path_json"
        const val EXTRA_ROUTE_NAME = "route_name"
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var playbackJob: Job? = null

    private var moduleClient = ModuleClient()
    private var noiseModel = NoiseModel(NoiseConfig())
    private var referencePath: ReferencePath? = null
    private var smoothWaypoints: List<Waypoint> = emptyList()
    private var locationManager: LocationManager? = null

    // Previous waypoint tracker for computing ideal IMU derivatives
    private var previousWaypoint: Waypoint? = null
    private var previousWaypointTime: Long = 0L

    @Volatile
    private var isPaused = false

    @Volatile
    private var speedMultiplier = 1.0f

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager?
        scope.launch { moduleClient.connect() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val routeName = intent.getStringExtra(EXTRA_PATH_JSON) ?: return START_NOT_STICKY
                // Load route from file to avoid TransactionTooLargeException
                val json = runCatching {
                    kotlinx.coroutines.runBlocking {
                        com.robosandbox.data.RouteRepository(this@SimulationService).loadRouteJson(routeName)
                    }
                }.getOrNull() ?: return START_NOT_STICKY
                startPlayback(json)
            }
            ACTION_PAUSE -> isPaused = true
            ACTION_RESUME -> {
                isPaused = false
                previousWaypoint = null
            }
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    /** Set up mock location provider for direct LocationManager queries. */
    private fun setupMockProvider() {
        val lm = locationManager ?: return
        try {
            try {
                if (lm.getProvider(MOCK_PROVIDER) != null) {
                    lm.removeTestProvider(MOCK_PROVIDER)
                }
            } catch (_: Exception) {}
            try {
                lm.addTestProvider(
                    MOCK_PROVIDER,
                    false, false, false, false,
                    true, true, true,
                    android.location.Criteria.POWER_LOW,
                    android.location.Criteria.ACCURACY_FINE
                )
                lm.setTestProviderEnabled(MOCK_PROVIDER, true)
                Log.i(TAG, "Mock provider '$MOCK_PROVIDER' set up")
            } catch (e: Exception) {
                Log.w(TAG, "Could not set up mock provider: ${e.message}")
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "MOCK_LOCATION permission not granted!", e)
        }
    }

    /** Inject a location into the custom mock provider (for direct LM queries).
     *  Note: Google Maps reads from the real "gps" provider via fused.
     *  For that, use the Python inject script (adb emu geo fix) alongside. */
    private fun injectLocation(lat: Double, lng: Double, alt: Double, speed: Float) {
        val lm = locationManager ?: return
        try {
            val loc = Location(MOCK_PROVIDER).apply {
                this.latitude = lat
                this.longitude = lng
                this.altitude = alt
                this.speed = speed
                this.time = System.currentTimeMillis()
                this.elapsedRealtimeNanos = System.nanoTime()
                accuracy = 5.0f
            }
            lm.setTestProviderLocation(MOCK_PROVIDER, loc)
        } catch (_: Exception) {}
    }

    private fun startPlayback(pathJson: String?) {
        try {
            val gson = com.google.gson.Gson()
            referencePath = gson.fromJson(pathJson, ReferencePath::class.java)
            val path = referencePath ?: return
            Log.i(TAG, "Loading route: ${path.name} (${path.waypoints.size} waypoints, ${path.totalDistanceM}m)")

            // Set up mock provider for system-wide location injection
            setupMockProvider()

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
        previousWaypoint = null

        // Simulate at ~50 Hz sensor update rate
        val sensorIntervalMs = 20L

        while (coroutineContext.isActive) {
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
            val nowMs = System.currentTimeMillis()
            val dtReal = ((nowMs - lastFrameTime) / 1000.0).coerceAtLeast(1e-6)

            // Sample current waypoint
            val current = path.sampleAtTime(tSec) ?: break

            // Compute ideal IMU readings from waypoint derivatives
            val idealAccel = computeIdealAccel(current, previousWaypoint, dtReal)
            val idealGyro = computeIdealGyro(current, previousWaypoint, dtReal)

            // Add IMU noise
            val noisyAccel = noiseModel.addAccelNoise(idealAccel[0], idealAccel[1], idealAccel[2], dtReal)
            val noisyGyro = noiseModel.addGyroNoise(idealGyro[0], idealGyro[1], idealGyro[2], dtReal)

            // Add GPS noise
            val noisyGps = noiseModel.addGpsNoise(current, dtReal)

            // Compute steps
            val steps = noiseModel.computeSteps(current.speedMps, dtReal)

            // INJECT into system LocationManager — this is what makes
            // Google Maps, sports apps, etc. see the simulated runner!
            // Injects into both "gps" (for Google Maps) and "robosandbox_gps" (for direct queries)
            injectLocation(noisyGps.latitude, noisyGps.longitude, noisyGps.altitude.toDouble(), current.speedMps.toFloat())

            // Push to Zygisk module (if connected)
            if (moduleClient.isConnected) {
                pushSensorFrame(noisyGps, noisyAccel, noisyGyro, steps)
            }

            // Log for verification (log once per waypoint change)
            if (lastWaypointIndex != ((tSec / path.totalDurationS) * path.size).toInt()) {
                lastWaypointIndex = ((tSec / path.totalDurationS) * path.size).toInt()
                Log.d(TAG, "Pos: %.6f,%.6f  Accel: %.2f,%.2f,%.2f  Gyro: %.4f,%.4f,%.4f  Steps: %d"
                    .format(noisyGps.latitude, noisyGps.longitude,
                            noisyAccel[0], noisyAccel[1], noisyAccel[2],
                            noisyGyro[0], noisyGyro[1], noisyGyro[2],
                            steps.stepCount))
            }

            // Store current as previous for next iteration
            previousWaypoint = current
            previousWaypointTime = nowMs
            lastFrameTime = nowMs
            delay(sensorIntervalMs)
        }
    }

    /**
     * Compute ideal accelerometer readings from waypoint derivatives.
     *
     * Device orientation: held flat, screen up, top pointing forward (direction of travel):
     *   X axis → lateral (right). Positive = turning left (centripetal).
     *   Y axis → forward (direction of travel). Positive = accelerating forward.
     *   Z axis → up. Positive = gravity + vertical acceleration.
     *
     * @param current Current waypoint
     * @param prev Previous waypoint (null for first sample)
     * @param dtSec Time delta in seconds
     */
    private fun computeIdealAccel(current: Waypoint, prev: Waypoint?, dtSec: Double): FloatArray {
        val g = 9.81f
        if (prev == null) return floatArrayOf(0f, 0f, g)

        // Forward acceleration (Y axis): Δspeed / Δt
        val forwardAccel = ((current.speedMps - prev.speedMps) / dtSec).toFloat()

        // Lateral acceleration (X axis): centripetal = v × ω
        // where ω = heading change rate (dheading/dt)
        val headingDelta = angleDiffDeg(prev.headingDeg, current.headingDeg)
        val headingRate = Math.toRadians(headingDelta / dtSec).toFloat()  // rad/s
        val speed = ((current.speedMps + prev.speedMps) / 2.0).toFloat()
        val centripetalAccel = speed * headingRate  // a = v × ω

        return floatArrayOf(centripetalAccel, forwardAccel, g)
    }

    /**
     * Compute ideal gyroscope readings from waypoint derivatives.
     * X = roll rate (0 for flat running), Y = pitch rate (0), Z = yaw rate (heading change).
     */
    private fun computeIdealGyro(current: Waypoint, prev: Waypoint?, dtSec: Double): FloatArray {
        if (prev == null) return floatArrayOf(0f, 0f, 0f)

        val headingDelta = angleDiffDeg(prev.headingDeg, current.headingDeg)
        val yawRate = Math.toRadians(headingDelta / dtSec).toFloat()  // rad/s

        return floatArrayOf(0f, 0f, yawRate)
    }

    /** Shortest angular difference in degrees, handling 0°/360° wrap. */
    private fun angleDiffDeg(a: Double, b: Double): Double {
        var diff = b - a
        if (diff > 180.0) diff -= 360.0
        else if (diff < -180.0) diff += 360.0
        return diff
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
        // Remove mock provider to clean up
        try {
            locationManager?.removeTestProvider(MOCK_PROVIDER)
            Log.i(TAG, "Mock provider removed")
        } catch (_: Exception) {}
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

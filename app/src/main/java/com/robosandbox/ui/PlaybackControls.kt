package com.robosandbox.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.robosandbox.data.NoiseConfig
import com.robosandbox.data.ReferencePath
import com.robosandbox.data.RouteRepository
import com.robosandbox.engine.MotionPlanner
import com.robosandbox.engine.NoiseModel
import com.robosandbox.service.SimulationService
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackControls(routeName: String) {
    val context = LocalContext.current
    val repository = remember { RouteRepository(context) }
    var referencePath by remember { mutableStateOf<ReferencePath?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var speedMultiplier by remember { mutableFloatStateOf(1.0f) }

    // Noise config with sliders
    var gpsSigma by remember { mutableFloatStateOf(5.0f) }
    var accelBias by remember { mutableFloatStateOf(0.2f) }
    var gyroBias by remember { mutableFloatStateOf(0.3f) }
    var stepJitter by remember { mutableFloatStateOf(0.10f) }

    val scope = rememberCoroutineScope()
    val gson = remember { Gson() }

    LaunchedEffect(routeName) {
        val result = repository.loadRoute(routeName)
        referencePath = result.getOrNull()
        isLoading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(routeName) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
    ) { padding ->
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        val path = referencePath
        if (path == null) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("Failed to load route", color = MaterialTheme.colorScheme.error)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Route summary
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Distance: ${"%.2f".format(path.totalDistanceM / 1000)} km",
                            style = MaterialTheme.typography.bodyLarge)
                        Text("Duration: ${"%.0f".format(path.totalDurationS / 60)} min",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("Waypoints: ${path.size}",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Path visualization placeholder
            item {
                PathVisualizer(
                    referencePath = path,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(250.dp)
                )
            }

            // Playback controls
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    Button(onClick = {
                        if (isPlaying) {
                            context.stopService(Intent(context, SimulationService::class.java))
                            isPlaying = false
                        } else {
                            val config = NoiseConfig(
                                gpsPositionSigma = gpsSigma,
                                accelBiasX = accelBias,
                                accelBiasY = accelBias,
                                accelBiasZ = accelBias * 1.5f,
                                gyroBiasX = gyroBias,
                                gyroBiasY = gyroBias,
                                stepJitterCv = stepJitter
                            )
                            val intent = Intent(context, SimulationService::class.java).apply {
                                action = SimulationService.ACTION_START
                                putExtra(SimulationService.EXTRA_PATH_JSON, gson.toJson(path))
                            }
                            context.startForegroundService(intent)
                            isPlaying = true
                        }
                    }) {
                        Text(if (isPlaying) "Stop" else "Start")
                    }

                    // Speed slider
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Speed: ${"%.1f".format(speedMultiplier)}×",
                            style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = speedMultiplier,
                            onValueChange = { speedMultiplier = it },
                            valueRange = 0.5f..10.0f,
                            modifier = Modifier.width(120.dp)
                        )
                    }
                }
            }

            // Noise parameter sliders
            item {
                Text("Noise Parameters", style = MaterialTheme.typography.titleSmall)
            }

            item { NoiseSlider("GPS σ (m)", gpsSigma, 0f..20f) { gpsSigma = it } }
            item { NoiseSlider("Accel Bias (m/s²)", accelBias, 0f..1f) { accelBias = it } }
            item { NoiseSlider("Gyro Bias (°/s)", gyroBias, 0f..2f) { gyroBias = it } }
            item { NoiseSlider("Step Jitter (CV)", stepJitter, 0f..0.5f) { stepJitter = it } }

            // Status panel (active during playback)
            if (isPlaying) {
                item {
                    StatusPanel(
                        referencePath = path,
                        noiseModel = remember {
                            NoiseModel(NoiseConfig(
                                gpsPositionSigma = gpsSigma,
                                accelBiasX = accelBias,
                                gyroBiasX = gyroBias,
                                stepJitterCv = stepJitter
                            ))
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun NoiseSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.width(140.dp), style = MaterialTheme.typography.bodySmall)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f)
        )
        Text("%.2f".format(value), modifier = Modifier.width(48.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

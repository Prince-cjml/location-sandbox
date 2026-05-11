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
import androidx.compose.runtime.mutableIntStateOf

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
    var gpsSigma by remember { mutableFloatStateOf(1.5f) }
    var accelBias by remember { mutableFloatStateOf(0.05f) }
    var gyroBias by remember { mutableFloatStateOf(0.1f) }
    var stepJitter by remember { mutableFloatStateOf(0.05f) }
    var strideLength by remember { mutableFloatStateOf(1.0f) }

    // Laps selector: derive base route and current lap count
    val baseRoute = routeName
        .replace("_10lap", "").replace("_5lap", "").replace("_2lap", "").replace("_1lap", "")
        .replace("_lap", "")
    val initialLaps = when {
        routeName.contains("10lap") -> 10
        routeName.contains("5lap") -> 5
        routeName.contains("2lap") -> 2
        else -> 1
    }
    var selectedLaps by remember { mutableIntStateOf(initialLaps) }

    val scope = rememberCoroutineScope()
    val gson = remember { Gson() }

    // Load route — reload when lap count changes
    fun loadRoute(laps: Int) {
        scope.launch {
            isLoading = true
            val lapSuffix = if (laps == 1) "" else "${laps}lap"
            val fullName = baseRoute + lapSuffix
            val result = repository.loadRoute(fullName)
            referencePath = result.getOrNull()
            isLoading = false
        }
    }

    LaunchedEffect(routeName) {
        loadRoute(initialLaps)
    }

    // Lap options with their distances
    val lapOptions = listOf(1, 2, 5, 10)
    val lapDistances = mapOf(1 to "400m", 2 to "800m", 5 to "2km", 10 to "4km")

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
            // Route summary with lap selector
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("北京大学五四体育场",
                            style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Distance: ${"%.2f".format(path.totalDistanceM / 1000)} km  •  ${"%.0f".format(path.totalDurationS / 60)} min  •  ${path.totalDistanceM.toInt()}m",
                            style = MaterialTheme.typography.bodySmall)
                        Text("Speed: 4.0 m/s (14.4 km/h)  •  ${path.size} waypoints",
                            style = MaterialTheme.typography.bodySmall)

                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Laps:", style = MaterialTheme.typography.bodySmall)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            lapOptions.forEach { laps ->
                                FilterChip(
                                    selected = selectedLaps == laps,
                                    onClick = {
                                        selectedLaps = laps
                                        loadRoute(laps)
                                    },
                                    label = {
                                        Text("${laps}x (${
                                            lapDistances[laps] ?: "${laps*400}m"
                                        })", style = MaterialTheme.typography.labelSmall)
                                    }
                                )
                            }
                        }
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
                            val intent = Intent(context, SimulationService::class.java).apply {
                                action = SimulationService.ACTION_START
                                putExtra(SimulationService.EXTRA_PATH_JSON, routeName)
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
            item { NoiseSlider("Stride (m)", strideLength, 0.5f..2.0f) { strideLength = it } }

            // Runner info
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        val stride = strideLength
                        val speed = path.totalDistanceM / path.totalDurationS  // average speed from route
                        val cadence = (speed / stride * 60).toInt()
                        val paceMin = (1000.0 / speed / 60).toInt()
                        val paceSec = ((1000.0 / speed) % 60).toInt()
                        Text("Runner Stats",
                            style = MaterialTheme.typography.labelLarge)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Avg speed: ${"%.1f".format(speed)} m/s (${(speed*3.6).toInt()} km/h)  Pace: ${paceMin}:${"%02d".format(paceSec)} /km",
                            style = MaterialTheme.typography.bodySmall)
                        Text("Stride: ${"%.2f".format(stride)} m  •  Cadence: $cadence steps/min",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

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
                                stepJitterCv = stepJitter,
                                stepStrideLength = strideLength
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

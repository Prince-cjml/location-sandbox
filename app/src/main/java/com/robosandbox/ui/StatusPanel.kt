package com.robosandbox.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.robosandbox.data.ReferencePath
import com.robosandbox.data.Waypoint
import com.robosandbox.engine.MotionPlanner
import com.robosandbox.engine.NoiseModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Real-time status panel showing current noisy position, speed, steps,
 * and deviation from the reference path.
 */
@Composable
fun StatusPanel(
    referencePath: ReferencePath,
    noiseModel: NoiseModel
) {
    var currentWaypoint by remember { mutableStateOf(referencePath.waypoints.firstOrNull()) }
    var noisyPosition by remember { mutableStateOf("—") }
    var deviation by remember { mutableFloatStateOf(0f) }
    var stepCount by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(0f) }

    // Simulate live updates (in production, read from Zygisk module or service)
    LaunchedEffect(Unit) {
        var index = 0
        while (isActive) {
            val pts = referencePath.waypoints
            if (pts.isEmpty()) break

            index = (index + 1) % pts.size
            val wp = pts[index]
            currentWaypoint = wp

            val noisy = noiseModel.addGpsNoise(wp, 0.05)
            noisyPosition = "%.6f, %.6f".format(noisy.latitude, noisy.longitude)

            // Deviation from reference
            val ref = MotionPlanner.haversineMeters(wp, Waypoint(
                noisy.latitude, noisy.longitude, 0.0, 0.0, 0.0, 0.0, 0
            ))
            deviation = ref.toFloat()

            val steps = noiseModel.computeSteps(wp.speedMps, 0.05)
            stepCount = steps.stepCount
            speed = wp.speedMps.toFloat()

            delay(200)
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Status", style = MaterialTheme.typography.titleSmall)
            MetricRow("Position", noisyPosition)
            MetricRow("Speed", "%.2f m/s".format(speed))
            MetricRow("Deviation", "%.1f m".format(deviation))
            MetricRow("Steps", stepCount.toString())

            LinearProgressIndicator(
                progress = { (currentWaypoint?.timeOffsetSec?.div(referencePath.totalDurationS))?.toFloat() ?: 0f },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

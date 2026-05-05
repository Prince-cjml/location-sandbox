package com.robosandbox.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import com.robosandbox.data.ReferencePath
import com.robosandbox.data.Waypoint

/**
 * Canvas-based path visualizer.
 * Draws the reference path and (during playback) the noisy sensor trace.
 */
@Composable
fun PathVisualizer(
    referencePath: ReferencePath,
    noisyTrace: List<Waypoint>? = null,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val pts = referencePath.waypoints
        if (pts.size < 2) return@Canvas

        // Compute bounding box
        val minLat = pts.minOf { it.latitude }
        val maxLat = pts.maxOf { it.latitude }
        val minLng = pts.minOf { it.longitude }
        val maxLng = pts.maxOf { it.longitude }

        val latRange = (maxLat - minLat).coerceAtLeast(1e-6)
        val lngRange = (maxLng - minLng).coerceAtLeast(1e-6)
        val margin = 0.05f

        fun mapLat(lat: Double) =
            ((lat - minLat) / latRange * (1 - 2 * margin) + margin) * size.height.toDouble()
        fun mapLng(lng: Double) =
            ((lng - minLng) / lngRange * (1 - 2 * margin) + margin) * size.width.toDouble()

        // Draw reference path
        val refPath = Path().apply {
            moveTo(mapLng(pts.first().longitude).toFloat(), mapLat(pts.first().latitude).toFloat())
            for (i in 1 until pts.size) {
                lineTo(mapLng(pts[i].longitude).toFloat(), mapLat(pts[i].latitude).toFloat())
            }
        }
        drawPath(refPath, color = Color(0xFF2196F3), style = Stroke(width = 3f))

        // Draw start/end markers
        drawCircle(Color(0xFF4CAF50), radius = 8f,
            center = Offset(mapLng(pts.first().longitude).toFloat(), mapLat(pts.first().latitude).toFloat()))
        drawCircle(Color(0xFFF44336), radius = 8f,
            center = Offset(mapLng(pts.last().longitude).toFloat(), mapLat(pts.last().latitude).toFloat()))

        // Draw noisy trace if available
        if (noisyTrace != null && noisyTrace.size >= 2) {
            val noisyPath = Path().apply {
                moveTo(mapLng(noisyTrace.first().longitude).toFloat(),
                    mapLat(noisyTrace.first().latitude).toFloat())
                for (i in 1 until noisyTrace.size) {
                    lineTo(mapLng(noisyTrace[i].longitude).toFloat(),
                        mapLat(noisyTrace[i].latitude).toFloat())
                }
            }
            drawPath(noisyPath, color = Color(0xFFFF9800).copy(alpha = 0.6f), style = Stroke(width = 2f))
        }
    }
}

package com.robosandbox.engine

import com.robosandbox.data.ReferencePath
import com.robosandbox.data.Waypoint
import kotlin.math.*

/**
 * Motion planning engine: cubic Hermite spline interpolation over
 * a reference path, producing smooth waypoints at a configurable rate.
 */
class MotionPlanner(private val path: ReferencePath) {

    /** Maximum gap between consecutive waypoints before we subdivide. */
    var maxSegmentDurationMs: Double = 100.0  // 10 Hz default

    /**
     * Generate smooth intermediate waypoints by cubic Hermite spline
     * interpolation over the original reference path.
     */
    fun generateSmoothWaypoints(): List<Waypoint> {
        if (path.waypoints.size < 2) return path.waypoints

        val result = mutableListOf<Waypoint>()
        result.add(path.waypoints.first())

        for (i in 0 until path.waypoints.size - 1) {
            val a = path.waypoints[i]
            val b = path.waypoints[i + 1]
            val dt = b.timeOffsetSec - a.timeOffsetSec
            val n = max(1, (dt * 1000.0 / maxSegmentDurationMs).toInt())

            // Tangents for Hermite spline (Catmull-Rom style)
            val m0 = tangentAt(i)
            val m1 = tangentAt(i + 1)

            for (j in 1 until n) {
                val t = j.toDouble() / n
                val waypoint = hermiteInterpolate(a, b, m0, m1, t)
                result.add(waypoint)
            }
        }
        return result
    }

    /**
     * Compute the tangent at index i using centered finite differences,
     * clamped at the boundaries.
     */
    private fun tangentAt(i: Int): Tangent {
        val pts = path.waypoints
        val prev = if (i > 0) pts[i - 1] else pts[i]
        val next = if (i < pts.size - 1) pts[i + 1] else pts[i]

        val dt = next.timeOffsetSec - prev.timeOffsetSec
        if (dt <= 0.0) return Tangent(0.0, 0.0, 0.0, 0.0)

        return Tangent(
            dlat = (next.latitude - prev.latitude) / dt,
            dlng = (next.longitude - prev.longitude) / dt,
            dalt = (next.altitude - prev.altitude) / dt,
            dheading = angleDiff(next.headingDeg, prev.headingDeg) / dt
        )
    }

    /** Cubic Hermite basis functions for t in [0, 1]. */
    private fun hermiteInterpolate(
        a: Waypoint, b: Waypoint,
        m0: Tangent, m1: Tangent,
        t: Double
    ): Waypoint {
        val t2 = t * t
        val t3 = t2 * t

        // Hermite basis
        val h00 = 2 * t3 - 3 * t2 + 1
        val h10 = t3 - 2 * t2 + t
        val h01 = -2 * t3 + 3 * t2
        val h11 = t3 - t2

        val dt = b.timeOffsetSec - a.timeOffsetSec

        val lat = h00 * a.latitude + h10 * dt * m0.dlat + h01 * b.latitude + h11 * dt * m1.dlat
        val lng = h00 * a.longitude + h10 * dt * m0.dlng + h01 * b.longitude + h11 * dt * m1.dlng
        val alt = h00 * a.altitude + h10 * dt * m0.dalt + h01 * b.altitude + h11 * dt * m1.dalt
        val heading = hermiteAngle(a.headingDeg, b.headingDeg, m0.dheading, m1.dheading, h00, h10, h01, h11, dt)
        val time = a.timeOffsetSec + t * dt

        // Linear speed interpolation (adequate for our use case)
        val speed = a.speedMps + (b.speedMps - a.speedMps) * t
        val steps = a.stepCount + ((b.stepCount - a.stepCount) * t).toInt()

        return Waypoint(lat, lng, alt, time, speed, heading, steps)
    }

    private fun hermiteAngle(
        a: Double, b: Double, m0: Double, m1: Double,
        h00: Double, h10: Double, h01: Double, h11: Double, dt: Double
    ): Double {
        val aRad = Math.toRadians(a)
        val bRad = Math.toRadians(b)
        // Interpolate on the shortest arc
        var diff = bRad - aRad
        if (diff > PI) diff -= 2 * PI
        else if (diff < -PI) diff += 2 * PI

        val v = h00 * aRad + h10 * dt * m0 + h01 * (aRad + diff) + h11 * dt * m1
        var deg = Math.toDegrees(v)
        deg = ((deg % 360.0) + 360.0) % 360.0
        return deg
    }

    data class Tangent(val dlat: Double, val dlng: Double, val dalt: Double, val dheading: Double)

    companion object {
        /** Haversine distance between two waypoints in meters. */
        fun haversineMeters(a: Waypoint, b: Waypoint): Double {
            val R = 6_371_000.0
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLng = Math.toRadians(b.longitude - a.longitude)
            val sinLat = sin(dLat / 2)
            val sinLng = sin(dLng / 2)
            val A = sinLat * sinLat + cos(Math.toRadians(a.latitude)) *
                    cos(Math.toRadians(b.latitude)) * sinLng * sinLng
            return R * 2 * atan2(sqrt(A), sqrt(1 - A))
        }

        /** Shortest angular difference (degrees). */
        fun angleDiff(aDeg: Double, bDeg: Double): Double {
            var d = bDeg - aDeg
            if (d > 180.0) d -= 360.0
            if (d < -180.0) d += 360.0
            return d
        }
    }
}

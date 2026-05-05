package com.robosandbox.data

import com.google.gson.annotations.SerializedName

/**
 * A single waypoint along a reference path.
 * All fields are pre-computed by the Python motion planner.
 */
data class Waypoint(
    @SerializedName("lat") val latitude: Double,
    @SerializedName("lng") val longitude: Double,
    @SerializedName("alt") val altitude: Double = 0.0,
    @SerializedName("t") val timeOffsetSec: Double,       // seconds from start
    @SerializedName("speed") val speedMps: Double,         // instantaneous speed (m/s)
    @SerializedName("heading") val headingDeg: Double,     // bearing in degrees
    @SerializedName("step_count") val stepCount: Int = 0   // cumulative steps at this point
)

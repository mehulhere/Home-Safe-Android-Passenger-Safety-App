package com.routeguard.app.ui

import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.data.ActiveTripEntity
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal fun ActiveTripEntity.mapPosition(): GeoPoint? {
    if (gpsDegraded || state == "TrackingFailure") return null
    val lat = latestLatitude?.takeIf { it in -90.0..90.0 } ?: return null
    val lon = latestLongitude?.takeIf { it in -180.0..180.0 } ?: return null
    return GeoPoint(lat, lon)
}

// A bounded display history, scoped to one visible trip. The tracking service
// remains the only authority for off-route decisions and alert escalation.
internal data class TripMapTrace(
    val position: GeoPoint? = null,
    val bearing: Float? = null,
    val deviation: List<GeoPoint> = emptyList(),
) {
    fun advance(point: GeoPoint?, offRoute: Boolean): TripMapTrace {
        if (point == null) return TripMapTrace()
        if (point == position) return if (offRoute || deviation.isEmpty()) this else copy(deviation = emptyList())
        val trail = when {
            !offRoute -> emptyList()
            deviation.isEmpty() -> listOfNotNull(position, point)
            else -> (deviation + point).takeLast(90)
        }
        val direction = if (position == null || RouteGeometry.haversineMetres(position, point) < 5.0) {
            bearing
        } else {
            val lat1 = Math.toRadians(position.latitude)
            val lat2 = Math.toRadians(point.latitude)
            val dLon = Math.toRadians(point.longitude - position.longitude)
            val east = sin(dLon) * cos(lat2)
            val north = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
            ((Math.toDegrees(atan2(east, north)) + 360.0) % 360.0).toFloat()
        }
        return TripMapTrace(point, direction, trail)
    }
}

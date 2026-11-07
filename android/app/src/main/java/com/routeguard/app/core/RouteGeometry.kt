package com.routeguard.app.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object RouteGeometry {
    private const val EarthRadiusMetres = 6_371_000.0

    fun corridorMetres(accuracyMetres: Double): Double =
        max(35.0, accuracyMetres * 1.5).coerceAtMost(80.0)

    fun distanceToPolylineMetres(point: GeoPoint, polyline: List<GeoPoint>): Double {
        require(polyline.isNotEmpty()) { "Route polyline must contain at least one point" }
        if (polyline.size == 1) return haversineMetres(point, polyline.first())
        return polyline.zipWithNext().minOf { (start, end) ->
            distanceToSegmentMetres(point, start, end)
        }
    }

    fun haversineMetres(first: GeoPoint, second: GeoPoint): Double {
        val firstLatitude = first.latitude.toRadians()
        val secondLatitude = second.latitude.toRadians()
        val latitudeDelta = (second.latitude - first.latitude).toRadians()
        val longitudeDelta = (second.longitude - first.longitude).toRadians()
        val haversine = sin(latitudeDelta / 2) * sin(latitudeDelta / 2) +
            cos(firstLatitude) * cos(secondLatitude) *
            sin(longitudeDelta / 2) * sin(longitudeDelta / 2)
        return EarthRadiusMetres * 2 * atan2(sqrt(haversine), sqrt(1 - haversine))
    }

    fun decodePolyline(encoded: String): List<GeoPoint> {
        val points = mutableListOf<GeoPoint>()
        var index = 0
        var latitude = 0
        var longitude = 0
        while (index < encoded.length) {
            val latitudeResult = decodeValue(encoded, index)
            index = latitudeResult.nextIndex
            latitude += latitudeResult.value
            val longitudeResult = decodeValue(encoded, index)
            index = longitudeResult.nextIndex
            longitude += longitudeResult.value
            points += GeoPoint(latitude / 1e5, longitude / 1e5)
        }
        return points
    }

    private fun distanceToSegmentMetres(point: GeoPoint, start: GeoPoint, end: GeoPoint): Double {
        val latitudeReference = ((start.latitude + end.latitude + point.latitude) / 3).toRadians()
        val startX = start.longitude.toRadians() * cos(latitudeReference) * EarthRadiusMetres
        val startY = start.latitude.toRadians() * EarthRadiusMetres
        val endX = end.longitude.toRadians() * cos(latitudeReference) * EarthRadiusMetres
        val endY = end.latitude.toRadians() * EarthRadiusMetres
        val pointX = point.longitude.toRadians() * cos(latitudeReference) * EarthRadiusMetres
        val pointY = point.latitude.toRadians() * EarthRadiusMetres
        val segmentX = endX - startX
        val segmentY = endY - startY
        val squaredLength = segmentX * segmentX + segmentY * segmentY
        if (squaredLength == 0.0) return haversineMetres(point, start)
        val projection = ((pointX - startX) * segmentX + (pointY - startY) * segmentY) / squaredLength
        val clamped = min(1.0, max(0.0, projection))
        val nearestX = startX + clamped * segmentX
        val nearestY = startY + clamped * segmentY
        val xDelta = pointX - nearestX
        val yDelta = pointY - nearestY
        return sqrt(xDelta * xDelta + yDelta * yDelta)
    }

    private data class DecodedValue(val value: Int, val nextIndex: Int)

    private fun decodeValue(encoded: String, startIndex: Int): DecodedValue {
        var result = 0
        var shift = 0
        var index = startIndex
        var byte: Int
        do {
            require(index < encoded.length) { "Malformed encoded polyline" }
            byte = encoded[index++].code - 63
            result = result or ((byte and 0x1f) shl shift)
            shift += 5
        } while (byte >= 0x20)
        val value = if (result and 1 != 0) (result shr 1).inv() else result shr 1
        return DecodedValue(value, index)
    }

    private fun Double.toRadians(): Double = this * PI / 180.0
}


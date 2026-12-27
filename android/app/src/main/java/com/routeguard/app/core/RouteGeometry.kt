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
        var nearest = Double.POSITIVE_INFINITY
        for (index in 1 until polyline.size) {
            projectSegment(point, polyline[index - 1], polyline[index]) { distance, _, _ ->
                nearest = min(nearest, distance)
            }
        }
        return nearest
    }

    fun haversineMetres(first: GeoPoint, second: GeoPoint): Double {
        val firstLatitude = first.latitude.toRadians()
        val secondLatitude = second.latitude.toRadians()
        val latitudeDelta = (second.latitude - first.latitude).toRadians()
        val longitudeDelta = (second.longitude - first.longitude).toRadians()
        val haversine = sin(latitudeDelta / 2) * sin(latitudeDelta / 2) +
            cos(firstLatitude) * cos(secondLatitude) *
            sin(longitudeDelta / 2) * sin(longitudeDelta / 2)
        val bounded = haversine.coerceIn(0.0, 1.0)
        return EarthRadiusMetres * 2 * atan2(sqrt(bounded), sqrt(1 - bounded))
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
            require(latitude in -9_000_000..9_000_000 && longitude in -18_000_000..18_000_000) {
                "Encoded polyline coordinates are out of range"
            }
            points += GeoPoint(latitude / 1e5, longitude / 1e5)
        }
        return points
    }

    internal inline fun projectSegment(
        point: GeoPoint,
        start: GeoPoint,
        end: GeoPoint,
        consume: (distance: Double, fraction: Double, lateral: Double) -> Unit,
    ) {
        val latitudeReference = ((start.latitude + end.latitude + point.latitude) / 3).toRadians()
        val longitudeScale = cos(latitudeReference) * EarthRadiusMetres
        val endLongitudeDelta = wrapLongitude(end.longitude - start.longitude)
        val middleLongitudeDelta = endLongitudeDelta / 2
        val pointLongitudeDelta = middleLongitudeDelta +
            wrapLongitude(point.longitude - start.longitude - middleLongitudeDelta)
        val startY = start.latitude.toRadians() * EarthRadiusMetres
        val endX = endLongitudeDelta.toRadians() * longitudeScale
        val endY = end.latitude.toRadians() * EarthRadiusMetres
        val pointX = pointLongitudeDelta.toRadians() * longitudeScale
        val pointY = point.latitude.toRadians() * EarthRadiusMetres
        val segmentY = endY - startY
        val squaredLength = endX * endX + segmentY * segmentY
        if (squaredLength == 0.0) return consume(haversineMetres(point, start), 0.0, 0.0)
        val projection = (pointX * endX + (pointY - startY) * segmentY) / squaredLength
        val clamped = min(1.0, max(0.0, projection))
        val nearestX = clamped * endX
        val nearestY = startY + clamped * segmentY
        val xDelta = pointX - nearestX
        val yDelta = pointY - nearestY
        val lateral = (endX * yDelta - segmentY * xDelta) / sqrt(squaredLength)
        consume(sqrt(xDelta * xDelta + yDelta * yDelta), clamped, lateral)
    }

    private data class DecodedValue(val value: Int, val nextIndex: Int)

    private fun decodeValue(encoded: String, startIndex: Int): DecodedValue {
        var result = 0
        var shift = 0
        var index = startIndex
        var byte: Int
        do {
            require(index < encoded.length && shift <= 25) { "Malformed encoded polyline" }
            byte = encoded[index++].code - 63
            require(byte in 0..63) { "Malformed encoded polyline" }
            result = result or ((byte and 0x1f) shl shift)
            shift += 5
        } while (byte >= 0x20)
        val value = if (result and 1 != 0) (result shr 1).inv() else result shr 1
        return DecodedValue(value, index)
    }

    private fun wrapLongitude(degrees: Double): Double = (degrees + 540.0) % 360.0 - 180.0

    private fun Double.toRadians(): Double = this * PI / 180.0
}


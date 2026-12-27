package com.routeguard.app.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max

internal data class RouteProjection(
    val segment: Int,
    val fraction: Double,
    val distance: Double,
    val along: Double,
    val lateral: Double,
    val ambiguous: Boolean = false,
)

/** Per-trip geometry. Search nearby segments first, without assuming progress is monotonic. */
internal class RouteIndex(private val route: List<GeoPoint>) {
    private val cumulative = DoubleArray(route.size)
    private val blocks = (0 until route.lastIndex step 16).map { start ->
        val end = minOf(route.lastIndex, start + 16)
        val points = route.subList(start, end + 1)
        Block(start, end, points.minOf { it.latitude }, points.maxOf { it.latitude },
            points.minOf { it.longitude }, points.maxOf { it.longitude })
    }
    private var lastBlock = 0
    // Reused on the tracking thread to resolve close alternatives after finding the minimum.
    private val distances = DoubleArray(route.size)
    private val positions = DoubleArray(route.size)
    private val candidates = IntArray(route.size)

    init {
        require(route.isNotEmpty())
        for (i in 1 until route.size) {
            cumulative[i] = cumulative[i - 1] + RouteGeometry.haversineMetres(route[i - 1], route[i])
        }
    }

    fun nearest(point: GeoPoint, accuracyMetres: Double = 0.0): RouteProjection {
        // The fix can be displaced toward one leg and away from another by the same error.
        val ambiguityMargin = max(12.0, accuracyMetres * 2)
        if (route.size == 1) {
            return RouteProjection(0, 0.0, RouteGeometry.haversineMetres(point, route[0]), 0.0, 0.0)
        }
        var count = 0
        var best = Double.POSITIVE_INFINITY
        var segment = 0
        var fraction = 0.0
        var lateral = 0.0
        val first = lastBlock
        for (pass in -1 until blocks.size) {
            if (pass == first) continue
            val index = if (pass == -1) first else pass
            val block = blocks[index]
            if (block.outside(point, best + ambiguityMargin)) continue
            for (i in block.start until block.end) {
                RouteGeometry.projectSegment(point, route[i], route[i + 1]) { d, f, side ->
                    if (d <= best + ambiguityMargin) {
                        distances[i] = d
                        positions[i] = cumulative[i] + (cumulative[i + 1] - cumulative[i]) * f
                        candidates[count++] = i
                        if (d < best || (d == best && i < segment)) {
                            best = d
                            segment = i
                            fraction = f
                            lateral = side
                            lastBlock = index
                        }
                    }
                }
            }
        }
        val along = positions[segment]
        val ambiguous = (0 until count).any {
            val i = candidates[it]
            distances[i] <= best + ambiguityMargin && abs(positions[i] - along) > 60.0
        }
        return RouteProjection(segment, fraction, best, along, lateral, ambiguous)
    }

    private class Block(
        val start: Int, val end: Int,
        val south: Double, val north: Double, val west: Double, val east: Double,
    ) {
        private val maxLatitude = max(abs(south), abs(north))

        fun outside(p: GeoPoint, metres: Double): Boolean {
            // Round down metres per degree. Across the antimeridian only latitude is safe to prune.
            if (max(south - p.latitude, p.latitude - north) * 111194 > metres) return true
            if (east - west >= 180 || east - p.longitude >= 180 || p.longitude - west >= 180) return false
            val delta = max(west - p.longitude, p.longitude - east)
            return delta > 0 && delta * 111194 * cos(Math.toRadians(max(maxLatitude, abs(p.latitude)))) > metres
        }
    }
}

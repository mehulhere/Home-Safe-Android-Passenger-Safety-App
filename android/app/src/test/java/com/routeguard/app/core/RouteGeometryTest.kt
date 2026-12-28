package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class RouteGeometryTest {
    @Test
    fun distanceToRoute_isZeroForPointOnSegment() {
        val route = listOf(GeoPoint(28.6139, 77.2090), GeoPoint(28.6149, 77.2090))
        val distance = RouteGeometry.distanceToPolylineMetres(GeoPoint(28.6144, 77.2090), route)
        assertThat(distance).isLessThan(1.0)
    }

    @Test
    fun corridorGrowsWithAccuracyAndIsClamped() {
        assertThat(RouteGeometry.corridorMetres(5.0)).isEqualTo(35.0)
        assertThat(RouteGeometry.corridorMetres(40.0)).isEqualTo(60.0)
        assertThat(RouteGeometry.corridorMetres(100.0)).isEqualTo(80.0)
    }

    @Test
    fun polylineDecoder_decodesGoogleExample() {
        val points = RouteGeometry.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertThat(points).hasSize(3)
        assertThat(points.first().latitude).isWithin(0.00001).of(38.5)
        assertThat(points.last().longitude).isWithin(0.00001).of(-126.453)
    }

    @Test
    fun distanceToRoute_rejectsMissingRoute() {
        assertThrows(IllegalArgumentException::class.java) {
            RouteGeometry.distanceToPolylineMetres(GeoPoint(0.0, 0.0), emptyList())
        }
    }

    @Test
    fun distanceToSinglePoint_usesHaversineDistance() {
        val point = GeoPoint(28.6139, 77.2090)
        val nearby = GeoPoint(28.6148, 77.2090)

        assertThat(RouteGeometry.distanceToPolylineMetres(nearby, listOf(point)))
            .isWithin(0.5)
            .of(RouteGeometry.haversineMetres(nearby, point))
    }

    @Test
    fun segmentDistance_clampsToNearestEndpoint() {
        val route = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.001))
        val beyondEnd = GeoPoint(0.0, 0.002)

        assertThat(RouteGeometry.distanceToPolylineMetres(beyondEnd, route))
            .isWithin(1.0)
            .of(RouteGeometry.haversineMetres(beyondEnd, route.last()))
    }

    @Test
    fun duplicateRoutePoints_areHandledWithoutDivisionByZero() {
        val route = listOf(GeoPoint(10.0, 20.0), GeoPoint(10.0, 20.0))
        val point = GeoPoint(10.001, 20.0)

        assertThat(RouteGeometry.distanceToPolylineMetres(point, route))
            .isWithin(.001).of(RouteGeometry.haversineMetres(point, route.first()))
    }

    @Test
    fun haversine_returnsZeroAndKnownOneDegreeDistance() {
        assertThat(RouteGeometry.haversineMetres(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.0))).isEqualTo(0.0)
        assertThat(RouteGeometry.haversineMetres(GeoPoint(0.0, 0.0), GeoPoint(1.0, 0.0)))
            .isWithin(100.0)
            .of(111_195.0)
    }

    @Test
    fun polylineDecoder_handlesEmptyAndRejectsTruncatedValues() {
        assertThat(RouteGeometry.decodePolyline("")).isEmpty()
        assertThrows(IllegalArgumentException::class.java) { RouteGeometry.decodePolyline("_") }
    }

    @Test
    fun segmentCrossingDateLineUsesTheShortPath() {
        val route = listOf(GeoPoint(0.0, 179.999), GeoPoint(0.0, -179.999))
        assertThat(RouteGeometry.distanceToPolylineMetres(GeoPoint(0.0, -180.0), route)).isLessThan(1.0)
        assertThat(RouteGeometry.distanceToPolylineMetres(GeoPoint(0.0, 0.0), route)).isGreaterThan(19_000_000.0)
    }

    @Test
    fun polylineDecoderRejectsCharactersOutsideTheEncoding() {
        assertThrows(IllegalArgumentException::class.java) { RouteGeometry.decodePolyline("!?") }
    }
}

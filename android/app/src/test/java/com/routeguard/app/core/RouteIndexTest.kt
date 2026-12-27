package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import org.junit.Test

class RouteIndexTest {
    @Test
    fun indexedProjectionAgreesWithFullScanAcrossBlocksAndLongitudeWrap() {
        val random = Random(81)
        for (latitude in listOf(-87.0, 0.0, 71.0)) {
            for (origin in listOf(0.0, 179.98)) {
                fun p() = GeoPoint(latitude + random.nextDouble(-.1, .1),
                    (origin + 540 + random.nextDouble(-.1, .1)) % 360 - 180)
                val route = List(108) { p() }.flatMap { listOf(it, it) }
                val index = RouteIndex(route)
                repeat(200) {
                    val point = p()
                    assertThat(index.nearest(point).distance)
                        .isWithin(1e-6).of(RouteGeometry.distanceToPolylineMetres(point, route))
                }
            }
        }
    }

    @Test
    fun projectionSeparatesDirectionAndRecognizesReturnLegs() {
        val a = GeoPoint(0.0, 0.0)
        val b = GeoPoint(0.0, .01)
        val projection = RouteIndex(listOf(a, b, a)).nearest(GeoPoint(.0001, .005))
        assertThat(projection.segment).isEqualTo(0)
        assertThat(projection.fraction).isWithin(1e-7).of(.5)
        assertThat(projection.along).isWithin(.1).of(556.0)
        assertThat(projection.lateral).isWithin(.1).of(11.1)
        assertThat(projection.ambiguous).isTrue()
    }

    @Test
    fun noisyFixCannotResolveTwoNearbyOppositeLegs() {
        val index = RouteIndex(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, .01),
            GeoPoint(.00025, .01), GeoPoint(.00025, 0.0)))
        val point = GeoPoint(.00001, .005)
        assertThat(index.nearest(point, 5.0).ambiguous).isFalse()
        assertThat(index.nearest(point, 20.0).ambiguous).isTrue()
    }
}

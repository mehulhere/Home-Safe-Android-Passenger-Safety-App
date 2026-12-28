package com.routeguard.app.ui

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.data.ActiveTripEntity
import org.junit.Test

class TripMapTraceTest {
    private val trip = ActiveTripEntity(
        id = "trip", serverTripId = null, routeId = "route", destinationLabel = "Home",
        destinationLatitude = 28.52, destinationLongitude = 77.22, encodedPolyline = "",
        passengerName = "Passenger", countryCode = "IN", emergencyNumber = "112",
        state = "ArmedOnRoute", startedAtEpochMillis = 0L, latestLatitude = 28.5,
        latestLongitude = 77.2, latestSpeedMetresPerSecond = 4.0, endedAtEpochMillis = null,
    )

    @Test fun streetMapTimeoutRetainsRouteUntilSuccessfulRetry() {
        val missingKey = StreetMapState(configured = false)
        missingKey.retry()
        assertThat(missingKey.showMap).isFalse()
        assertThat(missingKey.canRetry).isFalse()

        val map = StreetMapState(configured = true)
        assertThat(map.loading).isTrue()
        assertThat(map.ready).isFalse()
        map.timedOut()
        map.loaded()
        assertThat(map.showMap).isFalse()
        assertThat(map.canRetry).isTrue()
        map.retry()
        assertThat(map.showMap).isTrue()
        map.loaded()
        assertThat(map.ready).isTrue()
        assertThat(map.canRetry).isFalse()
    }

    @Test fun missingOrUnreliablePositionsAreHidden() {
        assertThat(trip.mapPosition()).isEqualTo(GeoPoint(28.5, 77.2))
        assertThat(trip.copy(latestLatitude = null).mapPosition()).isNull()
        assertThat(trip.copy(latestLongitude = Double.NaN).mapPosition()).isNull()
        assertThat(trip.copy(state = "TrackingFailure").mapPosition()).isNull()
        assertThat(trip.copy(gpsDegraded = true).mapPosition()).isNull()
    }

    @Test fun trailStartsAtLastRealFixAndClearsOnRejoin() {
        val start = GeoPoint(28.5, 77.2)
        val a = GeoPoint(28.5, 77.203)
        val b = GeoPoint(28.501, 77.204)
        val onRoute = TripMapTrace().advance(start, false)
        assertThat(onRoute.bearing).isNull()
        val first = onRoute.advance(a, true)
        assertThat(first.bearing!!).isWithin(0.1f).of(90f)
        assertThat(first.advance(a, true)).isEqualTo(first)
        val next = first.advance(b, true)
        assertThat(next.deviation).containsExactly(start, a, b).inOrder()
        assertThat(next.advance(b, false).deviation).isEmpty()
    }

    @Test fun signalLossBreaksTheTrailWithoutInventingAConnectingLine() {
        val lost = TripMapTrace().advance(GeoPoint(28.50, 77.2), true).advance(null, true)
        assertThat(lost).isEqualTo(TripMapTrace())
        val recovered = GeoPoint(28.51, 77.2)
        assertThat(lost.advance(recovered, true).deviation).containsExactly(recovered)
    }

    @Test fun longDetoursRetainOnlyRecentFixes() {
        var trace = TripMapTrace()
        for (index in 0..300) trace = trace.advance(GeoPoint(28.5, 77.0 + index * .001), true)
        assertThat(trace.deviation).isEqualTo((211..300).map { GeoPoint(28.5, 77.0 + it * .001) })
        assertThat(trace.deviation.last()).isEqualTo(trace.position)
    }
}

package com.routeguard.app.ui

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.data.ActiveTripEntity
import org.junit.Test

class TripStatusTest {
    private val trip = ActiveTripEntity(
        "trip", "server-trip", "route", "Home", 28.52, 77.22, "", "Passenger", "IN", "112",
        "ArmedOnRoute", 0L, 28.5, 77.2, 9.5, null,
    )

    @Test fun localAlarmNeverRecommendsAnUnavailableContactAction() {
        val alarm = trip.copy(state = "ConfirmedDeviationAlarm")
        val local = alarm.copy(serverTripId = null).tripStatus()
        assertThat(local.incident).isTrue()
        assertThat(local.details.joinToString()).contains("SMS unavailable")
        assertThat(local.details.joinToString()).doesNotContain("Alert contacts")
        assertThat(alarm.tripStatus().details.joinToString()).contains("Alert contacts")
    }

    @Test fun speedNeedsAValidFixAndAPlausibleReading() {
        assertThat(trip.tripStatus().speedKmh).isEqualTo(34)
        assertThat(trip.copy(latestSpeedMetresPerSecond = Double.NaN).tripStatus().speedKmh).isNull()
        assertThat(trip.copy(latestSpeedMetresPerSecond = -1.0).tripStatus().speedKmh).isNull()
        assertThat(trip.copy(latestLatitude = null).tripStatus().heading).isEqualTo("Locating you")
        val lost = trip.copy(gpsDegraded = true).tripStatus()
        assertThat(lost.heading).isEqualTo("GPS signal lost")
        assertThat(lost.speedKmh).isNull()
        assertThat(lost.caution).isTrue()
    }

    @Test fun manualRequestsAndUnknownDeliveryAreSeparateFromAlarmStages() {
        val sos = trip.copy(manualSosActive = true, queuedAlerts = 8)
        assertThat(sos.tripStatus().heading).isEqualTo("SOS queued")
        val unknown = sos.copy(queuedAlerts = 0, unconfirmedAlerts = 8).tripStatus()
        assertThat(unknown.heading).isEqualTo("SOS delivery unknown")
        assertThat(unknown.incident).isFalse()
        val retry = sos.copy(failedAlerts = 8, unconfirmedAlerts = 8).tripStatus()
        assertThat(retry.heading).isEqualTo("SOS queued")
        assertThat(retry.details.joinToString()).contains("queued")
        assertThat(retry.details.joinToString()).contains("failed")
        assertThat(trip.copy(submittedAlerts = 1).tripStatus()).isEqualTo(trip.tripStatus())
    }

    @Test fun alarmInstructionsSurviveGpsLossAndConcurrentDeliveryOutcomes() {
        val alarm = trip.copy(
            state = "ConfirmedDeviationAlarm", gpsDegraded = true, manualSosActive = true,
            failedAlerts = 8, queuedAlerts = 8, unconfirmedAlerts = 1, unsupportedAlerts = 2,
        ).tripStatus()
        assertThat(alarm.heading).isEqualTo("Off route")
        assertThat(alarm.incident).isTrue()
        assertThat(alarm.urgent).isTrue()
        assertThat(alarm.speedKmh).isNull()
        val text = alarm.details.joinToString()
        for (part in listOf("driver to stop", "location unavailable", "failed", "queued", "delivery unconfirmed", "status unavailable", "stops SOS")) {
            assertThat(text).contains(part)
        }
    }

    @Test fun trackingFailureAndLaterStagesNeverClaimToBeOnRoute() {
        val failed = trip.copy(state = "TrackingFailure", failedAlerts = 1).tripStatus()
        assertThat(failed.heading).isEqualTo("Tracking unavailable")
        assertThat(failed.speedKmh).isNull()
        assertThat(failed.details.joinToString()).contains("Restore precise location")
        for (state in listOf("FinalWarning", "FinalStopVerification", "EmergencyEscalation", "StoppedAfterAlarm")) {
            val status = trip.copy(state = state, gpsDegraded = true, manualSosActive = true).tripStatus()
            assertThat(status.incident).isTrue()
            assertThat(status.heading).isNotEqualTo("On route")
        }
    }

    @Test fun ageNeverInventsAFixOrShowsANegativeDuration() {
        assertThat(fixLabel(null, 50_000L, true)).isEqualTo("No GPS fix")
        assertThat(fixLabel(60_000L, 50_000L, false)).isEqualTo("GPS")
        assertThat(fixLabel(48_000L, 50_000L, false)).isEqualTo("GPS · 2s ago")
        assertThat(fixLabel(8_000L, 50_000L, true)).isEqualTo("Last fix · 42s ago")
        assertThat(fixLabel(1_000L, 61_000L, true)).isEqualTo("Last fix · 1m ago")
    }
}

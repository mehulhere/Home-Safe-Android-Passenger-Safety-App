package com.routeguard.app.ui

import com.routeguard.app.data.ActiveTripEntity
import kotlin.math.roundToInt

/** A view of the tracking service's decisions. GPS loss never cancels an ongoing incident. */
internal data class TripStatus(
    val heading: String,
    val details: List<String>,
    val incident: Boolean,
    val urgent: Boolean,
    val caution: Boolean,
    val speedKmh: Int?,
)

internal fun ActiveTripEntity.tripStatus(): TripStatus {
    val unavailable = state == "TrackingFailure"
    val checking = state == "SuspectedDeviation"
    val incident = !unavailable && !checking && state != "ArmedOnRoute"
    val missingFix = mapPosition() == null
    val urgent = incident || manualSosActive || failedAlerts != 0 || unconfirmedAlerts != 0
    val heading = when (state) {
        "TrackingFailure" -> "Tracking unavailable"
        "ConfirmedDeviationAlarm" -> "Off route"
        "FinalWarning" -> "Final warning"
        "FinalStopVerification" -> "Checking for a stop"
        "EmergencyEscalation" -> "Off-route emergency"
        "StoppedAfterAlarm" -> "Vehicle stopped"
        else -> when {
            incident -> "Safety alarm active"
            manualSosActive && queuedAlerts != 0 -> "SOS queued"
            manualSosActive && failedAlerts != 0 -> "SOS requested"
            manualSosActive && (unconfirmedAlerts != 0 || unsupportedAlerts != 0) -> "SOS delivery unknown"
            manualSosActive -> "SOS active"
            gpsDegraded -> "GPS signal lost"
            missingFix -> "Locating you"
            checking -> "Checking route"
            else -> "On route"
        }
    }

    // These flags cover more than one alert or attempt. Submission alone never proves delivery.
    val details = buildList {
        when (state) {
            "ConfirmedDeviationAlarm", "FinalWarning" -> add("If safe, ask the driver to stop.")
            "TrackingFailure" -> add("Restore precise location access and reopen Home Safe to retry tracking.")
            "SuspectedDeviation" -> if (!missingFix) add("You may be off route")
            "StoppedAfterAlarm" -> add("The trip is still active.")
        }
        if (missingFix && !unavailable) {
            add(when {
                incident || manualSosActive -> "Current location unavailable."
                gpsDegraded -> "Can’t check your route right now"
                else -> "Waiting for a reliable location"
            })
        }
        if (serverTripId == null) add("Local alarm only. SMS unavailable.")
        else if (incident && !automaticContactEvidence && state != "StoppedAfterAlarm") {
            add("Automatic messages need stronger GPS evidence. Use Alert contacts for immediate help.")
        }
        if (failedAlerts != 0) add("An alert failed. Call for help if needed.")
        if (unconfirmedAlerts != 0) {
            add(if (manualSosActive && !incident && !unavailable) "Your contacts may not have received it."
                else "Alert delivery unconfirmed")
        }
        if (unsupportedAlerts != 0) add("Alert delivery status unavailable.")
        if (queuedAlerts != 0) add("An alert is queued for your contacts.")
        if (manualSosActive) add("Ending the trip stops SOS location updates.")
        if (isEmpty()) add(when {
            state == "FinalStopVerification" -> "Checking whether the vehicle has stopped."
            incident -> "Call for help if needed."
            else -> "Monitoring your route on this phone"
        })
    }
    val speed = latestSpeedMetresPerSecond?.takeIf { !missingFix && it.isFinite() && it >= 0 }
    return TripStatus(heading, details, incident, urgent, checking || missingFix, speed?.let { (it * 3.6).roundToInt() })
}

internal fun fixLabel(fixMillis: Long?, nowMillis: Long, missing: Boolean): String {
    if (fixMillis == null || fixMillis <= 0 || fixMillis > nowMillis) return if (missing) "No GPS fix" else "GPS"
    val age = (nowMillis - fixMillis) / 1_000
    val elapsed = when {
        age < 60 -> age.toString() + "s"
        age < 3600 -> (age / 60).toString() + "m"
        else -> (age / 3600).toString() + "h"
    }
    return (if (missing) "Last fix" else "GPS") + " · " + elapsed + " ago"
}

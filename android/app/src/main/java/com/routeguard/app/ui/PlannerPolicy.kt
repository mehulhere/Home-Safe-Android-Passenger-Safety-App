package com.routeguard.app.ui

import com.routeguard.app.core.RouteGeometry
import java.util.Locale
import kotlin.math.roundToLong

data class ValidatedSetup(
    val passengerName: String,
    val countryCode: String,
    val contactName: String,
    val contactPhone: String,
)

object PlannerPolicy {
    private val e164Pattern = Regex("^\\+[1-9]\\d{7,14}$")

    fun validateSetup(
        passengerName: String,
        countryCode: String,
        contactName: String,
        contactPhone: String,
    ): ValidatedSetup {
        val normalizedPassengerName = passengerName.trim()
        val normalizedCountryCode = countryCode.trim().uppercase(Locale.US)
        val normalizedContactName = contactName.trim()
        val normalizedContactPhone = contactPhone.trim()
        require(normalizedPassengerName.isNotEmpty()) { "Passenger name is required" }
        require(normalizedPassengerName.length <= 80) { "Passenger name exceeds 80 characters" }
        require(normalizedCountryCode == "IN" || normalizedCountryCode == "US") { "Choose a supported emergency country" }
        require(normalizedContactName.isNotEmpty()) { "Contact name is required" }
        require(normalizedContactName.length <= 80) { "Contact name exceeds 80 characters" }
        require(e164Pattern.matches(normalizedContactPhone)) { "Use an E.164 number such as +14155552671" }
        return ValidatedSetup(
            passengerName = normalizedPassengerName,
            countryCode = normalizedCountryCode,
            contactName = normalizedContactName,
            contactPhone = normalizedContactPhone,
        )
    }

    internal fun hasRouteSegment(encoded: String): Boolean = try {
        val points = RouteGeometry.decodePolyline(encoded)
        points.any { it != points.first() }
    } catch (_: IllegalArgumentException) {
        false
    }

    fun canAddWaypoint(hasDestination: Boolean, waypointCount: Int): Boolean =
        hasDestination && waypointCount in 0 until 10

    fun isRouteSelectionValid(index: Int, routeCount: Int): Boolean = index in 0 until routeCount

    fun durationSeconds(duration: String): Long {
        if (!duration.endsWith('s')) return 0
        val seconds = duration.dropLast(1).toDoubleOrNull()
        return if (seconds == null || !seconds.isFinite() || seconds < 0) 0 else seconds.roundToLong()
    }
}

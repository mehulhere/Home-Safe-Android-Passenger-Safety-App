package com.routeguard.app.network

import kotlinx.serialization.Serializable

@Serializable
data class CoordinateDto(val latitude: Double, val longitude: Double)

@Serializable
data class RegisterDeviceRequest(
    val installationId: String,
    val displayName: String? = null,
    val registrationToken: String? = null,
)

@Serializable
data class RegisterDeviceResponse(val deviceId: String, val token: String)

@Serializable
data class PlaceSearchResponse(val places: List<PlaceDto> = emptyList())

@Serializable
data class PlaceDto(
    val id: String,
    val displayName: LocalizedTextDto,
    val formattedAddress: String = "",
    val location: CoordinateDto,
)

@Serializable
data class LocalizedTextDto(val text: String)

@Serializable
data class RouteRequest(
    val origin: CoordinateDto,
    val destination: CoordinateDto,
    val intermediates: List<CoordinateDto> = emptyList(),
)

@Serializable
data class RoutesResponse(val routes: List<RouteDto> = emptyList())

@Serializable
data class RouteDto(
    val routeLabels: List<String> = emptyList(),
    val distanceMeters: Int,
    val duration: String,
    val description: String = "",
    val polyline: EncodedPolylineDto,
)

@Serializable
data class EncodedPolylineDto(val encodedPolyline: String)

@Serializable
data class ContactDto(
    val displayName: String,
    val phoneNumberE164: String,
    val receivesEarlyWarning: Boolean,
    val receivesEmergencyAlert: Boolean,
)

@Serializable
data class CreateTripRequest(
    val clientTripId: String,
    val passengerName: String,
    val destinationLabel: String,
    val destination: CoordinateDto,
    val encodedPolyline: String,
    val countryCode: String,
    val emergencyNumber: String,
    val contacts: List<ContactDto>,
)

@Serializable
data class CreateTripResponse(val tripId: String, val shareToken: String)

@Serializable
data class TripEventRequest(
    val clientEventId: String,
    val type: String,
    val occurredAt: String,
    val latitude: Double,
    val longitude: Double,
    val accuracyMetres: Double,
    val speedMetresPerSecond: Double?,
    val batteryPercent: Double?,
    val metadata: Map<String, String> = emptyMap(),
)

@Serializable
data class AlertRequest(
    val stage: String,
    val idempotencyKey: String,
    val latitude: Double?,
    val longitude: Double?,
    val localTime: String,
    val manual: Boolean = false,
    val locationAt: String? = null,
)

@Serializable
data class AlertStatusResponse(val status: String)

@Serializable
data class EvidencePresignRequest(
    val clientEvidenceId: String,
    val capturedAt: String,
    val contentType: String,
    val byteSize: Int,
    val personConfidence: Double,
    val latitude: Double,
    val longitude: Double,
)

@Serializable
data class EvidencePresignResponse(
    val evidenceId: String,
    val uploadUrl: String,
    val objectKey: String,
)


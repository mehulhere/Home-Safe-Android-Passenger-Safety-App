package com.routeguard.app.data

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "settings")
data class SettingsEntity(
    @PrimaryKey val id: Int = 1,
    val passengerName: String,
    val countryCode: String,
    val emergencyNumber: String,
    @ColumnInfo(name = "cancellationPin") val cancellationCredentialPolicy: String,
)

@Entity(tableName = "trusted_contacts")
data class TrustedContactEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val phoneNumberE164: String,
    val receivesEarlyWarning: Boolean = true,
    val receivesEmergencyAlert: Boolean = true,
)

@Entity(tableName = "saved_routes")
data class SavedRouteEntity(
    @PrimaryKey val id: String,
    val destinationLabel: String,
    val destinationLatitude: Double,
    val destinationLongitude: Double,
    val encodedPolyline: String,
    val distanceMetres: Int,
    val durationSeconds: Long,
    val createdAtEpochMillis: Long,
)

@Entity(tableName = "active_trips")
data class ActiveTripEntity(
    @PrimaryKey val id: String,
    val serverTripId: String?,
    val routeId: String,
    val destinationLabel: String,
    val destinationLatitude: Double,
    val destinationLongitude: Double,
    val encodedPolyline: String,
    val passengerName: String,
    val countryCode: String,
    val emergencyNumber: String,
    val state: String,
    val startedAtEpochMillis: Long,
    val latestLatitude: Double?,
    val latestLongitude: Double?,
    val latestSpeedMetresPerSecond: Double?,
    val endedAtEpochMillis: Long?,
    val latestFixAtEpochMillis: Long? = null,
    val alarmStartedAtElapsedMillis: Long? = null,
    val alarmStartedAtEpochMillis: Long? = null,
    val alarmBootCount: Int? = null,
    @ColumnInfo(defaultValue = "0") val automaticContactEvidence: Boolean = false,
    @ColumnInfo(defaultValue = "0") val manualSosActive: Boolean = false,
    @ColumnInfo(defaultValue = "0") val gpsDegraded: Boolean = false,
    @ColumnInfo(defaultValue = "0") val failedAlerts: Int = 0,
    @ColumnInfo(defaultValue = "0") val submittedAlerts: Int = 0,
    @ColumnInfo(defaultValue = "0") val queuedAlerts: Int = 0,
    @ColumnInfo(defaultValue = "0") val unconfirmedAlerts: Int = 0,
    @ColumnInfo(defaultValue = "0") val unsupportedAlerts: Int = 0,
)

// A local enqueue failure requires a fresh confirmation without enabling location sharing.
internal val ActiveTripEntity.requiresSosConfirmation: Boolean
    get() = manualSosActive || (failedAlerts or unconfirmedAlerts) and 8 != 0

@Entity(tableName = "manual_sos_status", indices = [Index("tripId")])
data class ManualSosStatusEntity(
    @PrimaryKey val requestId: String,
    val tripId: String,
    val status: String,
)

@Entity(tableName = "safety_events")
data class SafetyEventEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val type: String,
    val occurredAtEpochMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMetres: Double,
    val speedMetresPerSecond: Double?,
    val uploaded: Boolean,
    @ColumnInfo(defaultValue = "0") val uploadExhausted: Boolean = false,
)

@Entity(tableName = "evidence")
data class EvidenceEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val encryptedFilePath: String,
    val capturedAtEpochMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val personConfidence: Double,
    val byteSize: Int,
    val uploadState: String,
    val serverEvidenceId: String?,
    val lastError: String?,
)

package com.routeguard.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface RouteGuardDao {
    @Query("select * from settings where id = 1")
    fun observeSettings(): Flow<SettingsEntity?>

    @Query("select * from settings where id = 1")
    suspend fun getSettings(): SettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: SettingsEntity)

    @Query("select * from trusted_contacts order by displayName")
    fun observeContacts(): Flow<List<TrustedContactEntity>>

    @Query("select * from trusted_contacts order by displayName")
    suspend fun getContacts(): List<TrustedContactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveContact(contact: TrustedContactEntity)

    @Transaction
    suspend fun saveSetup(settings: SettingsEntity, contact: TrustedContactEntity) {
        saveSettings(settings)
        saveContact(contact)
    }

    @Query("delete from trusted_contacts where id = :id")
    suspend fun deleteContact(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveRoute(route: SavedRouteEntity)

    @Query("select * from saved_routes where id = :id")
    suspend fun getRoute(id: String): SavedRouteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveActiveTrip(trip: ActiveTripEntity)

    @Query("select * from active_trips where endedAtEpochMillis is null order by startedAtEpochMillis desc limit 1")
    fun observeActiveTrip(): Flow<ActiveTripEntity?>

    @Query("select * from active_trips where endedAtEpochMillis is null order by startedAtEpochMillis desc limit 1")
    suspend fun getActiveTrip(): ActiveTripEntity?

    @Query("select * from active_trips where id = :tripId limit 1")
    suspend fun getTrip(tripId: String): ActiveTripEntity?

    @Query("update active_trips set serverTripId = :serverTripId where id = :tripId")
    suspend fun setServerTripId(tripId: String, serverTripId: String)

    @Query("""
        update active_trips set state = :state, latestLatitude = :latitude, latestLongitude = :longitude,
            latestSpeedMetresPerSecond = :speed, latestFixAtEpochMillis = :fixAt,
            alarmStartedAtElapsedMillis = :alarmAtElapsed, alarmStartedAtEpochMillis = :alarmAtEpoch,
            alarmBootCount = :alarmBootCount, automaticContactEvidence = automaticContactEvidence | :contactEvidence
        where id = :tripId and endedAtEpochMillis is null
    """)
    suspend fun updateTripState(
        tripId: String, state: String, latitude: Double?, longitude: Double?, speed: Double?,
        fixAt: Long? = null, alarmAtElapsed: Long? = null, alarmAtEpoch: Long? = null, alarmBootCount: Int? = null,
        contactEvidence: Boolean = false,
    )

    @Query("""
        update active_trips set gpsDegraded = 1,
            state = case when state in ('ArmedOnRoute', 'SuspectedDeviation') then 'TrackingFailure' else state end
        where id = :tripId and endedAtEpochMillis is null
    """)
    suspend fun markTrackingUnavailable(tripId: String)

    @Query("update active_trips set gpsDegraded = :degraded where id = :tripId and endedAtEpochMillis is null")
    suspend fun setGpsDegraded(tripId: String, degraded: Boolean)

    @Query("""
        update active_trips set
            submittedAlerts = case when :status in ('Queued', 'Skipped') then submittedAlerts | :flag else submittedAlerts end,
            queuedAlerts = case when :status = 'Queued' then queuedAlerts | :flag else queuedAlerts & ~:flag end,
            failedAlerts = case when :status = 'Failed' then failedAlerts | :flag else failedAlerts & ~:flag end,
            unconfirmedAlerts = case when :status = 'Unconfirmed' then unconfirmedAlerts | :flag else unconfirmedAlerts & ~:flag end,
            unsupportedAlerts = case when :status = 'Unsupported' then unsupportedAlerts | :flag else unsupportedAlerts & ~:flag end
        where id = :tripId
    """)
    suspend fun setAlertStatus(tripId: String, flag: Int, status: String)

    @Query("select exists(select 1 from manual_sos_status where requestId = :requestId)")
    suspend fun hasManualSosStatus(requestId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertManualSosStatus(alert: ManualSosStatusEntity): Long

    @Query("update manual_sos_status set status = :status where requestId = :requestId and status in ('Pending', 'Queued', 'EnqueueUnknown')")
    suspend fun updateManualSosStatus(requestId: String, status: String)

    @Query("""
        update active_trips set manualSosActive = manualSosActive OR :activate,
            queuedAlerts = (queuedAlerts & ~8) | (8 * exists(select 1 from manual_sos_status where tripId = :tripId and status in ('Pending', 'Queued'))),
            failedAlerts = (failedAlerts & ~8) | (8 * exists(select 1 from manual_sos_status where tripId = :tripId and status = 'Failed')),
            unconfirmedAlerts = (unconfirmedAlerts & ~8) | (8 * exists(select 1 from manual_sos_status where tripId = :tripId and status in ('Unconfirmed', 'EnqueueUnknown'))),
            unsupportedAlerts = (unsupportedAlerts & ~8) | (8 * exists(select 1 from manual_sos_status where tripId = :tripId and status = 'Unsupported'))
        where id = :tripId
    """)
    suspend fun refreshManualSosStatus(tripId: String, activate: Boolean)

    @Transaction
    suspend fun setManualSosStatus(alert: ManualSosStatusEntity) {
        insertManualSosStatus(alert)
        if (alert.status != "Pending") updateManualSosStatus(alert.requestId, alert.status)
        refreshManualSosStatus(alert.tripId, activate = true)
    }

    @Transaction
    suspend fun recordManualEnqueueFailure(alert: ManualSosStatusEntity, activate: Boolean = false): Boolean {
        // A worker may already have published a more authoritative status.
        if (insertManualSosStatus(alert) == -1L) return false
        refreshManualSosStatus(alert.tripId, activate = activate)
        return true
    }

    @Query("update active_trips set endedAtEpochMillis = :endedAt, state = 'Ended' where id = :tripId and endedAtEpochMillis is null")
    suspend fun endTrip(tripId: String, endedAt: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun saveEvent(event: SafetyEventEntity)

    @Query("select * from safety_events where id = :id limit 1")
    suspend fun getEvent(id: String): SafetyEventEntity?

    @Query("select id from safety_events where uploaded = 0 and uploadExhausted = 0 order by occurredAtEpochMillis limit :limit")
    suspend fun pendingEventIds(limit: Int = -1): List<String>

    @Query("update safety_events set uploadExhausted = 1 where id = :id and uploaded = 0")
    suspend fun markEventExhausted(id: String)

    @Query("update safety_events set uploaded = 1, uploadExhausted = 0 where id = :id")
    suspend fun markEventUploaded(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveEvidence(evidence: EvidenceEntity)

    @Query("select * from evidence where id = :id")
    suspend fun getEvidence(id: String): EvidenceEntity?

    @Query("select id from evidence where uploadState in ('pending', 'uploading', 'failed') order by capturedAtEpochMillis")
    suspend fun pendingEvidenceIds(): List<String>

    @Query("""
        update evidence set uploadState = :state, serverEvidenceId = :serverId, lastError = :error
        where id = :id and uploadState in ('pending', 'uploading', 'failed')
    """)
    suspend fun setEvidenceStatus(id: String, state: String, serverId: String? = null, error: String? = null): Int

    @Query("delete from evidence where id = :id")
    suspend fun deleteEvidence(id: String)
}

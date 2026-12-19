package com.routeguard.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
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

    @Query("update active_trips set state = :state, latestLatitude = :latitude, latestLongitude = :longitude, latestSpeedMetresPerSecond = :speed where id = :tripId and endedAtEpochMillis is null")
    suspend fun updateTripState(tripId: String, state: String, latitude: Double?, longitude: Double?, speed: Double?)

    @Query("update active_trips set endedAtEpochMillis = :endedAt, state = 'Ended' where id = :tripId and endedAtEpochMillis is null")
    suspend fun endTrip(tripId: String, endedAt: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun saveEvent(event: SafetyEventEntity)

    @Query("select * from safety_events where id = :id limit 1")
    suspend fun getEvent(id: String): SafetyEventEntity?

    @Query("select * from safety_events where uploaded = 0 order by occurredAtEpochMillis limit :limit")
    suspend fun pendingEvents(limit: Int): List<SafetyEventEntity>

    @Query("update safety_events set uploaded = 1 where id = :id")
    suspend fun markEventUploaded(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveEvidence(evidence: EvidenceEntity)

    @Query("select * from evidence where id = :id")
    suspend fun getEvidence(id: String): EvidenceEntity?

    @Query("select * from evidence where uploadState in ('pending', 'failed') order by capturedAtEpochMillis")
    suspend fun pendingEvidence(): List<EvidenceEntity>

    @Update
    suspend fun updateEvidence(evidence: EvidenceEntity)

    @Query("delete from evidence where id = :id")
    suspend fun deleteEvidence(id: String)
}

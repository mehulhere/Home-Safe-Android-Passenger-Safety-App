package com.routeguard.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        SettingsEntity::class,
        TrustedContactEntity::class,
        SavedRouteEntity::class,
        ActiveTripEntity::class,
        SafetyEventEntity::class,
        EvidenceEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class RouteGuardDatabase : RoomDatabase() {
    abstract fun dao(): RouteGuardDao

    companion object {
        fun create(context: Context): RouteGuardDatabase =
            Room.databaseBuilder(context, RouteGuardDatabase::class.java, "routeguard.db")
                .build()
    }
}

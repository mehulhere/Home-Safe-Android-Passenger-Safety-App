package com.routeguard.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SettingsEntity::class,
        TrustedContactEntity::class,
        SavedRouteEntity::class,
        ActiveTripEntity::class,
        ManualSosStatusEntity::class,
        SafetyEventEntity::class,
        EvidenceEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class RouteGuardDatabase : RoomDatabase() {
    abstract fun dao(): RouteGuardDao

    companion object {
        internal val Migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE active_trips ADD COLUMN latestFixAtEpochMillis INTEGER")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN alarmStartedAtElapsedMillis INTEGER")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN alarmStartedAtEpochMillis INTEGER")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN alarmBootCount INTEGER")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN manualSosActive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN gpsDegraded INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN failedAlerts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN submittedAlerts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN queuedAlerts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN unconfirmedAlerts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE active_trips ADD COLUMN unsupportedAlerts INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val Migration2To3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE manual_sos_status (requestId TEXT NOT NULL PRIMARY KEY, tripId TEXT NOT NULL, status TEXT NOT NULL)")
                db.execSQL("CREATE INDEX index_manual_sos_status_tripId ON manual_sos_status (tripId)")
            }
        }

        internal val Migration3To4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE safety_events ADD COLUMN uploadExhausted INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val Migration4To5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE active_trips ADD COLUMN automaticContactEvidence INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun create(context: Context): RouteGuardDatabase =
            Room.databaseBuilder(context, RouteGuardDatabase::class.java, "routeguard.db")
                .addMigrations(Migration1To2, Migration2To3, Migration3To4, Migration4To5)
                .build()
    }
}

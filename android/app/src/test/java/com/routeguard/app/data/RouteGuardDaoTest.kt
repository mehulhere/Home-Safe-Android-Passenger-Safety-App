package com.routeguard.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RouteGuardDaoTest {
    private lateinit var database: RouteGuardDatabase
    private lateinit var dao: RouteGuardDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            RouteGuardDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.dao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun settingsAndContactsCanBeObservedReplacedSortedAndDeleted() = runTest {
        assertThat(dao.getSettings()).isNull()
        val original = settings("Asha")
        val replacement = settings("Anika")
        dao.saveSetup(original, contact("z", "Zara", "+919000000001"))
        dao.saveSettings(replacement)
        dao.saveContact(contact("a", "Aman", "+919000000002"))

        assertThat(dao.observeSettings().first()).isEqualTo(replacement)
        assertThat(dao.getSettings()).isEqualTo(replacement)
        assertThat(dao.observeContacts().first().map { it.displayName }).containsExactly("Aman", "Zara").inOrder()
        assertThat(dao.getContacts().map { it.id }).containsExactly("a", "z").inOrder()

        dao.deleteContact("a")
        assertThat(dao.getContacts().map { it.id }).containsExactly("z")
    }

    @Test
    fun routesAndActiveTripsSupportRecoveryUpdatesAndExplicitEnding() = runTest {
        val route = savedRoute()
        val trip = activeTrip()
        dao.saveRoute(route)
        dao.saveActiveTrip(trip)

        assertThat(dao.getRoute(route.id)).isEqualTo(route)
        assertThat(dao.getRoute("missing")).isNull()
        assertThat(dao.observeActiveTrip().first()).isEqualTo(trip)
        assertThat(dao.getActiveTrip()).isEqualTo(trip)
        assertThat(dao.getTrip(trip.id)).isEqualTo(trip)

        dao.setServerTripId(trip.id, "server")
        dao.updateTripState(trip.id, "FinalWarning", 28.7, 77.3, 4.0)
        val updated = dao.getTrip(trip.id)!!
        assertThat(updated.serverTripId).isEqualTo("server")
        assertThat(updated.state).isEqualTo("FinalWarning")
        assertThat(updated.latestLatitude).isEqualTo(28.7)
        assertThat(updated.latestLongitude).isEqualTo(77.3)
        assertThat(updated.latestSpeedMetresPerSecond).isEqualTo(4.0)

        dao.endTrip(trip.id, 9_000)
        dao.updateTripState(trip.id, "EmergencyEscalation", 28.8, 77.4, 8.0)
        dao.endTrip(trip.id, 10_000)
        assertThat(dao.getActiveTrip()).isNull()
        assertThat(dao.getTrip(trip.id)!!.state).isEqualTo("Ended")
        assertThat(dao.getTrip(trip.id)!!.endedAtEpochMillis).isEqualTo(9_000)
    }

    @Test
    fun safetyEventsAreIdempotentOrderedLimitedAndMarkedUploaded() = runTest {
        dao.saveRoute(savedRoute())
        dao.saveActiveTrip(activeTrip())
        val later = event("same", occurredAt = 2_000, type = "second")
        val duplicate = later.copy(type = "must-not-replace")
        val earlier = event("earlier", occurredAt = 1_000, type = "first")
        dao.saveEvent(later)
        dao.saveEvent(duplicate)
        dao.saveEvent(earlier)

        assertThat(dao.getEvent("missing")).isNull()
        assertThat(dao.getEvent("same")!!.type).isEqualTo("second")
        assertThat(dao.pendingEventIds(1)).containsExactly("earlier")
        assertThat(dao.pendingEventIds()).containsExactly("earlier", "same").inOrder()

        dao.markEventUploaded("earlier")
        assertThat(dao.getEvent("earlier")!!.uploaded).isTrue()
        assertThat(dao.pendingEventIds()).containsExactly("same")
        dao.markEventExhausted("same")
        dao.markEventExhausted("earlier")
        assertThat(dao.pendingEventIds()).isEmpty()
        assertThat(dao.getEvent("earlier")!!.uploadExhausted).isFalse()
        assertThat(dao.getEvent("same")!!.uploaded).isFalse()
    }

    @Test
    fun evidenceRemainsUntilExplicitDeletionAndOnlyRetryableStatesArePending() = runTest {
        dao.saveRoute(savedRoute())
        dao.saveActiveTrip(activeTrip())
        val pending = evidence("pending", "pending", 1_000)
        val failed = evidence("failed", "failed", 2_000)
        val uploading = evidence("uploading", "uploading", 3_000)
        val uploaded = evidence("uploaded", "uploaded", 4_000)
        listOf(pending, failed, uploading, uploaded, evidence("out", "exhausted", 5_000)).forEach { dao.saveEvidence(it) }

        assertThat(dao.getEvidence("missing")).isNull()
        assertThat(dao.pendingEvidenceIds()).containsExactly("pending", "failed", "uploading").inOrder()

        dao.setEvidenceStatus(failed.id, "uploaded", "server-evidence")
        assertThat(dao.setEvidenceStatus(failed.id, "failed")).isEqualTo(0)
        assertThat(dao.setEvidenceStatus("out", "uploading")).isEqualTo(0)
        assertThat(dao.getEvidence("failed")!!.serverEvidenceId).isEqualTo("server-evidence")
        assertThat(dao.pendingEvidenceIds()).containsExactly("pending", "uploading")

        dao.deleteEvidence("pending")
        assertThat(dao.getEvidence("pending")).isNull()
        assertThat(dao.getEvidence("uploaded")).isEqualTo(uploaded)
    }

    @Test
    fun v3UpgradeKeepsUnsentEventsEligibleAndExcludesAlreadyUploadedOnes() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "upgrade-test.db"
        val schema = JSONObject(File("schemas/com.routeguard.app.data.RouteGuardDatabase/3.json").readText())
            .getJSONObject("database")
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            val tables = schema.getJSONArray("entities")
            for (index in 0 until tables.length()) {
                val table = tables.getJSONObject(index)
                val tableName = table.getString("tableName")
                fun create(item: JSONObject) = db.execSQL(item.getString("createSql").replace("\${TABLE_NAME}", tableName))
                create(table)
                val indices = table.optJSONArray("indices") ?: continue
                for (i in 0 until indices.length()) create(indices.getJSONObject(i))
            }
            db.execSQL("insert into safety_events values ('new','trip','fixture',1,0,0,1,null,0),('sent','trip','fixture',2,0,0,1,null,1)")
            db.version = 3
        }
        val upgraded = Room.databaseBuilder(context, RouteGuardDatabase::class.java, name)
            .addMigrations(RouteGuardDatabase.Migration3To4, RouteGuardDatabase.Migration4To5).allowMainThreadQueries().build()
        try {
            assertThat(upgraded.dao().pendingEventIds()).containsExactly("new")
            assertThat(upgraded.dao().getEvent("sent")!!.uploaded).isTrue()
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }

    private fun settings(name: String) = SettingsEntity(
        passengerName = name,
        countryCode = "IN",
        emergencyNumber = "112",
        cancellationCredentialPolicy = "DEVICE_CREDENTIAL",
    )

    private fun contact(id: String, name: String, phone: String) = TrustedContactEntity(
        id = id,
        displayName = name,
        phoneNumberE164 = phone,
    )

    private fun savedRoute() = SavedRouteEntity(
        id = "route",
        destinationLabel = "Home",
        destinationLatitude = 28.62,
        destinationLongitude = 77.21,
        encodedPolyline = "encoded",
        distanceMetres = 1_000,
        durationSeconds = 300,
        createdAtEpochMillis = 100,
    )

    private fun activeTrip() = ActiveTripEntity(
        id = "trip",
        serverTripId = null,
        routeId = "route",
        destinationLabel = "Home",
        destinationLatitude = 28.62,
        destinationLongitude = 77.21,
        encodedPolyline = "encoded",
        passengerName = "Asha",
        countryCode = "IN",
        emergencyNumber = "112",
        state = "ArmedOnRoute",
        startedAtEpochMillis = 500,
        latestLatitude = null,
        latestLongitude = null,
        latestSpeedMetresPerSecond = null,
        endedAtEpochMillis = null,
    )

    private fun event(id: String, occurredAt: Long, type: String) = SafetyEventEntity(
        id = id,
        tripId = "trip",
        type = type,
        occurredAtEpochMillis = occurredAt,
        latitude = 28.61,
        longitude = 77.20,
        accuracyMetres = 8.0,
        speedMetresPerSecond = 4.0,
        uploaded = false,
    )

    private fun evidence(id: String, state: String, capturedAt: Long) = EvidenceEntity(
        id = id,
        tripId = "trip",
        encryptedFilePath = "/tmp/$id.rge",
        capturedAtEpochMillis = capturedAt,
        latitude = 28.61,
        longitude = 77.20,
        personConfidence = 0.9,
        byteSize = 100,
        uploadState = state,
        serverEvidenceId = null,
        lastError = null,
    )
}

package com.routeguard.app.field

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.serialization.json.Json
import java.util.zip.ZipInputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FieldArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val directory by lazy { folder.newFolder() }
    private val store by lazy { FieldArchive(directory) }
    private val fixes = (0..48).map {
        FieldReading(it * 1000L, it * 1000L + 20, 0.0, it * .0001, 7.0, 10.0, false)
    }
    private fun record(ref: String? = null, samples: List<FieldReading> = fixes): String {
        val id = store.begin(ref, 1000, "Test phone", 35)
        store.append(id, samples)
        store.finish(id, 49_000)
        return id
    }

    @Test fun multipleRunsAndLabelsSurviveRestartAndCanBeExportedOrErased() {
        val ref = record()
        val first = record(ref)
        val second = record(ref, fixes.map { it.copy(latitude = .001) })
        store.label(first, TripLabel.FollowedRoute)
        val reopened = FieldArchive(directory)
        assertThat(reopened.list()).hasSize(3)
        assertThat(reopened.list().map { it.detectorVersion }.distinct()).containsExactly("route-progress-2")
        assertThat(reopened.list().single { it.id == first }.label).isEqualTo(TripLabel.FollowedRoute)
        assertThat(reopened.report(first).alarmMs).isNull()
        assertThat(reopened.report(second).alarmMs).isNotNull()
        assertThat(reopened.report(second).emergencyMs).isNotNull()
        val decisions = File(directory, "$second/decisions.ndjson")
        val before = decisions.readText()
        assertThat(reopened.replay(second)).isEqualTo(reopened.report(second))
        assertThat(decisions.readText()).isEqualTo(before)
        val bytes = ByteArrayOutputStream()
        reopened.export(bytes)
        val files = mutableMapOf<String,String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes().decodeToString()
            }
        }
        assertThat(files["$first/meta.json"]).contains("FollowedRoute")
        assertThat(files["$second/fixes.ndjson"]!!.lines().filter { it.isNotBlank() }).hasSize(49)
        assertThat(files["$second/decisions.ndjson"]).contains("distanceMetres")
        assertThat(files["$second/decisions.ndjson"]).contains("contactEligible")
        assertThat(files["$second/decisions.ndjson"]).contains("ConfirmedDeviationAlarm")
        reopened.delete(first)
        assertThat(reopened.list()).hasSize(2)
        reopened.deleteAll()
        assertThat(reopened.list()).isEmpty()
    }

    @Test fun rawMeasurementsAndOriginalTriggersSurviveWithheldAutomaticMessages() {
        val ref = record()
        val id = record(ref, fixes.mapIndexed { index, fix ->
            fix.copy(latitude = .001, accuracyMetres = if (index == 20) 100.0 else 30.0)
        })
        val report = store.report(id)
        assertThat(report.emergencyMs).isNotNull()
        assertThat(report.trialEmergencyMs).isNull()
        val events = File(directory, "$id/decisions.ndjson").readLines().map { Json.decodeFromString<FieldDecision>(it) }
        val accepted = events.first { it.accepted == true }
        assertThat(accepted.distanceInAccuracyRadii).isWithin(.01).of(111.195 / 30)
        assertThat(accepted.corridorMarginMetres).isWithin(.01).of(111.195 - 45)
        val rejected = events.single { it.accepted == false }
        assertThat(rejected.distanceInAccuracyRadii).isNull()
        assertThat(rejected.distanceMetres).isNull()
        assertThat(rejected.travelEvidence).isEqualTo("Rejected")
        assertThat(events.any { "SendEmergencyAlert" in it.detectorEffects }).isTrue()
        assertThat(events.any { it.contactEligible }).isFalse()
    }

    @Test fun interruptedRunKeepsCompleteSamplesAndIsNeverAnAutomaticReference() {
        val ref = record()
        val id = store.begin(null, 1000, "Test phone", 35)
        store.append(id, fixes.take(4))
        File(directory, "$id/fixes.ndjson").appendText("{")
        val live = File(directory, "$id/live.ndjson")
        live.writeText("{}\n{")
        val reopened = FieldArchive(directory)
        reopened.recover()
        assertThat(reopened.list().single { it.id == id }.interrupted).isTrue()
        assertThat(reopened.report(id).samples).isEqualTo(4)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            reopened.begin(id, 2000, "Test phone", 35)
        }
        assertThat(live.readText()).isEqualTo("{}\n")
        assertThat(reopened.report(ref).samples).isEqualTo(49)
    }

    @Test fun malformedMetadataAndBrokenFixesDoNotBlockOtherRecoveries() {
        val good = store.begin(null, 1, "Test", 35)
        store.append(good, fixes.take(3))
        val broken = store.begin(null, 2, "Test", 35)
        File(directory, "$broken/fixes.ndjson").writeText("invalid\n")
        val unreadable = store.begin(null, 3, "Test", 35)
        File(directory, "$unreadable/meta.json").writeText("{")
        store.recover()
        val skipped = mutableListOf<String>()
        val entries = store.list { skipped.add(it) }
        assertThat(skipped).containsExactly(unreadable)
        assertThat(entries.single { it.id == broken }.report).isNull()
        assertThat(store.report(good).accepted).isEqualTo(3)
        assertThat(store.report(record()).accepted).isEqualTo(49)
        assertThat(File(directory, "$broken/fixes.ndjson").readText()).isEqualTo("invalid\n")
    }

    @Test fun markersAndSensorsSurviveWithoutGpsWhileEmptySessionsAreDiscarded() {
        val marker = store.begin(null, 1, "Test", 35)
        store.mark(marker, DriveMarker(500, DriveEvent.Turn))
        store.finish(marker, 1000)
        val sensor = store.begin(null, 2, "Test", 35)
        File(store.shadowDirectory(sensor, 1), "sensors.ndjson").writeText("{}\n{")
        store.begin(null, 3, "Test", 35)
        store.recover()
        assertThat(store.list().map { it.id }).containsExactly(marker, sensor)
        assertThat(store.list().all { it.interrupted && it.report?.samples == 0 }).isTrue()
        assertThat(store.list().single { it.id == marker }.markerCount).isEqualTo(1)
        assertThat(store.replay(marker)).isEqualTo(store.report(marker))
        val bytes = ByteArrayOutputStream()
        store.export(bytes)
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            val files = generateSequence { zip.nextEntry }.associate { it.name to String(zip.readBytes()) }
            assertThat(files.getValue("$sensor/sensors.ndjson")).isEqualTo("{}\n")
            assertThat(Json.decodeFromString<DriveMarker>(files.getValue("$marker/markers.ndjson")))
                .isEqualTo(DriveMarker(500, DriveEvent.Turn))
        }
    }

    @Test fun oldReferenceAndRepeatAreMigratedOnlyOnce() {
        for (name in listOf("reference", "repeat")) {
            File(directory, "$name.json").writeText(Json.encodeToString(FieldTrace.serializer(), FieldTrace(49_000, fixes)))
        }
        repeat(2) { store.recover() }
        assertThat(store.list()).hasSize(2)
        val second = store.list().single { it.referenceId != null }
        assertThat(store.report(second.id).accepted).isEqualTo(49)
    }
}

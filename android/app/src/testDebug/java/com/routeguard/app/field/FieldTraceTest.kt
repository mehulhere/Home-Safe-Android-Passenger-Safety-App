package com.routeguard.app.field

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FieldTraceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun reading(time: Long, index: Int) =
        FieldReading(time, time + 15, 0.0, index * 0.0001, 8.0, null, false)

    private val reference = FieldTrace(31_000L, (0..30).map { reading(it * 1_000L, it) })

    @Test fun localPairReplaysDetectorWithoutDispatchingItsEffectsAndSupportsDeletion() {
        val directory = folder.newFolder()
        val store = FieldArchive(directory)
        fun save(trace: FieldTrace, ref: String? = null): String {
            val id = store.begin(ref, 0, "Test", 35)
            store.append(id, trace.readings)
            store.finish(id, trace.durationMs)
            return id
        }
        val ref = save(reference)
        val repeat = save(reference, ref)
        assertThat(store.report(ref).accepted).isEqualTo(31)
        assertThat(store.report(repeat).maxDistanceMetres).isWithin(0.01).of(0.0)
        assertThat(store.report(repeat).alarmMs).isNull()
        store.delete(repeat)
        assertThat(store.list().single().id).isEqualTo(ref)

        val departure = reference.copy(readings = reference.readings.mapIndexed { index, reading ->
            reading.copy(latitude = (index - 3).coerceAtLeast(0) * 0.0001, mock = index == 9)
        })
        val report = store.report(save(departure, ref))
        assertThat(report.mock).isTrue()
        assertThat(report.suspicions).isAtLeast(1)
        assertThat(report.alarmMs).isNotNull()
        assertThat(report.maxDistanceMetres).isGreaterThan(200.0)
        store.deleteAll()
        assertThat(store.list()).isEmpty()
    }

    @Test fun replayRetainsRejectedReadingsAndChecksSignalLossDuringGaps() {
        val trace = FieldTrace(25_000, listOf(
            reading(1_000, 0),
            reading(1_000, 1),
            reading(4_000, 2).copy(accuracyMetres = 500.0),
            reading(5_000, 3).copy(receivedMs = 16_000),
            reading(21_000, 4),
        ))
        val report = trace.replay(reference.readings.map { it.fix().point })
        assertThat(report.samples).isEqualTo(5)
        assertThat(report.accepted).isEqualTo(2)
        assertThat(report.outages).isEqualTo(1)
        assertThat(report.alarmMs).isNull()
    }

    @Test fun gapBetweenOffRouteFixesRestartsSuspicionEvenWithNoInterveningFix() {
        val readings = listOf(0L, 1000L, 7000L).map { reading(it, 0).copy(latitude = .001, speedMetresPerSecond = 8.0) }
        val report = FieldTrace(7100, readings).replay(reference.readings.map { it.fix().point })
        assertThat(report.accepted).isEqualTo(3)
        assertThat(report.suspicions).isEqualTo(2)
        assertThat(report.alarmMs).isNull()
    }

    @Test fun existingRecordingsCannotBeSilentlyOverwritten() {
        val store = FieldArchive(folder.newFolder())
        val id = store.begin(null, 0, "Test", 35)
        store.append(id, reference.readings)
        store.finish(id, reference.durationMs)
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { store.finish(id, 10) }
        assertThat(store.report(id).durationMs).isEqualTo(reference.durationMs)
    }
}

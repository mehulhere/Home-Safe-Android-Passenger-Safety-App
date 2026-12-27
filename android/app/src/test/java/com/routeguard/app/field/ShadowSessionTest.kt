package com.routeguard.app.field

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShadowSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun revocationAndMeasurementTimeBoundBothEndsOfCollection() {
        val gate = ShadowGate(10)
        val item = ShadowSample(10, 20, "gyro")
        assertThat(gate.accepts(item.copy(elapsedNs = 9))).isFalse()
        assertThat(gate.accepts(item.copy(elapsedNs = 21))).isFalse()
        assertThat(gate.accepts(item)).isTrue()
        gate.stop()
        assertThat(gate.accepts(item)).isFalse()
        assertThat(gate.accepts(item.copy(elapsedNs = 25, receivedNs = 26))).isFalse()
    }

    @Test fun integratesWorldUpAcrossDeviceOrientationsAndAbstainsOnGaps() {
        val yaw = ShadowYaw()
        for (i in 0..100) {
            if (i in 62..72) continue
            val t = i * 20_000_000L
            fun vector(v: Double) = if (i < 25) listOf(0.0, v, 0.0) else listOf(v, 0.0, 0.0)
            yaw.observe(ShadowSample(t, t, "gravity", vector(9.81)))
            yaw.observe(ShadowSample(t, t + 5, "gyro", vector(.25)))
        }
        assertThat(yaw.between(0, 1_000_000_000, 1_010_000_000)!!).isWithin(1e-8).of(.25)
        assertThat(yaw.between(0, 1_000_000_000, 500_000_000)).isNull()
        assertThat(yaw.between(1_000_000_000, 2_000_000_000, 2_100_000_000)).isNull()
    }

    @Test fun receiverClockIsASeparateUnknownAndBadGeometryCannotProduceVelocity() {
        val directions = listOf(
            doubleArrayOf(.8, 0.0, -.6), doubleArrayOf(-.8, 0.0, -.6),
            doubleArrayOf(0.0, .6, -.8), doubleArrayOf(0.0, -.6, -.8),
            doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(.6, -.8, 0.0),
        )
        val rows = directions.map { d -> VelocityRow(d + 1.0, 8*d[0] - 2*d[1] + d[2] + 750.0, .1) }
        val v = checkNotNull(solveVelocity(rows, .3))
        for ((i, expected) in listOf(8.0, -2.0, 1.0).withIndex()) assertThat(v[i]).isWithin(1e-7).of(expected)
        assertThat(solveVelocity(rows.take(4), .3)).isNull()
        assertThat(solveVelocity(List(8) { rows.first() }, .3)).isNull()
        val gnss = ShadowGnss(0)
        val raw = ShadowSample(10, 20, "gnss", clock = ShadowClock(10, 0))
        assertThat(gnss.observe(raw)?.status).isEqualTo("epoch_time")
        gnss.anchor(FieldReading(0, 0, 0.0, 0.0, 1.0, 4.0, false))
        val unsupported = gnss.observe(raw.copy(clock = ShadowClock(10, 1, elapsedNs = 10)))
        assertThat(unsupported?.status).isEqualTo("no_usable_broadcast_signals")
        assertThat(unsupported?.agreed()).isNull()
    }

    @Test fun recoveredShadowFilesStayPrivateUntilExportAndFollowTripDeletion() {
        val root = folder.newFolder()
        val store = FieldArchive(root)
        val id = store.beginProtected(1L, "emulated", 35, "????")
        val dir = store.shadowDirectory(id, 100L)
        val logs = listOf("shadow.ndjson", "sensors.ndjson", "passive.ndjson", "velocity.ndjson")
        logs.forEach { File(dir, it).writeText("{}\n{") }
        store.append(id, listOf(FieldReading(3, 4, .0, .0, 4.0, 8.0, true)))
        store.recover()
        assertThat(store.list().single().interrupted).isTrue()
        assertThat(store.list().single().shadow?.status).isEqualTo("incomplete")
        logs.forEach { assertThat(File(dir, it).readText()).isEqualTo("{}\n") }
        val bytes = ByteArrayOutputStream()
        store.export(bytes)
        val paths = ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            generateSequence { zip.nextEntry?.name }.toList()
        }
        assertThat(paths).containsAtLeastElementsIn(logs.map { "$id/$it" })
        store.delete(id)
        assertThat(dir.exists()).isFalse()
    }
}

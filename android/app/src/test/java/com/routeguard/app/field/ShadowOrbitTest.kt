package com.routeguard.app.field

import android.location.GnssNavigationMessage
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.*
import org.junit.Test

class ShadowOrbitTest {
    // Independent Android word fixture. Circular orbit, sqrt(A)=5153.5, i=45°, node=0 at week start.
    // Epoch clock has af0=-60, TGD=-3, af1=-1234 in broadcast units.
    private fun frame(number: Int, modify: (IntArray) -> Unit = {}): ShadowNavigation {
        val words = IntArray(10)
        words[0] = 0x8b shl 22
        words[1] = (number shl 13) or (number shl 8)
        val issue = 217 shl 22
        when (number) {
            1 -> {
                words[6] = 0xfd shl 6
                words[7] = issue
                words[8] = (-1234 and 0xffff) shl 6
                words[9] = (-60 and 0x3fffff) shl 8
            }
            2 -> {
                words[2] = issue
                words[7] = 0xa1 shl 6
                words[8] = 0x0c0000 shl 6
            }
            3 -> {
                words[4] = 0x20 shl 6
                words[9] = issue
            }
        }
        modify(words)
        val buffer = ByteBuffer.allocate(40)
        words.forEach { buffer.putInt(it) }
        return ShadowNavigation(
            5, GnssNavigationMessage.TYPE_GPS_L1CA, -1, number, GnssNavigationMessage.STATUS_PARITY_PASSED,
            Base64.getEncoder().encodeToString(buffer.array()),
        )
    }

    @Test
    fun circularOrbitAtAscendingNodeMatchesAnalyticVelocityAndSignedClockAtWeekBoundary() {
        val orbit = ShadowOrbit()
        for (number in 1..3) orbit.ingest(frame(number), 1L)
        val state = requireNotNull(orbit.state(5, 0.0, 1L))
        assertThat(state.ecef).usingTolerance(1e-6).containsExactly(26558562.25, 0.0, 0.0).inOrder()
        // sqrt(mu/A) projected onto east and up, subtracting Earth rotation only from east.
        assertThat(state.velocity).usingTolerance(1e-6).containsExactly(0.0, 802.695026746, 2739.375967324).inOrder()
        assertThat(state.clockM).isWithin(1e-9).of(-7.95729928929)
        assertThat(state.driftMps).isWithin(1e-9).of(-0.04205775135)
        val before = requireNotNull(orbit.state(5, 604799.99, 1L))
        assertThat(before.ecef[2]).isWithin(.001).of(-27.39375967)
    }

    @Test
    fun derivativesMatchFiniteDifferencesForEccentricOrbitWithSignedHarmonics() {
        val orbit = ShadowOrbit()
        orbit.ingest(frame(1) { it[8] = it[8] or (0xfe shl 22) }, 1L)
        orbit.ingest(frame(2) {
            it[2] = it[2] or (0xff30 shl 6)
            it[3] = (45 shl 14) or (0xa3 shl 6)
            it[4] = 0x239aba shl 6
            it[5] = (321 shl 14) or (5 shl 6)
            it[6] = 0x234567 shl 6
            it[7] = it[7] or (0xfdff shl 14)
        }, 1L)
        orbit.ingest(frame(3) {
            it[2] = (420 shl 14) or (0xe2 shl 6)
            it[4] = it[4] or (0xfe32 shl 14)
            it[6] = (1300 shl 14) or (0x21 shl 6)
            it[8] = 0xffba15 shl 6
            it[9] = it[9] or (0x3eca shl 8)
        }, 1L)
        fun at(t: Double) = requireNotNull(orbit.state(5, t, 60_000_000_000L))
        val left = at(59.95)
        val right = at(60.05)
        val center = at(60.0)
        for (i in 0..2) {
            assertThat(center.velocity[i]).isWithin(.00001).of((right.ecef[i] - left.ecef[i]) * 10)
        }
        assertThat(center.driftMps).isWithin(1e-9).of((right.clockM - left.clockM) * 10)
    }

    @Test
    fun rejectsIncompleteUnhealthyStaleInconsistentAndMalformedSubframes() {
        val orbit = ShadowOrbit()
        orbit.ingest(frame(1), 1L)
        orbit.ingest(frame(2), 1L)
        val third = frame(3)
        for (invalid in listOf(
            third.copy(status = GnssNavigationMessage.STATUS_UNKNOWN),
            third.copy(dataBase64 = "!".repeat(56)),
            third.copy(dataBase64 = Base64.getEncoder().encodeToString(Base64.getDecoder().decode(third.dataBase64) + 0.toByte())),
            third.copy(type = GnssNavigationMessage.TYPE_GPS_L2CNAV),
            frame(3) { it[9] = 218 shl 22 },
        )) {
            orbit.ingest(invalid, 2L)
            assertThat(orbit.state(5, 0.0, 2L)).isNull()
        }
        orbit.ingest(third.copy(status = GnssNavigationMessage.STATUS_PARITY_REBUILT), 3L)
        assertThat(orbit.state(5, 0.0, 3L)).isNotNull()
        orbit.ingest(third.copy(submessageId = 2), 4L)
        assertThat(orbit.state(5, 0.0, 4L)).isNotNull()
        assertThat(orbit.state(5, 0.0, 2L)).isNull()
        assertThat(orbit.state(6, 0.0, 3L)).isNull()
        assertThat(orbit.state(5, 7201.0, 7_201_000_000_000L)).isNull()
        assertThat(orbit.state(5, 400.0, 3L)).isNull()
        assertThat(orbit.state(5, Double.NaN, 3L)).isNull()
        orbit.ingest(frame(1) { it[2] = 1 shl 8 }, 4L)
        assertThat(orbit.state(5, 0.0, 4L)).isNull()
        orbit.ingest(frame(1) { it[1] = it[1] or (1 shl 12) }, 5L)
        assertThat(orbit.state(5, 0.0, 5L)).isNull()
    }

    @Test
    fun delayedEpochUsesOnlyAFreshPrecedingAnchor() {
        val gnss = ShadowGnss(0)
        fun epoch(ms: Long): String? {
            val ns = ms * 1_000_000
            return gnss.observe(ShadowSample(ns, 10_000_000_000, "gnss",
                clock = ShadowClock(ns, 0, elapsedNs = ns)))?.status
        }
        for (ms in listOf(500L, 1_000L, 9_000L)) {
            gnss.anchor(FieldReading(ms, ms, .0, .0, 4.0, 8.0, true))
        }
        assertThat(epoch(499)).isEqualTo("anchor")
        assertThat(epoch(6_000)).isEqualTo("no_usable_broadcast_signals")
        assertThat(epoch(6_001)).isEqualTo("anchor")
        assertThat(epoch(9_000)).isEqualTo("no_usable_broadcast_signals")
    }

    @Test
    fun broadcastFramesThroughVelocitySolveRecoverMotionAndAbstainOnSlipsAndClockChanges() {
        // Eight circular, polar orbits. Independent forward geometry and finite-difference rates.
        val gnss = ShadowGnss(0)
        val sky = listOf(-42 to 0, 42 to 0, 0 to 42, 0 to -42, 0 to 0, 25 to 25, -20 to 27, 10 to -27)
        for ((index, direction) in sky.withIndex()) {
            for (number in 1..3) {
                val msg = frame(number) { words ->
                    fun angle(word: Int, degrees: Int) {
                        val bits = (degrees * 2147483648.0 / 180.0).roundToInt()
                        words[word] = (bits ushr 24) shl 6
                        words[word + 1] = (bits and 0xffffff) shl 6
                    }
                    when (number) {
                        1 -> { words[6] = 0; words[8] = 0; words[9] = 0 }
                        2 -> angle(3, direction.second)
                        3 -> { angle(2, direction.first); angle(4, 90) }
                    }
                }.copy(svid = index + 1)
                gnss.observe(ShadowSample(1, 1, "navigation", navigation = msg))
            }
        }
        gnss.anchor(FieldReading(0, 0, .0, .0, 4.0, 8.0, true))
        fun epoch(tick: Int, flags: Int = 1, discontinuity: Int = 0): ShadowSolution {
            val signals = sky.mapIndexed { i, (longitude, latitude) ->
                fun distance(s: Double): Double {
                    val time = s + 60.0
                    val a = 26558562.25
                    val u = Math.toRadians(latitude.toDouble()) + sqrt(3.986005e14 / a.pow(3)) * time
                    var range = 22e6
                    repeat(3) {
                        val omega = Math.toRadians(longitude.toDouble()) - 7.2921151467e-5 * (time + range/299792458.0)
                        val x = a*cos(u)*cos(omega) - 6378137
                        val y = a*cos(u)*sin(omega) - 7.5*s
                        val z = a*sin(u) + 2.5*s
                        range = sqrt(x*x + y*y + z*z)
                    }
                    return range + 235.0*s
                }
                ShadowMeasurement(i + 1, 1, carrierFrequencyHz = 1575.42e6, cn0DbHz = 35.0,
                    rateMps = (distance(tick+.01) - distance(tick-.01)) / .02, rateUncertaintyMps = .1,
                    adrMetres = distance(tick.toDouble()), adrUncertaintyMetres = .02,
                    adrState = flags, state = 9, receivedSvTimeNs = (60 + tick) * 1_000_000_000L)
            }
            val ns = (tick+1) * 1_000_000_000L
            return checkNotNull(gnss.observe(ShadowSample(ns, ns, "gnss",
                clock = ShadowClock(ns, discontinuity, ns), measurements = signals)))
        }
        assertThat(epoch(0).agreed()).isNull()
        val velocity = checkNotNull(epoch(1).agreed())
        assertThat(velocity.eastMps).isWithin(.02).of(7.5)
        assertThat(velocity.northMps).isWithin(.02).of(-2.5)
        assertThat(velocity.elapsedMs).isEqualTo(1500)
        assertThat(epoch(2, flags = 5).status).isEqualTo("phase_unavailable")
        assertThat(epoch(3, discontinuity = 1).status).isEqualTo("clock_or_gap")
    }
}

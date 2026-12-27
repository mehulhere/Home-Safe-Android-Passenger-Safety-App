package com.routeguard.app.field

import android.location.GnssNavigationMessage
import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** ECEF at GPS transmission time. Clock fields are SV minus GPS, L1 C/A, in metres and m/s. */
internal data class ShadowSatelliteState(
    val ecef: DoubleArray,
    val velocity: DoubleArray,
    val clockM: Double,
    val driftMps: Double,
)

/**
 * GPS LNAV only. IS-GPS-200N, Fig 20-1, Tables 20-I/III/IV and §20.3.3.3.3.
 * Bit offsets follow Google's GpsNavigationMessageStore convention: zero-based, counting parity,
 * excluding the two high padding bits of each Android big-endian word. Android checks parity.
 */
internal class ShadowOrbit {
    private val frames = Array(32) { arrayOfNulls<Frame>(3) }

    private class Frame(val receiptNs: Long, private val words: IntArray) {
        // All fields fit one 30-bit word except the split 8+24 bit orbital parameters.
        fun bits(offset: Int, width: Int) =
            (words[offset / 30] ushr (30 - offset % 30 - width)) and ((1 shl width) - 1)

        fun signed(offset: Int, width: Int, exponent: Int): Double {
            val shift = 32 - width
            return Math.scalb(((bits(offset, width) shl shift) shr shift).toDouble(), exponent)
        }

        private fun split(offset: Int) = (bits(offset, 8) shl 24) or bits(offset + 14, 24)
        fun unsigned32(offset: Int, exponent: Int) = Math.scalb((split(offset).toLong() and 0xffffffffL).toDouble(), exponent)
        fun angle(offset: Int) = Math.scalb(split(offset).toDouble(), -31) * PI
    }

    fun ingest(nav: ShadowNavigation, elapsedNs: Long) {
        if (nav.type != GnssNavigationMessage.TYPE_GPS_L1CA || nav.svid !in 1..32 ||
            nav.submessageId !in 1..3 || elapsedNs < 0 || nav.dataBase64.length !in 54..56 ||
            (nav.status != GnssNavigationMessage.STATUS_PARITY_PASSED &&
                nav.status != GnssNavigationMessage.STATUS_PARITY_REBUILT)
        ) return
        val bytes = try {
            Base64.getDecoder().decode(nav.dataBase64)
        } catch (_: IllegalArgumentException) {
            return
        }
        if (bytes.size != 40) return
        val buffer = ByteBuffer.wrap(bytes)
        val frame = Frame(elapsedNs, IntArray(10) { buffer.int })
        if (frame.bits(0, 8) != 0x8b || frame.bits(49, 3) != nav.submessageId || frame.bits(30, 17) >= 100800) return
        val set = frames[nav.svid - 1]
        val index = nav.submessageId - 1
        if ((set[index]?.receiptNs ?: -1) <= elapsedNs) set[index] = frame
    }

    fun state(svid: Int, transmitSecondsOfWeek: Double, elapsedNs: Long): ShadowSatelliteState? {
        // Clock correction can push a transmission just across a GPS week boundary.
        if (svid !in 1..32 || transmitSecondsOfWeek !in -1.0..604801.0) return null
        val set = frames[svid - 1]
        val one = set[0] ?: return null
        val two = set[1] ?: return null
        val three = set[2] ?: return null
        val issue = one.bits(210, 8) // Eight low bits of IODC must match both IODEs.
        if (one.bits(76, 6) != 0 || one.bits(72, 4) == 15 ||
            two.bits(60, 8) != issue || three.bits(270, 8) != issue
        ) return null
        val t = transmitSecondsOfWeek
        for (frame in set) {
            if (frame == null || elapsedNs < frame.receiptNs || frame.bits(47, 1) != 0) return null
            val age = (elapsedNs - frame.receiptNs) / 1e9
            // HOW refers to the next subframe boundary. Allow receiver buffering, reject old replays.
            if (age > 7200 || abs(weekDelta(t - frame.bits(30, 17) * 6.0 - age)) > 120) return null
        }
        val toe = two.bits(270, 16) * 16.0
        val toc = one.bits(218, 16) * 16.0
        val tk = weekDelta(t - toe)
        val tc = weekDelta(t - toc)
        // Conservative two-hour half-window even if the extended-fit bit is set.
        if (toe >= WEEK || toc >= WEEK || abs(tk) > 7200 || abs(tc) > 7200) return null
        val rootA = two.unsigned32(226, -19)
        val e = two.unsigned32(166, -33)
        if (rootA !in 5000.0..5300.0 || e > .03) return null
        val a = rootA * rootA
        val n = sqrt(3.986005e14 / (a * a * a)) + two.signed(90, 16, -43) * PI
        val mean = two.angle(106) + n * tk
        var eccentric = mean
        repeat(5) { eccentric += (mean - eccentric + e * sin(eccentric)) / (1 - e * cos(eccentric)) }
        val denominator = 1 - e * cos(eccentric)
        val eccentricRate = n / denominator
        val beta = sqrt(1 - e * e)
        val phi = atan2(beta * sin(eccentric), cos(eccentric) - e) + three.angle(196)
        val phiRate = eccentricRate * beta / denominator
        val s = sin(2 * phi)
        val c = cos(2 * phi)
        val cus = two.signed(210, 16, -29)
        val cuc = two.signed(150, 16, -29)
        val crs = two.signed(68, 16, -5)
        val crc = three.signed(180, 16, -5)
        val cis = three.signed(120, 16, -29)
        val cic = three.signed(60, 16, -29)
        val inclinationRate = three.signed(278, 14, -43) * PI
        val nodeRate = three.signed(240, 24, -43) * PI - EARTH_RATE
        val u = phi + cus * s + cuc * c
        val r = a * denominator + crs * s + crc * c
        val i = three.angle(136) + inclinationRate * tk + cis * s + cic * c
        val node = three.angle(76) + nodeRate * tk - EARTH_RATE * toe
        val du = phiRate * (1 + 2 * (cus * c - cuc * s))
        val dr = a * e * sin(eccentric) * eccentricRate + 2 * phiRate * (crs * c - crc * s)
        val di = inclinationRate + 2 * phiRate * (cis * c - cic * s)
        val x = r * cos(u)
        val y = r * sin(u)
        val dx = dr * cos(u) - y * du
        val dy = dr * sin(u) + x * du
        val projected = y * cos(i)
        val projectedRate = dy * cos(i) - y * sin(i) * di
        val position = doubleArrayOf(
            x * cos(node) - projected * sin(node),
            x * sin(node) + projected * cos(node),
            y * sin(i),
        )
        val velocity = doubleArrayOf(
            dx * cos(node) - projectedRate * sin(node) - nodeRate * position[1],
            dx * sin(node) + projectedRate * cos(node) + nodeRate * position[0],
            dy * sin(i) + projected * di,
        )
        val af0 = one.signed(270, 22, -31)
        val af1 = one.signed(248, 16, -43)
        val af2 = one.signed(240, 8, -55)
        val groupDelay = one.signed(196, 8, -31)
        val relativity = -4.442807633e-10 * e * rootA
        val clock = af0 + tc * (af1 + tc * af2) + relativity * sin(eccentric) - groupDelay
        val drift = af1 + 2 * tc * af2 + relativity * cos(eccentric) * eccentricRate
        return ShadowSatelliteState(position, velocity, clock * LIGHT_SPEED, drift * LIGHT_SPEED)
    }

    private fun weekDelta(seconds: Double) = Math.IEEEremainder(seconds, WEEK)

    private companion object {
        const val WEEK = 604800.0
        const val EARTH_RATE = 7.2921151467e-5
        const val LIGHT_SPEED = 299792458.0
    }
}

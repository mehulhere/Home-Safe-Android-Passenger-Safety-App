package com.routeguard.app.field

import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RollingMotionTest {
    private val model = RollingMotion.load(File("src/main/assets/shadow/rolling.bin").inputStream())

    // Golden values from -model.decision_function(rolling.features(rows, 0.0)).
    // The two simulated satellite channels were both set to our single observation.
    @Test fun syntheticDriftOnBothSidesOfFrozenThreshold() {
        fun drift(distance: Double, start: Int, speed: Double) = Array(61) { i ->
            val t = i.toDouble()
            doubleArrayOf(
                distance * ((t - start) / 10).coerceIn(0.0, 1.0) + .1 * sin(t),
                speed * sin(2 * t), .01 * cos(2 * t), 2.0 + i % 3, .1 * cos(t),
            )
        }
        assertEquals(8.0, RollingMotion.THRESHOLD, 0.0)
        assertEquals(7.9912201950199035, model.margin(drift(20.0, 26, .2)), 1e-12)
        val window = drift(22.0, 27, .3)
        assertEquals(8.000659994395505, model.margin(window), 1e-12)
        window[59][4] = 1000.0
        window[60][4] = Double.NaN
        assertEquals(8.000659994395505, model.margin(window), 1e-12)
    }

    @Test fun mirroredTurnAndMissingEpochs() {
        for (side in listOf(-1.0, 1.0)) {
            val window = Array(61) { i ->
                val speed = if (i in 26..35) 2.0 else 0.0
                val lateral = 2.0 * (i - 25).coerceIn(0, 10) - .5 * speed
                val gyro = when (i) {
                    26 -> .24
                    36 -> -.24
                    else -> 0.0
                }
                doubleArrayOf(side * lateral, side * speed, side * gyro, 4.0 + i % 3, side * speed)
            }
            assertEquals(-3.2859500070446934, model.margin(window), 1e-12)
            for (i in window.indices) {
                if (i % 7 == 0) window[i][4] = Double.NaN
                if (i % 11 == 0) window[i][2] = Double.NaN
            }
            assertEquals(-3.3303485141476483, model.margin(window), 1e-12)
            window.forEach { it[4] = Double.NaN }
            assertEquals(-2.8713161548466632, model.margin(window), 1e-12)
        }
    }

    @Test fun invalidInputCannotProduceAMargin() {
        assertThrows(IllegalArgumentException::class.java) { model.margin(Array(60) { DoubleArray(5) }) }
        assertThrows(IllegalArgumentException::class.java) { model.margin(Array(61) { DoubleArray(6) }) }
        val window = Array(61) { DoubleArray(5) }
        window[20][1] = Double.NaN
        assertThrows(IllegalArgumentException::class.java) { model.margin(window) }
    }
}

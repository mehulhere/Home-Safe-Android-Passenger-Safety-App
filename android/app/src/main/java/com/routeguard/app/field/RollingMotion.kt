package com.routeguard.app.field

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.abs

/** Frozen five-20261227 rolling.py. Positive margins favor the study's class 0. */
internal class RollingMotion private constructor(
    private val baseline: Double,
    private val trees: List<Array<Node>>,
) {
    private class Node(val feature: Int, val left: Int, val right: Int, val value: Double)

    /** One row per second: signed lateral offset, transverse GPS speed, route-relative
     * gyro rotation, accuracy, transverse satellite speed. Missing gyro/satellite = NaN. */
    fun margin(window: Array<DoubleArray>): Double {
        require(window.size == 61 && window.all { it.size == 5 })
        val features = FloatArray(100)
        extract(window, 60, features, 0)
        extract(window, 30, features, 50)
        require(features.all { it.isFinite() })
        var score = baseline
        for (tree in trees) {
            var node = tree[0]
            while (node.feature != LEAF) {
                node = tree[if (features[node.feature] <= node.value) node.left else node.right]
            }
            score += node.value
        }
        return -score
    }

    private fun extract(rows: Array<DoubleArray>, period: Int, out: FloatArray, offset: Int) {
        val start = 60 - period
        // Late.java writes float32 rows. The signed channels promote to double in NumPy.
        val side = if (rows.last()[0].toFloat() >= 0f) 1.0 else -1.0
        fun channel(column: Int, from: Int = 0, through: Int = period) =
            DoubleArray(through - from + 1) { rows[start + from + it][column].toFloat() * side }
        val lateral = channel(0)
        val gps = channel(1)
        val gyro = channel(2, from = 1) // rotation over each interval
        val satellite = channel(4, through = period - 2) // two-second delivery delay
        val gyroCoverage = gyro.count { it.isFinite() }.toDouble() / period
        val satCoverage = satellite.count { it.isFinite() }.toDouble() / satellite.size
        val observed = DoubleArray(period + 1)
        val rotation = DoubleArray(period)
        val satDistance = DoubleArray(satellite.size)
        val satIntervals = IntArray(satellite.size)
        for (i in 1..period) {
            observed[i] = observed[i - 1] + (gps[i] + gps[i - 1]) * .5
            if (!gyro[i - 1].isFinite()) gyro[i - 1] = 0.0
            rotation[i - 1] = (if (i == 1) 0.0 else rotation[i - 2]) + gyro[i - 1]
        }
        for (i in 1 until satellite.size) {
            satDistance[i] = satDistance[i - 1]
            satIntervals[i] = satIntervals[i - 1]
            if (satellite[i - 1].isFinite() && satellite[i].isFinite()) {
                satDistance[i] += (satellite[i - 1] + satellite[i]) * .5
                satIntervals[i]++
            }
        }
        for (i in satellite.indices) if (!satellite[i].isFinite()) satellite[i] = 0.0

        var next = offset
        fun add(value: Double) { out[next++] = value.toFloat() }
        fun DoubleArray.meanAbs(from: Int = 0): Double {
            var sum = 0.0
            for (i in from until size) sum += abs(this[i])
            return sum / (size - from)
        }
        fun DoubleArray.peak() = maxOf { abs(it) }
        add(lateral.meanAbs())
        add(lateral.min())
        add(lateral.max())
        add(lateral.last())
        add(lateral.count { it > 8 }.toDouble() / lateral.size)
        var accuracy = 0f
        for (i in start..60) accuracy += abs(rows[i][3].toFloat())
        add((accuracy / lateral.size).toDouble())
        add(gyroCoverage)
        add(satCoverage)
        // Integrated distances include a synthetic zero for interval lookups only.
        add(gps.meanAbs())
        add(gps.peak())
        add(observed.peak())
        add(observed.meanAbs(1))
        add(gyro.meanAbs())
        add(gyro.peak())
        add(rotation.peak())
        add(rotation.meanAbs())
        add(satellite.meanAbs())
        add(satellite.peak())
        add(satDistance.peak())
        add(satDistance.meanAbs(1))
        fun errors(length: Int, difference: (Int) -> Double) {
            val values = DoubleArray(length) { difference(it + 1) }
            add(values.peak())
            add(values.meanAbs())
        }
        errors(period) { lateral[it] - lateral[0] - observed[it] }
        errors(period - 2) { lateral[it] - lateral[0] - satDistance[it] }
        errors(period - 2) { satDistance[it] - observed[it] }

        for (k in intArrayOf(2, 5, 10)) {
            fun changes(series: DoubleArray) = DoubleArray(series.size - k) { series[it + k] - series[it] }
            fun opposingPair(series: DoubleArray): Double {
                var best = 0.0
                for (i in k until series.size) {
                    val a = series[i]
                    val b = series[i - k]
                    if (a * b < 0) best = maxOf(best, minOf(abs(a), abs(b)))
                }
                return best
            }
            val turn = changes(rotation)
            val change = changes(gps)
            add(opposingPair(turn))
            add(opposingPair(change))
            add(turn.peak())
            add(change.peak())
            val gap = changes(lateral)
            val a = gap.indices.maxBy { gap[it] }
            val b = (0 until gap.size - 2).maxBy { gap[it] }
            add(gap[a])
            add(observed[a + k] - observed[a])
            add(satDistance[b + k] - satDistance[b])
            add((satIntervals[b + k] - satIntervals[b]).toDouble())
        }
        check(next == offset + 50)
    }

    companion object {
        const val THRESHOLD = 8.0
        private const val LEAF = 255

        fun load(input: InputStream): RollingMotion = DataInputStream(input.buffered()).use { stream ->
            require(stream.readInt() == 0x48535231) // HSR1
            fun number() = stream.readDouble().also { require(it.isFinite()) }
            require(number() == THRESHOLD)
            val baseline = number()
            val trees = List(135) {
                val size = stream.readUnsignedByte().also { require(it in 1..29) }
                Array(size) { index ->
                    val feature = stream.readUnsignedByte()
                    require(feature == LEAF || feature < 100)
                    fun child() = stream.readUnsignedByte().also { require(it in (index + 1) until size) }
                    if (feature == LEAF) Node(feature, -1, -1, number())
                    else Node(feature, child(), child(), number())
                }
            }
            require(stream.read() == -1)
            RollingMotion(baseline, trees)
        }
    }
}

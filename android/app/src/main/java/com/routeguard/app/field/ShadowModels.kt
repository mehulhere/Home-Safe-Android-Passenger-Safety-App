package com.routeguard.app.field

import java.io.DataInputStream
import java.io.InputStream
import kotlinx.serialization.Serializable

@Serializable
internal data class ShadowReview(
    val jointLower: Double,
    val jointUpper: Double,
    val protectLower: Double,
    val protectUpper: Double,
    val eligible: Boolean,
    val verdict: String,
)

internal data class ShadowMargins(
    val motion: Double,
    val jointLower: Double,
    val jointUpper: Double,
    val protectLower: Double,
    val protectUpper: Double,
) {
    /** An ambiguous bound must never suppress a proposal. The witness coverage gate
     * is checked before producing margins. Scores are uncalibrated logit margins. */
    fun review(quiet: Double): ShadowReview {
        val verdict = when {
            quiet <= 0.12 -> "ineligible"
            protectUpper < -6 || (motion < -5 && jointUpper < -5) -> "reject"
            protectLower >= -6 && (motion >= -5 || jointLower >= -5) -> "retain"
            else -> "ambiguous"
        }
        return ShadowReview(jointLower, jointUpper, protectLower, protectUpper, quiet > 0.12, verdict)
    }
}

/** Numerical trees only. See simulation/shadow/export.py for provenance and parity checks. */
internal class ShadowModels private constructor(private val folds: List<Fold>) {
    private class Node(val feature: Int, val left: Int, val right: Int, val value: Double)
    private class Fold(val motion: Forest, val joint: Forest, val protect: Forest)
    private class Forest(val baseline: Double, val trees: List<Array<Node>>) {
        // Negative feature numbers are unobserved non-motion columns. Explore BOTH
        // branches for each such split. Per-tree extrema can represent incompatible
        // completions, so the interval may be too wide, never too narrow.
        private fun bound(tree: Array<Node>, i: Int, x: FloatArray, upper: Boolean): Double {
            val node = tree[i]
            if (node.feature == LEAF) return node.value
            if (node.feature < 0) {
                val left = bound(tree, node.left, x, upper)
                val right = bound(tree, node.right, x, upper)
                return if (upper) maxOf(left, right) else minOf(left, right)
            }
            val child = if (x[node.feature] <= node.value) node.left else node.right
            return bound(tree, child, x, upper)
        }

        fun score(x: FloatArray, upper: Boolean = false): Double {
            var margin = baseline
            for (tree in trees) margin += bound(tree, 0, x, upper)
            return margin
        }
    }

    // The study's features were cast to float32 before entering the trees.
    fun margins(features: FloatArray): ShadowMargins {
        require(features.size == 76 && features.all { it.isFinite() })
        fun mean(value: (Fold) -> Double) = folds.sumOf(value) / folds.size
        return ShadowMargins(
            mean { it.motion.score(features) },
            mean { it.joint.score(features) }, mean { it.joint.score(features, true) },
            mean { it.protect.score(features) }, mean { it.protect.score(features, true) },
        )
    }

    companion object {
        private const val LEAF = 255

        fun load(input: InputStream): ShadowModels = DataInputStream(input.buffered()).use { stream ->
            require(stream.readInt() == 0x48535732) // HSW2
            fun forest(iterations: Int, offset: Int): Forest {
                val baseline = stream.readDouble().also { require(it.isFinite()) }
                return Forest(baseline, List(iterations) {
                    val size = stream.readUnsignedByte().also { require(it in 1..23) }
                    Array(size) { index ->
                        val feature = stream.readUnsignedByte()
                        require(feature == LEAF || feature < 76 + offset)
                        fun child() = stream.readUnsignedByte().also { require(it in (index + 1) until size) }
                        fun value() = stream.readDouble().also { require(it.isFinite()) }
                        if (feature == LEAF) Node(LEAF, -1, -1, value())
                        else Node(feature - offset, child(), child(), value())
                    }
                })
            }
            val folds = List(9) { Fold(forest(96, 0), forest(96, 16), forest(180, 16)) }
            require(stream.read() == -1)
            ShadowModels(folds)
        }
    }
}

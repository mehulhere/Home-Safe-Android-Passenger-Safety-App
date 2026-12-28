package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import org.junit.Test

class RouteProgressTest {
    private val metresPerDegree = 6_371_000.0 * PI / 180.0
    private fun point(east: Double, north: Double = 0.0) =
        GeoPoint(north / metresPerDegree, east / metresPerDegree)

    private val line = listOf(point(0.0), point(2_000.0))

    private inner class Trip(route: List<GeoPoint> = line) {
        val index = RouteIndex(route)
        val progress = RouteProgress()
        var time = 0L

        fun step(
            east: Double,
            north: Double = 0.0,
            accuracy: Double = 8.0,
            speed: Double? = 8.0,
            interval: Long = 3_500,
        ): Boolean {
            time += interval
            val fix = LocationFix(point(east, north), time, accuracy, speed, 0)
            return progress.observe(fix, index.nearest(fix.point, fix.accuracyMetres))
        }
    }

    @Test
    fun sustainedBacktrackingConfirmsAtBothCadences() {
        for (interval in listOf(1_000L, 3_500L)) {
            val trip = Trip()
            val alarm = (0..30).firstOrNull { i ->
                trip.step(1_500.0 - i * interval * 0.008, speed = null, interval = interval)
            }
            assertThat(alarm).isNotNull()
            assertThat(alarm!! * interval).isIn(12_000L..25_000L)
        }
    }

    @Test
    fun skippedFixDoesNotRepeatDirectionOrReplaceTheSampledHistory() {
        for (kind in listOf(TravelEvidence.Backtracking, TravelEvidence.Parallel)) {
            val trip = Trip()
            val reverse = kind == TravelEvidence.Backtracking
            fun east(i: Int) = if (reverse) 1500.0 - 28 * i else 100.0 + 28 * i
            val north = if (reverse) 0.0 else 22.0
            for (i in 0..13) trip.step(east(i), north)
            assertThat(trip.progress.evidence).isEqualTo(kind)
            assertThat(trip.step(east(13) + 45, -north, interval = 1_000)).isFalse()
            assertThat(trip.progress.evidence).isEqualTo(TravelEvidence.None)
            assertThat(trip.step(east(14), north, interval = 1_500)).isTrue()
            assertThat(trip.progress.evidence).isEqualTo(kind)
        }
    }

    @Test
    fun consistentOneSecondFixesStillSupportContactEvidenceInsideTheCorridor() {
        for (reverse in listOf(true, false)) {
            val machine = SafetyStateMachine(line)
            val policy = AutomaticContactPolicy()
            for (second in 1..91) {
                val position = if (reverse) point(1200.0 - 8 * second) else point(8.0 * second, 22.0)
                policy.observe(machine.accept(LocationFix(position, second * 1_000L, 8.0, 8.0, 0)))
            }
            assertThat(policy.eligible).isTrue()
        }
    }

    @Test
    fun briefReversalAndJitterWhileStationaryAreInsufficient() {
        val trip = Trip()
        repeat(4) { assertThat(trip.step(500.0 - 20 * it)).isFalse() }
        repeat(30) { assertThat(trip.step(440.0 + 20 * it)).isFalse() }
        repeat(40) { assertThat(trip.step(1_020.0 + it % 5, 20.0, speed = null)).isFalse() }
    }

    @Test
    fun aSingleAlongRoadJumpWithSmallDriftDoesNotProveReversal() {
        val trip = Trip()
        for (east in listOf(500.0, 496.0, 492.0, 390.0, 386.0, 382.0, 500.0)) {
            assertThat(trip.step(east, speed = null)).isFalse()
        }
    }

    @Test
    fun movingAlongsideEitherSideOfTheRouteSurvivesOccasionalNoisyFixes() {
        for (side in listOf(-1, 1)) {
            val trip = Trip()
            val alarm = (0..20).firstOrNull { i ->
                val offset = if (i % 7 == 0) 7.0 else 20.0 + i % 5 - 2
                trip.step(100.0 + 28 * i, side * offset)
            }
            assertThat(alarm).isNotNull()
            assertThat(alarm!!).isAtLeast(10)
        }
    }

    @Test
    fun fastSamplingCannotTurnABriefPositionBiasIntoPersistentOffset() {
        val trip = Trip()
        repeat(100) { i ->
            val drift = if (i in 50..59) 55.0 else 5.0
            assertThat(trip.step(100.0 + i * 8, drift, interval = 1_000)).isFalse()
        }
    }

    @Test
    fun alternatingSidesOrImpreciseFixesDoNotProveAnAdjacentRoad() {
        val trip = Trip()
        repeat(30) { i ->
            assertThat(trip.step(50.0 + i * 28, if (i % 2 == 0) -20.0 else 20.0)).isFalse()
        }
        repeat(30) { i ->
            assertThat(trip.step(890.0 + i * 28, 20.0, accuracy = 15.0 + i % 11)).isFalse()
        }
    }

    @Test
    fun gapStopAndUncertainFixEachBreakEvidence() {
        for (interrupt in listOf<(Trip) -> Boolean>(
            { it.step(500.0, 22.0, interval = 5_001) },
            { it.step(500.0, 22.0, speed = 0.0) },
            { it.step(500.0, 22.0, accuracy = 30.0) },
        )) {
            val trip = Trip()
            repeat(10) { assertThat(trip.step(220.0 + it * 28, 22.0)).isFalse() }
            assertThat(interrupt(trip)).isFalse()
            repeat(10) { assertThat(trip.step(528.0 + it * 28, 22.0)).isFalse() }
        }
    }

    @Test
    fun travellingBackOnAPlannedReturnLegIsNotWrongWay() {
        val trip = Trip(listOf(point(0.0), point(600.0), point(600.0, 6.0), point(0.0, 6.0)))
        repeat(21) { assertThat(trip.step(it * 30.0)).isFalse() }
        repeat(21) { assertThat(trip.step(600.0 - it * 30, 2.0)).isFalse() }
    }

    @Test
    fun noisyLongReverseCanConfirmButNoisyParallelMotionCannot() {
        val trip = Trip()
        val detection = (0..17).firstOrNull { i ->
            trip.step(1500.0 - 27 * i, 10.0, accuracy = 23.0)
        }
        assertThat(detection).isNotNull()
        assertThat(detection!!).isAtLeast(6)
        val parallel = Trip()
        repeat(30) { i ->
            assertThat(parallel.step(400.0 + 27 * i, 20.0, accuracy = 23.0)).isFalse()
        }
    }

    @Test
    fun modestLaneShiftOnAnAlreadyOffsetRoadIsNotAParallelDeparture() {
        val trip = Trip()
        repeat(12) { i -> assertThat(trip.step(200.0 + 27 * i, 6.0)).isFalse() }
        repeat(24) { i -> assertThat(trip.step(524.0 + 27 * i, 14.0)).isFalse() }
    }

    @Test
    fun oneSideJumpThatSettlesInsideUncertaintyDoesNotProveAChangeOfRoad() {
        for (side in listOf(-1, 1)) {
            val trip = Trip()
            repeat(8) { i -> trip.step(100.0 + 28 * i, accuracy = 10.0) }
            repeat(17) { i ->
                assertThat(trip.step(324.0 + 28 * i, side * (18.0 + i % 2), accuracy = 10.0)).isFalse()
            }
            // The original observation eventually expires. Do not veto a persistent offset indefinitely.
            assertThat((17..24).any { i ->
                trip.step(324.0 + 28 * i, side * 18.0, accuracy = 10.0)
            }).isTrue()
        }
    }

    @Test
    fun gradualMovementOntoAParallelRoadStillQualifiesWithTheSameFinalOffset() {
        val trip = Trip()
        repeat(8) { i -> trip.step(100.0 + 28 * i, accuracy = 10.0) }
        val alarm = (0..16).firstOrNull { i ->
            trip.step(324.0 + i * 28, minOf(18.0, (i + 1) * 6.0), accuracy = 10.0)
        }
        assertThat(alarm).isNotNull()
    }

    @Test
    fun aClearOffsetBeyondReportedUncertaintyStillConfirmsAfterAnAbruptShift() {
        val trip = Trip()
        repeat(8) { i -> trip.step(100.0 + 28 * i, accuracy = 4.0) }
        val alarm = (0..13).firstOrNull { i -> trip.step(324.0 + 28 * i, 18.0, accuracy = 4.0) }
        assertThat(alarm).isNotNull()
    }

    @Test
    fun sustainedChangeFromTheRouteCanOvercomeModerateUncertaintyOnEitherSide() {
        for (side in listOf(-1, 1)) {
            val trip = Trip()
            repeat(10) { i -> assertThat(trip.step(28.0 * i, i % 3 - 1.0, 16.0)).isFalse() }
            val detected = (0..18).any { i ->
                val lateral = minOf(22.0, (i + 1) * 4.5) + (i % 3 - 1)
                trip.step(280.0 + 28.0 * i, side * lateral, 16.0)
            }
            assertThat(detected).isTrue()
        }
    }

    @Test
    fun uncertainOffsetAloneAndAnInstantJumpDoNotEstablishAChangeOfRoad() {
        for (leadIn in listOf(0, 10)) {
            val trip = Trip()
            repeat(leadIn) { i -> trip.step(28.0 * i, accuracy = 16.0) }
            repeat(32) { i ->
                assertThat(trip.step(28.0 * (i + leadIn), 21.0 + i % 3, 16.0)).isFalse()
            }
        }
    }

    @Test
    fun moderateAccuracyNeedsIndependentProgressAndContinuousObservations() {
        for (speed in listOf(null, 3.0, 8.0)) {
            val trip = Trip()
            repeat(32) { i ->
                val lateral = ((i - 10) * 5.0).coerceIn(0.0, 23.0)
                val gap = speed == 8.0 && i == 14
                assertThat(trip.step(28.0 * i, lateral, 16.0, speed, if (gap) 6_000 else 3_500)).isFalse()
            }
        }
    }

    @Test
    fun aShiftWhileStationaryDoesNotBecomeProofWhenTrafficResumes() {
        for (side in listOf(-1, 1)) {
            val trip = Trip()
            repeat(5) { trip.step(200.0, accuracy = 10.0, speed = 0.0) }
            repeat(4) { trip.step(200.0, side * 19.0, accuracy = 10.0, speed = 0.0) }
            repeat(17) { i ->
                assertThat(trip.step(220.0 + 20 * i, side * (19.0 + i % 2), 10.0)).isFalse()
            }
            // Once a precise fix independently corroborates the offset the discount must expire.
            assertThat((0..14).any { i -> trip.step(560.0 + 20 * i, side * 19.0, 4.0) }).isTrue()
        }
    }

    @Test
    fun progressWithoutSpeedMeasurementsDuringTheShiftIsNotCorroboration() {
        val trip = Trip()
        repeat(35) { i ->
            val offset = ((i - 10) * 5.0).coerceIn(0.0, 22.0)
            val speed = if (i in 10..14) null else 8.0
            assertThat(trip.step(28.0 * i, offset, 16.0, speed)).isFalse()
        }
    }

    @Test
    fun preciseAlongRoadProgressCannotOverrideAnAmbiguousParallelLeg() {
        val trip = Trip(listOf(point(0.0), point(1600.0), point(1600.0, 25.0), point(0.0, 25.0)))
        repeat(35) { i ->
            val offset = ((i - 10) * -5.0).coerceIn(-22.0, 0.0)
            assertThat(trip.step(28.0 * i, offset, 16.0)).isFalse()
        }
    }
}

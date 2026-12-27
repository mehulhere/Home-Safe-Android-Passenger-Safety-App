package com.routeguard.app.core

class SafetyStateMachine(
    route: List<GeoPoint>,
) {
    private val routeIndex = RouteIndex(route)
    private val progress = RouteProgress()
    private var lastProjection: RouteProjection? = null
    private var provisionalRecovery: LocationFix? = null
    private var firstOutside: LocationFix? = null
    private var firstDistance = 0.0
    private var abruptOffset = false
    private var excessTravelMetres = 0.0
    private var inconsistentApproach = false
    private var travelSinceExitMetres = 0.0
    private var stationaryStart = false
    private var positionChangedOutside = false
    private var state = SafetyState.ArmedOnRoute
    private var suspectedAtMillis: Long? = null
    private var suspectedReadingCount = 0
    private var alarmAtMillis: Long? = null
    private var stopWindow: StopWindow? = null
    private var stopAnchor: GeoPoint? = null
    private var previousAcceptedFix: LocationFix? = null
    private var restoredAtMillis: Long? = null

    var snapshot = SafetySnapshot(state = state)
        private set

    fun restoreIncident(
        savedState: SafetyState,
        alarmStartedAtMillis: Long?,
        nowMillis: Long,
        lastPoint: GeoPoint?,
    ): SafetySnapshot {
        require(savedState.isIncident)
        state = savedState
        restoredAtMillis = nowMillis
        // A missing timestamp or a clock rollback cannot undo a stage already reached.
        val latestPossibleStart = nowMillis - when (savedState) {
            SafetyState.FinalWarning -> FinalWarningAtMillis
            SafetyState.FinalStopVerification -> FinalVerificationAtMillis
            SafetyState.EmergencyEscalation -> EmergencyAtMillis
            else -> 0L
        }
        alarmAtMillis = alarmStartedAtMillis?.coerceAtMost(latestPossibleStart) ?: latestPossibleStart
        if (savedState == SafetyState.StoppedAfterAlarm) stopAnchor = lastPoint
        return publish(null, emptySet())
    }

    fun accept(fix: LocationFix): SafetySnapshot {
        val effects = linkedSetOf<SafetyEffect>()
        // A buffered fix from before restoration cannot prove movement after a saved stop.
        if (!isEligible(fix) || restoredAtMillis?.let { fix.elapsedRealtimeMillis < it } == true) {
            return publish(fix = previousAcceptedFix, effects = effects)
        }
        val projection = routeIndex.nearest(fix.point, fix.accuracyMetres)
        val distance = projection.distance
        val corridor = RouteGeometry.corridorMetres(fix.accuracyMetres)
        val offRoute = distance > corridor
        if (isImpossibleJump(fix, offRoute)) return publish(fix = previousAcceptedFix, effects = effects)

        val previousFix = previousAcceptedFix
        if (state == SafetyState.SuspectedDeviation && hasContinuityGap(previousFix, fix)) {
            clearSuspicion()
            state = SafetyState.ArmedOnRoute
        }
        if (!state.isIncident) {
            // A turn or a rapid stop can make speed temporarily disagree with position.
            // Require a conflict on the approach as well as during the departure.
            if (state == SafetyState.ArmedOnRoute && offRoute) {
                inconsistentApproach = previousFix != null && !hasContinuityGap(previousFix, fix) &&
                    excessTravelMetres > maxOf(previousFix.accuracyMetres, MaximumStepExcessMetres)
            }
            observeSpeedConsistency(previousFix, fix)
        }
        previousAcceptedFix = fix
        lastProjection = projection
        // Keep measuring movement after an alarm for the separate contact policy.
        val travelDeviation = progress.observe(fix, projection)

        when (state) {
            SafetyState.ArmedOnRoute, SafetyState.SuspectedDeviation -> {
                if (!offRoute) {
                    clearSuspicion()
                    state = SafetyState.ArmedOnRoute
                } else if (state == SafetyState.ArmedOnRoute) {
                    beginSuspicion(fix, previousFix, distance)
                } else {
                    suspectedReadingCount++
                }
                if (travelDeviation || (offRoute && confirmsDeparture(fix, distance))) {
                    confirmDeparture(fix.elapsedRealtimeMillis + fix.ageMillis, effects)
                }
            }
            SafetyState.ConfirmedDeviationAlarm,
            SafetyState.FinalWarning,
            SafetyState.FinalStopVerification,
            -> if (fix.elapsedRealtimeMillis >= (alarmAtMillis ?: fix.elapsedRealtimeMillis)) {
                updateStopWindow(fix, previousFix, effects)
            }
            SafetyState.StoppedAfterAlarm -> {
                val anchor = stopAnchor ?: fix.point.also { stopAnchor = it }
                val moving = fix.speedMetresPerSecond?.let { it >= StopSpeedMetresPerSecond }
                    ?: (RouteGeometry.haversineMetres(anchor, fix.point) >= StopDisplacementMetres)
                if (moving) resumeAlarm(effects)
            }
            SafetyState.EmergencyEscalation -> Unit
        }

        return publish(fix, effects, distance, corridor)
    }

    /** A delayed sensor result may only add an incident on the exact current trusted fix.
     * The ordinary detector always runs first and owns the original incident deadline. */
    internal fun confirmFusion(fix: LocationFix, nowMillis: Long): SafetySnapshot? {
        if (state.isIncident || previousAcceptedFix !== fix || snapshot.latestFix !== fix ||
            nowMillis - fix.elapsedRealtimeMillis !in 0..3_000L ||
            nowMillis < fix.elapsedRealtimeMillis + fix.ageMillis ||
            lastProjection?.ambiguous != false
        ) return null
        val effects = linkedSetOf<SafetyEffect>()
        confirmDeparture(nowMillis, effects)
        return publish(fix, effects)
    }

    private fun confirmDeparture(nowMillis: Long, effects: MutableSet<SafetyEffect>) {
        state = SafetyState.ConfirmedDeviationAlarm
        alarmAtMillis = nowMillis
        effects += SafetyEffect.StartAlarm
        effects += SafetyEffect.StartEvidenceCapture
        effects += SafetyEffect.SpeakStopRequest
        effects += SafetyEffect.StrongVibration
    }

    fun tick(nowMillis: Long, moving: Boolean): SafetySnapshot {
        val effects = linkedSetOf<SafetyEffect>()
        if (moving) {
            stopWindow = null
            stopAnchor = null
            if (state == SafetyState.StoppedAfterAlarm) resumeAlarm(effects)
        }
        val alarmElapsed = alarmAtMillis?.let { nowMillis - it } ?: 0
        if (state == SafetyState.ConfirmedDeviationAlarm && alarmElapsed >= FinalWarningAtMillis) {
            state = SafetyState.FinalWarning
            effects += SafetyEffect.SendEarlyWarning
            effects += SafetyEffect.SpeakFinalWarning
        }
        if (state == SafetyState.FinalWarning && alarmElapsed >= FinalVerificationAtMillis) {
            state = SafetyState.FinalStopVerification
        }
        if (state == SafetyState.FinalStopVerification && alarmElapsed >= EmergencyAtMillis) {
            state = SafetyState.EmergencyEscalation
            effects += SafetyEffect.SendEmergencyAlert
            effects += SafetyEffect.AnnounceCallingEmergency
            effects += SafetyEffect.OpenEmergencyDialer
        }
        return publish(previousAcceptedFix, effects)
    }

    private fun resumeAlarm(effects: MutableSet<SafetyEffect>) {
        stopWindow = null
        stopAnchor = null
        state = SafetyState.ConfirmedDeviationAlarm
        effects += SafetyEffect.StartAlarm
        effects += SafetyEffect.SpeakStopRequest
        effects += SafetyEffect.StrongVibration
    }

    private fun updateStopWindow(
        fix: LocationFix,
        previousFix: LocationFix?,
        effects: MutableSet<SafetyEffect>,
    ) {
        if (hasContinuityGap(previousFix, fix)) {
            stopWindow = null
            stopAnchor = null
        }
        val stopped = fix.speedMetresPerSecond?.let { it < StopSpeedMetresPerSecond }
            ?: previousFix?.let {
                val anchor = stopAnchor ?: fix.point.also { stopAnchor = it }
                RouteGeometry.haversineMetres(anchor, fix.point) < StopDisplacementMetres
            }
            ?: false
        stopWindow = if (stopped) {
            val current = stopWindow
            if (stopAnchor == null) stopAnchor = fix.point
            StopWindow(current?.startedAtMillis ?: fix.elapsedRealtimeMillis, fix.elapsedRealtimeMillis)
        } else {
            stopAnchor = null
            null
        }
        if ((stopWindow?.durationMillis ?: 0) >= StopConfirmationMillis) {
            state = SafetyState.StoppedAfterAlarm
            effects += SafetyEffect.AnnounceVehicleStopped
        }
    }

    // Position drift can accumulate across many individually plausible fixes. Compare
    // the measured path with travel implied by speed, including the approach to the
    // corridor. Discount older errors and cap each step so one jump cannot veto a turn.
    private fun observeSpeedConsistency(previous: LocationFix?, fix: LocationFix) {
        if (previous == null || hasContinuityGap(previous, fix)) {
            excessTravelMetres = 0.0
            return
        }
        val seconds = (fix.elapsedRealtimeMillis - previous.elapsedRealtimeMillis) / 1_000.0
        excessTravelMetres *= 1.0 - seconds / TravelMemorySeconds
        val before = previous.speedMetresPerSecond
        val after = fix.speedMetresPerSecond
        val speed = if (before != null && after != null) (before + after) / 2 else before ?: after ?: return
        val observed = RouteGeometry.haversineMetres(previous.point, fix.point)
        val expected = speed * seconds
        if (state == SafetyState.SuspectedDeviation) travelSinceExitMetres += expected
        val excess = (observed - expected).coerceAtMost(MaximumStepExcessMetres)
        excessTravelMetres = (excessTravelMetres + excess).coerceAtLeast(0.0)
    }

    private fun confirmsDeparture(fix: LocationFix, distance: Double): Boolean {
        val first = firstOutside ?: return false
        val elapsed = fix.elapsedRealtimeMillis - first.elapsedRealtimeMillis
        val displacement = RouteGeometry.haversineMetres(first.point, fix.point)
        if (displacement >= maxOf(15.0, 2 * first.accuracyMetres) ||
            (fix.speedMetresPerSecond ?: 0.0) >= StopSpeedMetresPerSecond
        ) stationaryStart = false
        if (first.point != fix.point) positionChangedOutside = true
        // A cached network fix can be reissued with fresh timestamps. Identical
        // coordinates without measured motion are still a single observation.
        if (!positionChangedOutside && (fix.speedMetresPerSecond ?: 0.0) < StopSpeedMetresPerSecond) return false
        if (elapsed < DeviationConfirmationMillis || suspectedReadingCount < MinimumOffRouteReadings) return false

        // A large separation or a turn moving decisively away from the line can confirm
        // promptly. A near-constant lateral offset may instead be correlated GPS error.
        val accuracy = maxOf(first.accuracyMetres, fix.accuracyMetres)
        val previousDistance = snapshot.distanceFromRouteMetres ?: 0.0
        // Keep a finite observation window even if the two sensors disagree.
        // Limit the drift discount to low-motion evidence. Once measured travel
        // exceeds the uncertainty of the endpoints, normal confirmation takes over.
        if (inconsistentApproach && travelSinceExitMetres < first.accuracyMetres + fix.accuracyMetres &&
            excessTravelMetres >= RouteGeometry.corridorMetres(accuracy) &&
            elapsed < MaximumObservationMillis &&
            minOf(previousDistance, distance) < StrongSeparationMetres
        ) return false
        if (minOf(previousDistance, distance) >= maxOf(80.0, 4 * accuracy)) return true
        if (stationaryStart) return false
        val growth = distance - firstDistance
        if (!abruptOffset && distance >= maxOf(60.0, 3.5 * accuracy) &&
            growth >= maxOf(16.0, 1.5 * accuracy) && growth >= displacement * 0.83 &&
            (fix.speedMetresPerSecond == null || fix.speedMetresPerSecond >= StopSpeedMetresPerSecond)
        ) return true

        // Keep a finite fallback for slow departures or travel without a speed estimate.
        return elapsed >= if (accuracy <= 13.0) 12_000L else MaximumObservationMillis
    }

    private fun beginSuspicion(fix: LocationFix, previous: LocationFix?, distance: Double) {
        travelSinceExitMetres = 0.0
        positionChangedOutside = false
        firstOutside = fix
        firstDistance = distance
        // At startup, repeatedly reporting one stationary position is weak evidence of travel.
        stationaryStart = previous == null && fix.speedMetresPerSecond?.let { it < StopSpeedMetresPerSecond } == true
        abruptOffset = false
        if (previous != null && !hasContinuityGap(previous, fix)) {
            val speed = listOfNotNull(previous.speedMetresPerSecond, fix.speedMetresPerSecond).maxOrNull()
            if (speed != null) {
                val seconds = (fix.elapsedRealtimeMillis - previous.elapsedRealtimeMillis) / 1_000.0
                val margin = 1.5 * maxOf(previous.accuracyMetres, fix.accuracyMetres)
                abruptOffset = RouteGeometry.haversineMetres(previous.point, fix.point) > seconds * speed + margin
            }
        }
        state = SafetyState.SuspectedDeviation
        suspectedAtMillis = fix.elapsedRealtimeMillis
        suspectedReadingCount = 1
    }

    private fun clearSuspicion() {
        if (firstOutside != null) excessTravelMetres = 0.0
        firstOutside = null
        suspectedAtMillis = null
        suspectedReadingCount = 0
    }

    private fun isEligible(fix: LocationFix): Boolean =
        fix.ageMillis in 0..MaximumFixAgeMillis && fix.accuracyMetres in 0.0..MaximumAccuracyMetres &&
            fix.point.latitude in -90.0..90.0 && fix.point.longitude in -180.0..180.0 &&
            (fix.speedMetresPerSecond?.let { it.isFinite() && it >= 0.0 } ?: true)

    private fun isImpossibleJump(fix: LocationFix, offRoute: Boolean): Boolean {
        val previous = previousAcceptedFix ?: return false
        val elapsedSeconds = (fix.elapsedRealtimeMillis - previous.elapsedRealtimeMillis) / 1_000.0
        if (elapsedSeconds <= 0) return true
        val displacement = RouteGeometry.haversineMetres(previous.point, fix.point)
        if (displacement > MaximumPlausibleSpeedMetresPerSecond * elapsedSeconds) return true
        if (hasContinuityGap(previous, fix)) {
            // Do not promote a solitary, implausibly distant reacquisition to the trusted
            // jump filter anchor. A second coherent fix allows genuine fast travel to resume.
            val recoverySpeed = maxOf(45.0, previous.speedMetresPerSecond ?: 0.0, fix.speedMetresPerSecond ?: 0.0)
            if (displacement > recoverySpeed * elapsedSeconds + previous.accuracyMetres + fix.accuracyMetres ||
                (offRoute && displacement > RecoveryCorroborationMetres)
            ) {
                val candidate = provisionalRecovery
                if (candidate != null && fix.elapsedRealtimeMillis <= candidate.elapsedRealtimeMillis) return true
                provisionalRecovery = fix
                if (candidate == null) return true
                val seconds = (fix.elapsedRealtimeMillis - candidate.elapsedRealtimeMillis) / 1_000.0
                if (RouteGeometry.haversineMetres(candidate.point, fix.point) >
                    recoverySpeed * seconds + candidate.accuracyMetres + fix.accuracyMetres
                ) return true
            }
        }
        provisionalRecovery = null
        return false
    }

    private fun hasContinuityGap(previousFix: LocationFix?, fix: LocationFix): Boolean =
        previousFix != null && fix.elapsedRealtimeMillis - previousFix.elapsedRealtimeMillis > MaximumContinuousReadingGapMillis

    private fun publish(
        fix: LocationFix?,
        effects: Set<SafetyEffect>,
        distance: Double? = snapshot.distanceFromRouteMetres,
        corridor: Double? = snapshot.corridorMetres,
    ): SafetySnapshot {
        snapshot = SafetySnapshot(
            state = state,
            effects = effects,
            distanceFromRouteMetres = distance,
            corridorMetres = corridor,
            latestFix = fix,
            deviationStartedAtMillis = suspectedAtMillis,
            alarmStartedAtMillis = alarmAtMillis,
            stoppedDurationMillis = stopWindow?.durationMillis ?: 0,
            alongMetres = lastProjection?.along,
            lateralMetres = lastProjection?.lateral,
            ambiguous = lastProjection?.ambiguous ?: false,
            travelEvidence = progress.evidence,
        )
        return snapshot
    }

    companion object {
        private const val MaximumFixAgeMillis = 10_000L
        private const val MaximumAccuracyMetres = 50.0
        private const val MaximumPlausibleSpeedMetresPerSecond = 100.0
        // Beyond this distance a bad off-route fix could block the next
        // several one-second updates if it were wrong.
        private const val RecoveryCorroborationMetres = 350.0
        private const val MaximumContinuousReadingGapMillis = 5_000L
        private const val DeviationConfirmationMillis = 5_000L
        private const val MaximumObservationMillis = 20_000L
        private const val TravelMemorySeconds = 20.0
        private const val MaximumStepExcessMetres = 10.0
        private const val StrongSeparationMetres = 160.0
        private const val MinimumOffRouteReadings = 3
        private const val StopSpeedMetresPerSecond = 5.0 / 3.6
        private const val StopDisplacementMetres = 10.0
        private const val StopConfirmationMillis = 5_000L
        private const val FinalWarningAtMillis = 10_000L
        private const val FinalVerificationAtMillis = 20_000L
        private const val EmergencyAtMillis = 25_000L
    }
}

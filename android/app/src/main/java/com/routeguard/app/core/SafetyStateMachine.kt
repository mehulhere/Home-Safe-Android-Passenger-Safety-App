package com.routeguard.app.core

class SafetyStateMachine(
    private val route: List<GeoPoint>,
) {
    private var state = SafetyState.ArmedOnRoute
    private var suspectedAtMillis: Long? = null
    private var suspectedReadingCount = 0
    private var alarmAtMillis: Long? = null
    private var stopWindow: StopWindow? = null
    private var stopAnchor: GeoPoint? = null
    private var previousAcceptedFix: LocationFix? = null

    var snapshot = SafetySnapshot(state = state)
        private set

    fun accept(fix: LocationFix): SafetySnapshot {
        val effects = linkedSetOf<SafetyEffect>()
        if (!isEligible(fix)) return publish(fix = previousAcceptedFix, effects = effects)
        if (isImpossibleJump(fix)) return publish(fix = previousAcceptedFix, effects = effects)

        val previousFix = previousAcceptedFix
        if (state == SafetyState.SuspectedDeviation && hasContinuityGap(previousFix, fix)) {
            clearSuspicion()
            state = SafetyState.ArmedOnRoute
        }
        previousAcceptedFix = fix
        val distance = RouteGeometry.distanceToPolylineMetres(fix.point, route)
        val corridor = RouteGeometry.corridorMetres(fix.accuracyMetres)
        val offRoute = distance > corridor

        when (state) {
            SafetyState.ArmedOnRoute -> if (offRoute) beginSuspicion(fix)
            SafetyState.SuspectedDeviation -> {
                if (!offRoute) {
                    clearSuspicion()
                    state = SafetyState.ArmedOnRoute
                } else {
                    suspectedReadingCount += 1
                    val startedAt = suspectedAtMillis ?: fix.elapsedRealtimeMillis
                    if (fix.elapsedRealtimeMillis - startedAt >= DeviationConfirmationMillis &&
                        suspectedReadingCount >= MinimumOffRouteReadings
                    ) {
                        state = SafetyState.ConfirmedDeviationAlarm
                        alarmAtMillis = fix.elapsedRealtimeMillis
                        effects += SafetyEffect.StartAlarm
                        effects += SafetyEffect.StartEvidenceCapture
                        effects += SafetyEffect.SpeakStopRequest
                        effects += SafetyEffect.StrongVibration
                    }
                }
            }
            SafetyState.ConfirmedDeviationAlarm,
            SafetyState.FinalWarning,
            SafetyState.FinalStopVerification,
            -> updateStopWindow(fix, previousFix, effects)
            SafetyState.StoppedAfterAlarm -> {
                val moving = fix.speedMetresPerSecond?.let { it >= StopSpeedMetresPerSecond }
                    ?: stopAnchor?.let { RouteGeometry.haversineMetres(it, fix.point) >= StopDisplacementMetres }
                    ?: false
                if (moving) resumeAlarm(effects)
            }
            SafetyState.EmergencyEscalation -> Unit
        }

        return publish(fix, effects, distance, corridor)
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

    private fun beginSuspicion(fix: LocationFix) {
        state = SafetyState.SuspectedDeviation
        suspectedAtMillis = fix.elapsedRealtimeMillis
        suspectedReadingCount = 1
    }

    private fun clearSuspicion() {
        suspectedAtMillis = null
        suspectedReadingCount = 0
    }

    private fun isEligible(fix: LocationFix): Boolean =
        fix.ageMillis in 0..MaximumFixAgeMillis && fix.accuracyMetres in 0.0..MaximumAccuracyMetres &&
            fix.point.latitude in -90.0..90.0 && fix.point.longitude in -180.0..180.0 &&
            (fix.speedMetresPerSecond?.let { it.isFinite() && it >= 0.0 } ?: true)

    private fun isImpossibleJump(fix: LocationFix): Boolean {
        val previous = previousAcceptedFix ?: return false
        val elapsedSeconds = (fix.elapsedRealtimeMillis - previous.elapsedRealtimeMillis) / 1_000.0
        if (elapsedSeconds <= 0) return true
        return RouteGeometry.haversineMetres(previous.point, fix.point) / elapsedSeconds > MaximumPlausibleSpeedMetresPerSecond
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
        )
        return snapshot
    }

    companion object {
        private const val MaximumFixAgeMillis = 10_000L
        private const val MaximumAccuracyMetres = 50.0
        private const val MaximumPlausibleSpeedMetresPerSecond = 100.0
        private const val MaximumContinuousReadingGapMillis = 5_000L
        private const val DeviationConfirmationMillis = 5_000L
        private const val MinimumOffRouteReadings = 3
        private const val StopSpeedMetresPerSecond = 5.0 / 3.6
        private const val StopDisplacementMetres = 10.0
        private const val StopConfirmationMillis = 5_000L
        private const val FinalWarningAtMillis = 10_000L
        private const val FinalVerificationAtMillis = 20_000L
        private const val EmergencyAtMillis = 25_000L
    }
}

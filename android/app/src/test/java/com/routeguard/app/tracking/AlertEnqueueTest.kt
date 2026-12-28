package com.routeguard.app.tracking

import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.requiresSosConfirmation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AlertEnqueueTest {
    @Test
    fun automaticReservationSurvivesSuspensionButReleasesOnRejection() = runBlocking {
        val stages = mutableSetOf("early_warning", "emergency")
        val operation = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            stages.awaitAutomaticEnqueue("early_warning") { operation.await() }
        }
        assertFalse(stages.add("early_warning"))
        operation.completeExceptionally(IllegalStateException())
        job.join()
        assertTrue(stages.add("early_warning"))
        stages.awaitAutomaticEnqueue("early_warning") {}
        assertFalse(stages.add("early_warning"))
        assertFalse(stages.add("emergency"))
        stages.awaitAutomaticEnqueue("emergency") { error("before enqueue") }
        assertTrue(stages.add("emergency"))
    }

    @Test
    fun manualRejectionReportsFailureOnceWithoutRetry() = runBlocking {
        var calls = 0
        val reports = mutableListOf<ManualEnqueue>()
        val operation = CompletableDeferred<Unit>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            enqueueManualOnce(
                enqueue = {
                    calls++
                    operation.await()
                },
                hasWork = { false },
                record = { reports.add(it) },
            )
        }
        assertTrue(reports.isEmpty())
        operation.completeExceptionally(IllegalStateException())
        assertFalse(result.await())
        assertEquals(1, calls)
        assertEquals(listOf(ManualEnqueue.Failed), reports)
        assertFalse(reports.single().activate)
    }

    @Test
    fun ambiguousOperationDoesNotResubmitOrClaimFailure() = runBlocking {
        for (queryFails in listOf(true, false)) {
            var calls = 0
            val reports = mutableListOf<ManualEnqueue>()
            val result = enqueueManualOnce(
                enqueue = { calls++; error("operation") },
                hasWork = { if (queryFails) error("query unavailable") else null },
                record = { reports.add(it) },
            )
            assertFalse(result)
            assertEquals(1, calls)
            assertEquals(listOf(ManualEnqueue.EnqueueUnknown), reports)
            assertFalse(reports.single().activate)
        }
    }

    @Test
    fun confirmedSubmissionAfterOperationErrorActivatesSharingOnce() = runBlocking {
        var attempts = 0
        val reports = mutableListOf<ManualEnqueue>()
        val sharing = enqueueManualOnce({ attempts++; error("after commit") }, { true }) { reports.add(it) }
        assertTrue(sharing)
        assertEquals(1, attempts)
        assertEquals(listOf(ManualEnqueue.Pending), reports)
    }

    @Test
    fun failedPendingWriteStillPersistsSharingForRestart() = runBlocking {
        var persisted = trip
        val sharing = enqueueManualOnce({}, { fail(); false }) {
            if (it == ManualEnqueue.Pending) error("first write failed")
            persisted = trip.copy(manualSosActive = it.activate)
        }
        assertTrue(sharing)
        assertTrue(persisted.manualSosActive)
        assertTrue(flowOf(persisted).awaitManualSharing(trip))
    }

    @Test
    fun acceptedWorkIsNeverReclassifiedAsRejectedWhenPendingWriteFails() = runBlocking {
        val reports = mutableListOf<ManualEnqueue>()
        assertTrue(enqueueManualOnce({}, { fail(); false }) {
            reports.add(it)
            error("storage unavailable")
        })
        assertEquals(listOf(ManualEnqueue.Pending, ManualEnqueue.PendingWriteFailed), reports)
    }

    private val trip = ActiveTripEntity(
        "trip", "server", "route", "", 0.0, 0.0, "", "", "", "", "ArmedOnRoute", 0,
        null, null, null, null,
    )

    @Test
    fun runningServiceWaitsForPersistedActivationOnTheSameActiveTrip() = runBlocking {
        val uncertain = trip.copy(unconfirmedAlerts = 8)
        val active = trip.copy(manualSosActive = true)
        assertFalse(flowOf(trip, uncertain, trip.copy(queuedAlerts = 8)).awaitManualSharing(trip))
        assertTrue(flowOf(uncertain, active).awaitManualSharing(trip))
        for (replacement in listOf(null, active.copy(id = "other"), active.copy(serverTripId = "other"),
            active.copy(endedAtEpochMillis = 1))) {
            assertFalse(flowOf(uncertain, replacement, active).awaitManualSharing(trip))
        }
        assertFalse(flowOf(active.copy(serverTripId = null)).awaitManualSharing(trip.copy(serverTripId = null)))
    }

    @Test
    fun onlyManualFailuresRequireConfirmationBeforeSharingStarts() {
        assertFalse(trip.requiresSosConfirmation)
        assertFalse(trip.copy(failedAlerts = 6, unconfirmedAlerts = 6).requiresSosConfirmation)
        assertTrue(trip.copy(failedAlerts = 8).requiresSosConfirmation)
        assertTrue(trip.copy(unconfirmedAlerts = 10).requiresSosConfirmation)
        assertTrue(trip.copy(manualSosActive = true).requiresSosConfirmation)
    }

    @Test
    fun successfulManualEnqueueRecordsOnlyPending() = runBlocking {
        val reports = mutableListOf<ManualEnqueue>()
        assertTrue(enqueueManualOnce({}, { fail(); false }) { reports.add(it) })
        assertEquals(listOf(ManualEnqueue.Pending), reports)
    }

    @Test
    fun cancellationDuringLookupOrFallbackPropagates() {
        assertThrows(CancellationException::class.java) {
            runBlocking { enqueueManualOnce({ error("operation") }, { throw CancellationException() }) { fail() } }
        }
        val reports = mutableListOf<ManualEnqueue>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                enqueueManualOnce({ error("after commit") }, { true }) {
                    reports.add(it)
                    if (it == ManualEnqueue.Pending) error("first write failed")
                    throw CancellationException()
                }
            }
        }
        assertEquals(listOf(ManualEnqueue.Pending, ManualEnqueue.PendingWriteFailed), reports)
    }

    @Test
    fun cancellationDuringPendingWriteDoesNotReportRejection() {
        val reports = mutableListOf<ManualEnqueue>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                enqueueManualOnce({}, { fail(); false }) {
                    reports.add(it)
                    throw CancellationException()
                }
            }
        }
        assertEquals(listOf(ManualEnqueue.Pending), reports)
    }

    @Test
    fun cancellationPropagatesWithoutReportingFailure() {
        assertThrows(CancellationException::class.java) {
            runBlocking { enqueueManualOnce({ throw CancellationException() }, { fail(); false }) { fail() } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { mutableSetOf("emergency").awaitAutomaticEnqueue("emergency") { throw CancellationException() } }
        }
    }
}

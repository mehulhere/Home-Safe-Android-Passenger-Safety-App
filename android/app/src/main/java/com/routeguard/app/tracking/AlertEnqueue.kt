package com.routeguard.app.tracking

import com.routeguard.app.data.ActiveTripEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile

internal suspend fun MutableSet<String>.awaitAutomaticEnqueue(stage: String, enqueue: suspend () -> Unit) {
    try {
        enqueue()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // Only another eligible snapshot can reserve this stage again.
        remove(stage)
    }
}

internal enum class ManualEnqueue(val status: String, val activate: Boolean) {
    Pending("Pending", true),
    Failed("Failed", false),
    EnqueueUnknown("EnqueueUnknown", false),
    PendingWriteFailed("EnqueueUnknown", true),
}

// Stop observing if the trip ends or is replaced. Status masks alone never authorize sharing.
internal suspend fun Flow<ActiveTripEntity?>.awaitManualSharing(trip: ActiveTripEntity): Boolean =
    trip.serverTripId != null && takeWhile {
        it != null && it.id == trip.id && it.serverTripId == trip.serverTripId && it.endedAtEpochMillis == null
    }.firstOrNull { it?.manualSosActive == true } != null

internal suspend fun enqueueManualOnce(
    enqueue: suspend () -> Unit,
    hasWork: suspend () -> Boolean?,
    record: suspend (ManualEnqueue) -> Unit,
): Boolean {
    // An operation can fail after commit. Probe only that submission and never replay it.
    val accepted = if (attempt(enqueue) != null) true else attempt(hasWork)
    if (accepted != true) {
        attempt { record(if (accepted == false) ManualEnqueue.Failed else ManualEnqueue.EnqueueUnknown) }
        return false
    }
    if (attempt { record(ManualEnqueue.Pending) } == null) {
        attempt { record(ManualEnqueue.PendingWriteFailed) }
    }
    return true
}

private suspend fun <T> attempt(block: suspend () -> T): T? = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}

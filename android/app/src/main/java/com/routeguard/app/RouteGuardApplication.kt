package com.routeguard.app

import android.app.Application
import android.util.Log
import com.routeguard.app.alerts.NotificationChannels
import com.routeguard.app.evidence.EvidenceUploadWorker
import com.routeguard.app.tracking.EventUploadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class RouteGuardApplication : Application() {
    lateinit var container: AppContainer
        private set

    // The drive recorder's private provider marks its process before Application.onCreate.
    internal var fieldTestProcess = false

    override fun onCreate() {
        super.onCreate()
        if (fieldTestProcess) return
        container = AppContainer(this)
        NotificationChannels.create(this)
        // Room and WorkManager commit independently. Recover even after a trip has ended.
        val dao = container.database.dao()
        restoreUploads { enqueuePending(dao.pendingEventIds()) { EventUploadWorker.enqueue(this, it) } }
        restoreUploads { enqueuePending(dao.pendingEvidenceIds()) { EvidenceUploadWorker.enqueue(this, it) } }
    }

    internal suspend fun enqueuePending(ids: List<String>, enqueue: suspend (String) -> Unit) {
        for (id in ids) {
            try {
                enqueue(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("HomeSafe", "Unable to restore a pending upload", error)
            }
        }
    }

    private fun restoreUploads(restore: suspend () -> Unit) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                restore()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("HomeSafe", "Unable to restore pending uploads", error)
            }
        }
    }
}


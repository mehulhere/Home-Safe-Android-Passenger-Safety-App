package com.routeguard.app.network

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

internal inline fun <reified W : ListenableWorker> Context.enqueueNetworkWork(name: String, input: Data) =
    WorkManager.getInstance(this).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, networkWorkRequest<W>(input))

internal inline fun <reified W : ListenableWorker> networkWorkRequest(input: Data) =
    OneTimeWorkRequestBuilder<W>().setConstraints(connected).setInputData(input).build()

package com.routeguard.app

import android.content.Context
import com.routeguard.app.data.AuthStore
import com.routeguard.app.data.RouteGuardDatabase
import com.routeguard.app.network.ApiClient
import com.routeguard.app.repository.AppRepository

class AppContainer(context: Context) {
    val database = RouteGuardDatabase.create(context)
    val authStore = AuthStore(context)
    val api = ApiClient.create(authStore)
    val repository = AppRepository(database.dao(), api, authStore)
}


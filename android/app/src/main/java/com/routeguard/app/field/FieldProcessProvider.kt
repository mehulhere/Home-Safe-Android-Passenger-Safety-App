package com.routeguard.app.field

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import com.routeguard.app.RouteGuardApplication

/** Runs only in :field, before Application.onCreate, on every supported Android version. */
class FieldProcessProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        (requireNotNull(context).applicationContext as RouteGuardApplication).fieldTestProcess = true
        return true
    }

    // This provider is a process initializer. It exposes no trace data.
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

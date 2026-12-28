package dev.klauncher.update

import android.content.Context

// The offline APK has neither an HTTP update client nor an installer.
internal fun platformUpdates(context: Context): UpdateServices? = null
internal fun unmetered(context: Context): Boolean = false

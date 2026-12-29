package dev.klauncher

import android.content.Context

@Suppress("UNUSED_PARAMETER")
internal object ProfileWifi {
    fun allowed(context: Context): Boolean = false
    fun current(context: Context): String? = null
}

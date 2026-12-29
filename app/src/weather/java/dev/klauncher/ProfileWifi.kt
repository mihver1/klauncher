package dev.klauncher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager

internal object ProfileWifi {
    fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun current(context: Context): String? {
        if (!allowed(context)) return null
        return try {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
            // On API 31+ synchronous NetworkCapabilities redacts the SSID. Take one snapshot, no callback.
            @Suppress("DEPRECATION")
            val info = wifi.connectionInfo ?: return null
            if (info.supplicantState != SupplicantState.COMPLETED) return null
            // Android also redacts the name when device location is off. Preserve actual SSID spacing.
            connectedName(info.ssid)
        } catch (_: RuntimeException) {
            null // Permission revoked or service unavailable.
        }
    }

    // The UNKNOWN_SSID constant only became public in API 30; older releases use the same sentinel.
    internal fun connectedName(ssid: String?) = ssid?.removeSurrounding("\"")?.takeUnless {
        it.isBlank() || it.equals("<unknown ssid>", ignoreCase = true) || it == "0x"
    }
}

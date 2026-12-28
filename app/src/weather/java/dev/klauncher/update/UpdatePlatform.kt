package dev.klauncher.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

internal fun platformUpdates(context: Context): UpdateServices = UpdateServices(
    GitHubFeed(), AndroidApkGate(context),
)

internal fun unmetered(context: Context): Boolean {
    val network = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return try {
        val caps = network.getNetworkCapabilities(network.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } catch (_: SecurityException) { false }
}

package dev.klauncher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

private fun NetworkCapabilities.connection(): String {
    val transport = when {
        hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Мобильная сеть"
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Сеть"
    }
    return if (hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) transport else "$transport · без интернета"
}

internal fun Context.observeConnection(update: (String) -> Unit): () -> Unit {
    update(UNKNOWN_NETWORK)
    if (checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) return {}
    val manager = getSystemService(ConnectivityManager::class.java) ?: return {}
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update(caps.connection())
        override fun onLost(network: Network) = update("Нет сети")
    }
    try {
        val current = manager.activeNetwork
        update(if (current == null) "Нет сети" else manager.getNetworkCapabilities(current)?.connection() ?: UNKNOWN_NETWORK)
        manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
    } catch (_: RuntimeException) {
        return {} // Access may have been restricted, or the callback quota exhausted.
    }
    return { runCatching { manager.unregisterNetworkCallback(callback) } }
}

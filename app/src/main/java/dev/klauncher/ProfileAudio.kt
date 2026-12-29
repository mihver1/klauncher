package dev.klauncher

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/** Main-thread, foreground observation of connected audio profiles. No discovery or pairing. */
internal class ProfileAudio(context: Context, private val changed: (Map<String, String>) -> Unit) {
    private val app = context.applicationContext
    private val bindings = mutableMapOf<Int, Binding>()
    private var last = emptyMap<String, String>()
    private var started = false
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    fun start() {
        started = true
        refresh()
    }

    fun stop() {
        started = false
        reset()
    }

    fun refresh() = update(retry = true)

    private fun register() {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        registered = safely {
            // Bluetooth may run outside the system UID. Never take device data from the intent.
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            true
        } == true
    }

    @SuppressLint("MissingPermission") // allowed() guards binding and reads; revocation can still race either.
    private fun update(retry: Boolean) {
        if (!started) return
        if (!allowed(app)) return reset()
        if (!registered) register()
        val adapter = safely { app.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled } }
            ?: return reset(keepReceiver = true)

        if (retry) for (id in intArrayOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)) {
            if (id in bindings) continue // Includes requests still waiting for their first callback.
            val binding = Binding(this, adapter)
            bindings[id] = binding
            if (safely { adapter.getProfileProxy(app, binding, id) } != true) bindings.remove(id)?.close(id)
        }
        val devices = buildMap<String, String> {
            for (binding in bindings.values) {
                for (device in safely { binding.proxy?.connectedDevices }.orEmpty()) {
                    val address = safely { device.address } ?: continue
                    val name = safely { device.name }?.trim().orEmpty()
                    put(address, name.ifEmpty { get(address) ?: "Bluetooth" })
                }
            }
        }
        if (allowed(app)) publish(devices) else reset()
    }

    private fun publish(devices: Map<String, String>) {
        if (devices == last) return
        last = devices
        changed(devices)
    }

    private fun reset(keepReceiver: Boolean = false) {
        if (registered && !keepReceiver) {
            registered = false
            safely { app.unregisterReceiver(receiver) }
        }
        for ((id, binding) in bindings) binding.close(id)
        bindings.clear()
        publish(emptyMap())
    }

    // Android gives us no closeable handle until connection. Detach the owner even while pending.
    private class Binding(private var owner: ProfileAudio?, private val adapter: BluetoothAdapter) :
        BluetoothProfile.ServiceListener {
        var proxy: BluetoothProfile? = null
            private set

        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            main.post {
                val active = owner ?: return@post release(profile, proxy)
                if (this.proxy !== proxy) release(profile, this.proxy)
                this.proxy = proxy
                active.update(retry = false)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            main.post {
                val active = owner ?: return@post
                active.bindings.remove(profile)?.close(profile)
                active.update(retry = false) // Retry only on a broadcast or explicit refresh, not in a loop.
            }
        }

        fun close(profile: Int) {
            owner = null
            release(profile, proxy)
            proxy = null
        }

        private fun release(profile: Int, handle: BluetoothProfile?) {
            if (handle != null) safely { adapter.closeProfileProxy(profile, handle) }
        }
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())

        internal fun allowed(context: Context): Boolean {
            val permission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT
                else Manifest.permission.BLUETOOTH
            return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }

        private inline fun <T> safely(call: () -> T): T? = try {
            call()
        } catch (_: RuntimeException) {
            null // Permission lost or Bluetooth service unavailable.
        }
    }
}

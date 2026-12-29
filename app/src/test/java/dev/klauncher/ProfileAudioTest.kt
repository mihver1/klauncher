package dev.klauncher

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothProfile.A2DP
import android.bluetooth.BluetoothProfile.HEADSET
import android.content.Intent
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileAudioTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val bluetooth = requireNotNull(app.getSystemService(BluetoothManager::class.java)?.adapter)
    private val adapter = shadowOf(bluetooth)
    private val main = shadowOf(Looper.getMainLooper())
    private val changes = mutableListOf<Map<String, String>>()
    private val audio = ProfileAudio(app) { changes += it }
    private val car = bluetooth.getRemoteDevice("02:00:00:00:00:01")
    private val buds = bluetooth.getRemoteDevice("02:00:00:00:00:02")

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        adapter.setState(BluetoothAdapter.STATE_ON)
        shadowOf(car).setName("Car")
    }

    @After fun tearDown() {
        audio.stop()
        main.idle()
    }

    @Test fun mergesProfilesByAddressAndRequeriesInsteadOfTrustingBroadcasts() {
        val calls = Proxy(car, buds)
        val media = Proxy(car)
        adapter.setProfileProxy(HEADSET, calls)
        adapter.setProfileProxy(A2DP, media)
        audio.start()
        main.idle()
        val both = mapOf(car.address to "Car", buds.address to "Bluetooth")
        assertEquals(listOf(both), changes)

        media.devices = emptyList()
        app.sendBroadcast(Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED))
        main.idle()
        audio.refresh()
        assertEquals(listOf(both), changes) // Car still handles calls.

        calls.devices = listOf(buds)
        app.sendBroadcast(Intent(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            .putExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_CONNECTED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, car))
        main.idle()
        assertEquals(mapOf(buds.address to "Bluetooth"), changes.last())
        audio.stop()
        assertTrue(changes.last().isEmpty())
        assertFalse(adapter.hasActiveProfileProxy(HEADSET))
        assertFalse(adapter.hasActiveProfileProxy(A2DP))
    }

    @Test fun connectPermissionIsRequiredAndRevocationClearsConnections() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH)
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        adapter.setProfileProxy(A2DP, Proxy(car))
        assertFalse(ProfileAudio.allowed(app))
        audio.start()
        main.idle()
        assertTrue(changes.isEmpty())

        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        audio.refresh()
        main.idle()
        assertEquals(mapOf(car.address to "Car"), changes.single())
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        audio.refresh()
        main.idle()
        assertTrue(changes.last().isEmpty())
        assertFalse(adapter.hasActiveProfileProxy(A2DP))
    }

    @Test fun adapterToggleReleasesThenReopensWhileStarted() {
        adapter.setProfileProxy(HEADSET, Proxy(car))
        audio.start()
        main.idle()
        adapter.setState(BluetoothAdapter.STATE_OFF)
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED))
        main.idle()
        assertFalse(adapter.hasActiveProfileProxy(HEADSET))
        assertTrue(changes.last().isEmpty())

        adapter.setProfileProxy(A2DP, Proxy(car))
        adapter.setState(BluetoothAdapter.STATE_ON)
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED))
        main.idle()
        assertEquals(mapOf(car.address to "Car"), changes.last())
    }

    @Test fun stopBeforeQueuedConnectionClosesLateProxyWithoutPublishing() {
        adapter.setProfileProxy(A2DP, Proxy(car))
        audio.start()
        audio.stop()
        audio.refresh()
        main.idle()
        assertFalse(adapter.hasActiveProfileProxy(A2DP))
        assertTrue(changes.isEmpty())
    }

    private class Proxy(vararg initial: BluetoothDevice) : BluetoothProfile {
        var devices = initial.toList()
        override fun getConnectedDevices(): List<BluetoothDevice> = devices
        override fun getConnectionState(device: BluetoothDevice): Int = error("Unexpected lookup")
        override fun getDevicesMatchingConnectionStates(states: IntArray): List<BluetoothDevice> =
            error("Only connected devices are relevant")
    }
}

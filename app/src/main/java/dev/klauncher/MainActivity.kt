package dev.klauncher

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.klauncher.hub.HubStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    internal val launcher by lazy { Launcher(this) }
    private val keys by lazy { HardwareKeys(launcher) { editorConnected } }
    private val editorConnected get() = window.currentFocus?.onCheckIsTextEditor() == true
    private val homeRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        // On cancellation do not redirect to Settings or ask again.
        if (result.resultCode == RESULT_OK) launcher.refreshApps()
    }
    private val calendarAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        launcher.planner.readPermissionResult(granted)
        launcher.refreshDay()
        if (!granted) launcher.message("Календарь отключён. Доступ можно дать в настройках приложения.")
    }
    private val calendarWrite = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        launcher.planner.writePermissionResult(granted)
    }
    private val contactAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        launcher.contacts.permissionResult(granted)
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        launcher.alarms.permissionResult(granted)
    }
    internal val backup = BackupPanel(this)
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        launcher.voice.permissionResult(granted)
    }
    private val voiceModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        launcher.voice.picked(uri)
    }
    private val searchFolder = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        launcher.sources.picked(result.data?.data.takeIf { result.resultCode == RESULT_OK })
    }
    private val profileAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        launcher.profiles.permissionResult()
    }

    private val refresh = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_DATE_CHANGED -> { launcher.profiles.tick(); launcher.refreshDay() }
                else -> launcher.refreshApps()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        // Android clears scheduled alarms on force-stop and when exact access is revoked.
        lifecycleScope.launch(Dispatchers.IO) { ToolAlarms(applicationContext).restore() }
        setContent {
            BackHandler(enabled = launcher.page != Page.HOME) { launcher.back() }
            LauncherScreen(launcher)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { HubStore.state.collect(launcher::updateHub) }
                while (true) {
                    launcher.profiles.tick()
                    launcher.refreshDay()
                    if (launcher.layout.enabled(HomeBlock.WEATHER)) launcher.weather.refresh()
                    launcher.updates.tick()
                    delay(60_000 - System.currentTimeMillis() % 60_000)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        keys.cancel()
        launcher.home()
    }

    override fun onStart() {
        super.onStart()
        val packages = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val time = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
            addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
        }
        ContextCompat.registerReceiver(this, refresh, packages, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, refresh, time, ContextCompat.RECEIVER_NOT_EXPORTED)
        launcher.refreshApps()
    }

    override fun onResume() {
        super.onResume()
        launcher.profiles.resume()
        launcher.universal.resume()
        launcher.refreshPermissions()
        if (launcher.page == Page.VOICE) launcher.voice.refresh()
        if (launcher.page == Page.ALARMS) launcher.alarms.refresh()
        launcher.updates.refreshPermission()
        firstHomeRequest(intent)?.let { request ->
            if (request.action == Settings.ACTION_HOME_SETTINGS) {
                launcher.homeSettings()
            } else {
                try {
                    homeRequest.launch(request)
                } catch (_: ActivityNotFoundException) {
                    launcher.homeSettings()
                } catch (_: SecurityException) {
                    launcher.homeSettings()
                }
            }
        }
    }

    override fun onPause() {
        keys.cancel()
        launcher.profiles.pause()
        launcher.voice.interrupt()
        launcher.universal.pause()
        if (launcher.page == Page.HOME) launcher.contacts.clear()
        super.onPause()
    }

    override fun onStop() {
        launcher.weather.stop()
        launcher.updates.leave()
        launcher.clearContacts()
        unregisterReceiver(refresh)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            keys.cancel()
            launcher.voice.interrupt()
        }
    }

    internal fun askProfileWifi() {
        if (BuildConfig.WEATHER_ENABLED) profileAccess.launch(arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
        ))
    }

    internal fun askProfileAudio() {
        if (Build.VERSION.SDK_INT >= 31) profileAccess.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
        else launcher.profiles.permissionResult()
    }

    internal fun askMicrophone() = microphone.launch(Manifest.permission.RECORD_AUDIO)
    internal fun pickSearchFolder() = searchFolder.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
    internal fun pickVoiceModel() = voiceModel.launch(arrayOf("*/*"))
    internal fun askCalendar() = calendarAccess.launch(Manifest.permission.READ_CALENDAR)
    internal fun askCalendarWrite() = calendarWrite.launch(Manifest.permission.WRITE_CALENDAR)
    internal fun askContacts() = contactAccess.launch(Manifest.permission.READ_CONTACTS)
    internal fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // Titan firmware can also emit gesture key codes and screen touches from the pad.
    // A real finger on the display must still be able to scroll and select text.
    private fun InputEvent.fromPad() = isFromSource(InputDevice.SOURCE_TOUCHPAD) || device?.name == "touchPad"

    // Public Activity callback. AndroidX marks its intermediate bridge as library-only.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (editorConnected && event.fromPad()) || keys.dispatch(event) || super.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        (editorConnected && ev.fromPad()) || super.dispatchTouchEvent(ev)

    // Capacitive keyboards can present as a wheel or a trackpad. Native touch scrolling
    // stays with Compose. Do not interpret ordinary pointer motion as a command.
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_SCROLL) {
            // The IME receives the swipe upstream. Never also move the launcher selection.
            if (editorConnected || launcher.editingQuery) return ev.fromPad() || super.dispatchGenericMotionEvent(ev)
            val amount = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (amount != 0f && launcher.move(if (amount < 0) 1 else -1)) return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }
}

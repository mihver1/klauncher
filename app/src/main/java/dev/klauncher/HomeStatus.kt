package dev.klauncher

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

/** Initial sticky state (if any), plus changes only while this block is on screen. */
private fun Context.observe(action: String, update: (Intent?) -> Unit): () -> Unit {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = update(intent)
    }
    val initial = try {
        ContextCompat.registerReceiver(this, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    } catch (_: RuntimeException) {
        update(null)
        return {}
    }
    update(initial)
    return { unregisterReceiver(receiver) }
}

internal fun homeBattery(intent: Intent?): String {
    if (intent == null || !intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return "Батарея —"
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (scale <= 0 || level !in 0..scale) return "Батарея —"
    val charging = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING
    val percent = (level * 100L + scale / 2) / scale
    return if (charging) "Зарядка · $percent%" else "Батарея · $percent%"
}

internal const val UNKNOWN_NETWORK = "Сеть · нет данных"

@Composable
internal fun HomeDevice(ui: Launcher) {
    val context = LocalContext.current
    var battery by remember { mutableStateOf(homeBattery(null)) }
    var network by remember { mutableStateOf(UNKNOWN_NETWORK) }
    LifecycleStartEffect(context) {
        val stopBattery = context.observe(Intent.ACTION_BATTERY_CHANGED) { battery = homeBattery(it) }
        val stopNetwork = context.observeConnection { network = it }
        onStopOrDispose { stopBattery(); stopNetwork() }
    }
    Rule()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Label(battery, 39, Modifier.clickable { ui.openExternal(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
            .padding(vertical = 16.u), Ink)
        Label(network, 39, Modifier.clickable { ui.openExternal(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
            .padding(start = 22.u, top = 16.u, bottom = 16.u), Soft)
    }
}

@Composable
internal fun HomeAlarm(ui: Launcher) {
    val context = LocalContext.current
    var next by remember { mutableStateOf<AlarmManager.AlarmClockInfo?>(null) }
    LifecycleStartEffect(context) {
        val stop = context.observe(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED) {
            next = runCatching { context.getSystemService(AlarmManager::class.java)?.nextAlarmClock }.getOrNull()
        }
        onStopOrDispose { stop() }
    }
    val alarm = next ?: return
    val at = Instant.ofEpochMilli(alarm.triggerTime).atZone(ui.now.zone)
    if (at.isAfter(ui.now)) HomeDetail("БУДИЛЬНИК", "Android", alarmDate(at, ui.now)) {
        val show = alarm.showIntent
        if (show == null || runCatching { show.send() }.isFailure) ui.openExternal(Intent(AlarmClock.ACTION_SHOW_ALARMS))
    }
}

// The receiver can fire, cancel or snooze alarms while Home is visible. Observe the store
// rather than parsing every saved record once per second or keeping an AlarmPanel open.
private fun Context.activeAlarms() = callbackFlow {
    val prefs = getSharedPreferences("tool_alarms", Context.MODE_PRIVATE)
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
    prefs.registerOnSharedPreferenceChangeListener(listener)
    trySend(Unit)
    awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
}.conflate().map { ToolAlarms(this).active() }.flowOn(Dispatchers.IO)

@Composable
internal fun HomeSignals(ui: Launcher) {
    val context = LocalContext.current.applicationContext
    val active by remember(context) { context.activeAlarms() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val timers = active.filter { it.timer }
    if (timers.isNotEmpty()) TimerRows(ui, timers)
    val reminder = active.firstOrNull { !it.timer } ?: return
    val at = Instant.ofEpochMilli(reminder.atMillis).atZone(ui.now.zone)
    HomeDetail("НАПОМНИТЬ", reminder.title, alarmDate(at, ui.now, precise = at.second != 0)) {
        ui.openTool(ToolKind.REMINDER)
    }
}

@Composable
private fun TimerRows(ui: Launcher, timers: List<ToolAlarm>) {
    val clock = remember { flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(1_000)
        }
    } }
    val now by clock.collectAsStateWithLifecycle(initialValue = System.currentTimeMillis())
    timers.take(2).forEachIndexed { i, timer ->
        val label = if (i == 1 && timers.size > 2) "ТАЙМЕР +${timers.size - 2}" else "ТАЙМЕР"
        val remaining = countdown((timer.atMillis - now + 999) / 1_000)
        HomeDetail(label, timer.title, remaining) { ui.openTool(ToolKind.TIMER) }
    }
}

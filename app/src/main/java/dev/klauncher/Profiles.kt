package dev.klauncher

import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Manual choices pause automation indefinitely. No sensors, scans or background worker. */
internal class Profiles(private val activity: MainActivity, private val ui: Launcher) {
    val store = ProfileStore(activity)
    val active get() = store.active
    val automatic get() = store.automatic
    val inbox get() = store.filters.getValue(active)
    val menu = ProfileMenu(ui, this)
    var wifi by mutableStateOf<String?>(null); private set
    var devices by mutableStateOf(emptyMap<String, String>()); private set
    var wifiAllowed by mutableStateOf(false); private set
    var audioAllowed by mutableStateOf(false); private set
    private var resumed = false
    private var listening = false
    private var syncing = false
    private var settle: Job? = null
    private val audio = ProfileAudio(activity) { snapshot ->
        menu.resetPicker()
        devices = snapshot
        if (!syncing) evaluate()
    }

    fun run(target: String) {
        if (ui.page != Page.HOME && ui.page != Page.PROFILES) return
        val all = LauncherProfile.entries
        when (target) {
            "PICK" -> ui.showProfiles()
            "NEXT" -> manual(all[(active.ordinal + 1) % all.size])
            "AUTO" -> enable()
            else -> all.find { it.name == target }?.let { manual(it) }
        }
    }

    fun manual(profile: LauncherProfile, announce: Boolean = true) {
        val paused = automatic
        ui.home()
        select(profile, false)
        tick()
        if (announce) ui.message(if (paused) "${profile.title} · Автовыбор выключен" else "Профиль: ${profile.title}")
    }

    fun enable() {
        if (!store.configured) return ui.message("Сначала настрой правило профиля через R")
        ui.home()
        store.select(active, true)
        tick()
        ui.message("Автовыбор включён")
    }

    private fun select(profile: LauncherProfile, auto: Boolean) {
        val changed = active != profile
        store.select(profile, auto)
        if (changed) ui.applyProfile()
    }

    fun resume() { resumed = true; tick() }
    fun pause() { resumed = false; tick() }

    fun requestAccess() {
        if (ui.page != Page.PROFILES || !resumed) return
        when (menu.pane) {
            ProfilePane.WIFI -> if (BuildConfig.WEATHER_ENABLED && !ProfileWifi.allowed(activity)) activity.askProfileWifi() else tick()
            ProfilePane.AUDIO -> if (!ProfileAudio.allowed(activity)) activity.askProfileAudio() else tick()
            else -> Unit
        }
    }

    fun permissionResult() {
        tick()
        if (ui.page != Page.PROFILES) return
        val denied = when (menu.pane) {
            ProfilePane.AUDIO -> !ProfileAudio.allowed(activity)
            ProfilePane.WIFI -> !ProfileWifi.allowed(activity)
            else -> false
        }
        if (denied) ui.message("Нет доступа. Правила можно использовать и без этого разрешения")
    }

    // Check only while the launcher is in front, only for configured rules or an open picker.
    fun tick() {
        val picking = resumed && ui.page == Page.PROFILES
        val selecting = resumed && automatic && ui.page == Page.HOME
        val useWifi = BuildConfig.WEATHER_ENABLED && ((picking && menu.pane == ProfilePane.WIFI) ||
            (selecting && store.rules.values.any { it.wifi != null }))
        val useAudio = (picking && menu.pane == ProfilePane.AUDIO) ||
            (selecting && store.rules.values.any { it.audio != null })
        val canReadWifi = useWifi && ProfileWifi.allowed(activity)
        val canReadAudio = useAudio && ProfileAudio.allowed(activity)
        val current = if (canReadWifi) ProfileWifi.current(activity) else null
        if (wifiAllowed != canReadWifi || audioAllowed != canReadAudio || wifi != current) menu.resetPicker()
        wifiAllowed = canReadWifi
        audioAllowed = canReadAudio
        wifi = current
        syncing = true
        when {
            !audioAllowed -> {
                settle?.cancel()
                settle = null
                if (listening) audio.stop()
                listening = false
            }
            listening -> audio.refresh()
            else -> {
                listening = true
                // Proxies arrive asynchronously. Do not flash another profile on every return Home.
                if (selecting) settle = activity.lifecycleScope.launch {
                    delay(600)
                    settle = null
                    evaluate()
                }
                audio.start()
            }
        }
        syncing = false
        evaluate()
    }

    private fun evaluate() {
        if (!resumed || !automatic || ui.page != Page.HOME || ui.backup.busy) return
        val result = resolveProfile(store.rules, ui.dayClock(), wifi?.let { store.token("wifi", it) },
            devices.keys.mapTo(mutableSetOf()) { store.token("audio", it) })
        if (settle != null && devices.isEmpty()) return
        select(result, true)
    }
}

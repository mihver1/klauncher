package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import dev.klauncher.hub.HubScope
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

internal val profileTargets = buildMap {
    put("NEXT", "Следующий профиль")
    put("PICK", "Выбрать из списка")
    for (profile in LauncherProfile.entries) put(profile.name, profile.title)
    put("AUTO", "Вернуть автовыбор")
}

/** Initial view only, not a separate inbox. Hiding text, history and permissions stay global. */
internal enum class ProfileInbox(val label: String, val tab: HubTab = HubTab.ALL, val scope: HubScope = HubScope.ALL) {
    ALL("Все"), PEOPLE("Люди", HubTab.PEOPLE), OTHER("Прочее", HubTab.OTHER),
    FAVORITES("Избранные", scope = HubScope.FAVORITES), IMPORTANT("Важные", scope = HubScope.IMPORTANT),
}

internal class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("launcher_profiles", Context.MODE_PRIVATE)
    private fun get(key: String) = prefs.all[key] as? String
    private val salt by lazy {
        get("salt") ?: UUID.randomUUID().toString().also { prefs.edit { putString("salt", it) } }
    }

    // Persist match tokens only, never the SSID, Bluetooth address or display name.
    fun token(type: String, id: String): String {
        val bytes = "$salt:$type:$id".toByteArray()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    var active by mutableStateOf(LauncherProfile.entries.find { it.name == get("active") } ?: LauncherProfile.HOME)
        private set
    var filters by mutableStateOf(LauncherProfile.entries.associateWith { owner ->
        ProfileInbox.entries.find { it.name == get("inbox.$owner") } ?: ProfileInbox.ALL
    }); private set
    var rules by mutableStateOf(LauncherProfile.entries.associateWith { owner ->
        ProfileRule(ProfileSchedule.parse(get("time.$owner")),
            get("wifi.$owner").takeIf { BuildConfig.WEATHER_ENABLED }, get("audio.$owner"))
    }); private set
    val configured get() = rules.values.any { it != ProfileRule() }
    var automatic by mutableStateOf(prefs.all["auto"] == true && configured); private set

    fun select(owner: LauncherProfile, auto: Boolean) {
        if (active == owner && automatic == auto) return
        prefs.edit { putString("active", owner.name); putBoolean("auto", auto) }
        active = owner
        automatic = auto
    }

    fun filter(owner: LauncherProfile, value: ProfileInbox) {
        prefs.edit { putString("inbox.$owner", value.name) }
        filters = filters + (owner to value)
    }

    fun save(owner: LauncherProfile, rule: ProfileRule) {
        val next = if (BuildConfig.WEATHER_ENABLED) rule else rule.copy(wifi = null)
        rules = rules + (owner to next)
        if (!configured) automatic = false
        prefs.edit {
            putString("time.$owner", next.schedule?.encode())
            // Switching APK variants must not destroy a standard-only condition.
            if (BuildConfig.WEATHER_ENABLED) putString("wifi.$owner", next.wifi)
            putString("audio.$owner", next.audio)
            putBoolean("auto", automatic)
        }
    }
}

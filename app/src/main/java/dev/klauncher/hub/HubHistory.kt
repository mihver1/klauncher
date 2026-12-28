package dev.klauncher.hub

import android.content.Context
import android.os.Process
import androidx.core.content.edit
import org.json.JSONObject

internal const val HISTORY_LIMIT = 100

internal enum class HubRetention(val days: Int, val label: String) {
    OFF(0, "Выкл."), DAY(1, "24 часа"), WEEK(7, "7 дней"), MONTH(30, "30 дней");

    fun cutoff(now: Long) = now - days * 86_400_000L
}

/** Deliberately not a HubItem. No notification key, package, actions, or parcelables survive. */
internal data class HubRecord(val id: String, val time: Long, val app: String, val title: String, val body: String) {
    fun encode() = JSONObject().put("time", time).put("app", app).put("title", title).put("body", body).toString()
}

/** A separate, backup-excluded preference file. The listener and activity share the same process. */
internal class HubHistory(context: Context) {
    private val prefs = context.getSharedPreferences("hub_history", Context.MODE_PRIVATE)
    private companion object { val lock = Any() }

    val retention: HubRetention get() {
        val days = prefs.getInt("days", 0)
        return HubRetention.entries.find { it.days == days } ?: HubRetention.OFF
    }

    fun select(next: HubRetention, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val old = retention
        // Changing from off must not backfill existing notices. Increasing the window must not
        // bring back older active notifications which have already expired.
        val since = maxOf(prefs.getLong("since", 0L), old.cutoff(now))
        prefs.edit {
            if (next == HubRetention.OFF) clear() else {
                putInt("days", next.days)
                putLong("since", since)
            }
        }
        read(now)
    }

    fun clear(now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val mode = retention
        prefs.edit {
            clear()
            if (mode != HubRetention.OFF) {
                putInt("days", mode.days)
                putLong("since", now)
            }
        }
    }

    fun read(now: Long = System.currentTimeMillis()) = record(emptyList(), now)

    fun record(items: List<HubItem>, now: Long = System.currentTimeMillis()): List<HubRecord> = synchronized(lock) {
        val mode = retention
        if (mode == HubRetention.OFF) return@synchronized emptyList()
        val cutoff = maxOf(prefs.getLong("since", now), mode.cutoff(now))
        val saved = prefs.all.filterKeys { it.startsWith("row:") }
        val old = saved.mapNotNull { (id, raw) ->
            runCatching {
                val json = JSONObject(raw as String)
                HubRecord(id, json.getLong("time"), json.getString("app").take(128),
                    json.getString("title").take(256), json.getString("body").take(512))
            }.getOrNull()
        }
        // A work profile can later be locked or deleted. Never copy its previews into personal storage.
        val localProfile = Process.myUserHandle().hashCode()
        val incoming = items.asSequence().filter { it.profile == localProfile && it.time > cutoff && it.time <= now }
            .sortedByDescending { it.time }.take(HISTORY_LIMIT).map {
                HubRecord("row:${it.versionId}", it.time, it.sourceLabel.take(128),
                    it.previewTitle.take(256), it.previewBody.take(512))
            }
        val rows = (incoming + old.asSequence()).filter { it.time > cutoff && it.time <= now }
            .distinctBy { it.id }.sortedByDescending { it.time }.take(HISTORY_LIMIT).toList()
        if (rows != old || old.size != saved.size) {
            val keep = rows.associateBy { it.id }
            val removed = saved.keys - keep.keys
            val changed = rows - old.toSet()
            if (removed.isNotEmpty() || changed.isNotEmpty()) prefs.edit {
                removed.forEach { remove(it) }
                changed.forEach { putString(it.id, it.encode()) }
            }
        }
        rows
    }
}

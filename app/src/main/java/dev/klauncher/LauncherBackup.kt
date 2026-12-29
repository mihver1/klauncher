package dev.klauncher

import android.annotation.SuppressLint
import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import dev.klauncher.catalog.WORK_PREFIX
import dev.klauncher.catalog.bindingsJson
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import org.json.JSONObject

/** Only messages created here, never parser errors containing private file contents, reach the UI. */
internal class BackupProblem(val feedback: String) : IllegalArgumentException(feedback)

/** Portable settings only. Never export a preferences file, launch intent or a search argument. */
internal data class LauncherBackup(
    val bindings: Map<Char, String>,
    val rules: List<QuickRule>,
    val tint: Tint,
    val holds: Map<String, String> = emptyMap(),
) {
    val keyCount get() = bindings.size + holds.size
    private val version get() = if (holds.isEmpty()) 1 else 2

    private fun validate() {
        require(bindings.all { (key, id) -> key in 'A'..'Z' && appId(id) })
        require(rules.size <= MAX_RULES)
        val prefixes = mutableSetOf<String>()
        for (rule in rules) {
            require(rule == rule.normalized() && rule.error() == null && prefixes.add(rule.prefix))
            require(safeText(rule.title) && safeText(rule.url))
            // Only QuickRule may validate/expand an HTTPS template; all other URLs must be empty.
            require(when (rule.target) {
                QuickRule.WEB, QuickRule.SHARE, QuickRule.DIAL -> true
                else -> rule.target in commands || appId(rule.target) || shortcutId(rule.target)
            })
        }
        for ((key, text) in holds) {
            val slot = HoldSlot.parse(key)
            require(slot.shift || slot.letter !in bindings)
            val action = HoldAction.parse(text)
            val value = action.value
            require(action.portable && safeText(value))
            require(when (action.kind) {
                HoldKind.APP -> slot.shift && appId(value)
                HoldKind.SHORTCUT -> shortcutId(value)
                HoldKind.COMMAND -> value in prefixes
                HoldKind.SETTINGS -> HoldAction.settings.any { it.name == value }
                HoldKind.SITE -> value.startsWith("https://") && smartTarget(value) == SmartTarget(TargetKind.WEB, value)
                HoldKind.TIMER -> parseTimeCommand(value, true, java.time.ZonedDateTime.now()) != null
                HoldKind.NOTE, HoldKind.EVENT -> value.isEmpty()
                HoldKind.SMS, HoldKind.DIAL, HoldKind.PROFILE, HoldKind.MACRO -> false
            })
        }
    }

    fun encode(): ByteArray {
        try {
            validate()
        } catch (_: IllegalArgumentException) {
            throw BackupProblem("Проверь назначения и команды · лимит 256 команд")
        }
        val json = JSONObject().put("format", FORMAT).put("version", version)
            .put("bindings", bindingsJson(bindings)).put("rules", rulesJson(rules)).put("tint", tint.name)
        if (holds.isNotEmpty()) json.put("holds", holdsJson(holds))
        return json.toString().encodeToByteArray(throwOnInvalidSequence = true).also { checkSize(it.size) }
    }

    /** One disk transaction for all three settings. Other dashboard keys (e.g. calendars) stay local. */
    @SuppressLint("UseKtx") // KTX edit(commit = true) discards the Boolean needed for rollback.
    fun restore(context: Context, profile: LauncherProfile = LauncherProfile.HOME) {
        validate()
        val prefs = context.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
        // A phone row or a work-profile serial only makes sense on the original device.
        // Keep local-only slots and commands unless their key/prefix is explicitly reassigned.
        val store = HoldStore(context, dev.klauncher.catalog.AppCatalog(context), profile)
        val existing = store.local
        val previousRules = CommandStore(context).load()
        val localRules = previousRules.filter { local ->
            local.target.startsWith(WORK_PREFIX) && rules.none { it.prefix == local.prefix }
        }
        val keep = existing.filter { (slot, action) ->
            val local = !action.portable || (action.kind == HoldKind.COMMAND && localRules.any { it.prefix == action.value })
            local && slot.title !in holds && (slot.shift || slot.letter !in bindings)
        }
        val restored = keep + bindings.mapKeys { HoldSlot(it.key) }.mapValues { HoldAction(HoldKind.APP, it.value) } +
            holds.entries.associate { HoldSlot.parse(it.key) to HoldAction.parse(it.value) }
        val combined = rules + localRules
        val next = HoldStore.encoded(profile, restored).toMutableMap()
        next["rules"] = rulesJson(combined).toString()
        next["tint"] = tint.name
        // Do not arm an inactive slot with a new destination under a familiar prefix.
        val unchanged = previousRules.intersect(combined.toSet()).map { it.prefix }.toSet()
        for (owner in LauncherProfile.entries) if (owner != profile) {
            val slots = store.read(owner)
            val safe = slots.filterValues { it.kind != HoldKind.COMMAND || it.value in unchanged }
            if (safe != slots) next.putAll(HoldStore.encoded(owner, safe))
        }
        val previous = next.keys.associateWith { prefs.getString(it, null) }
        fun commit(values: Map<String, String?>): Boolean {
            val edit = prefs.edit()
            for ((key, value) in values) edit.putString(key, value)
            return edit.commit()
        }
        var saved = false
        try {
            saved = commit(next)
            if (!saved) throw IOException()
        } finally {
            // SharedPreferences can change its in-memory view even when the disk write failed.
            if (!saved) commit(previous)
        }
    }

    companion object {
        const val MAX_BYTES = 256 * 1024
        private const val MAX_RULES = 256
        private const val FORMAT = "dev.klauncher"
        fun portable(values: Map<HoldSlot, HoldAction>, rules: List<QuickRule>, tint: Tint): LauncherBackup {
            val commands = rules.filterNot { it.target.startsWith(WORK_PREFIX) }
            val actions = values.filterValues { action ->
                action.portable && (action.kind != HoldKind.COMMAND || commands.any { it.prefix == action.value })
            }
            return LauncherBackup(actions.plainApps(), commands, tint, actions.extraHolds())
        }

        private val commands = Command.entries.map { "command:${it.name}" }.toSet()
        private val pkg = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)*""")
        private val activityName = Regex("""[\p{L}_$][\p{L}\p{N}_$]*(?:\.[\p{L}_$][\p{L}\p{N}_$]*)*""")

        // These remain inert catalog keys. Uninstalled apps and unavailable shortcuts cannot launch.
        private fun validPackage(value: String) = value.length <= 255 && pkg.matches(value)

        private fun appId(id: String) = id.length in 3..768 && validPackage(id.substringBefore('/')) &&
            activityName.matches(id.substringAfter('/', ""))

        private fun shortcutId(id: String): Boolean {
            if (!id.startsWith("shortcut:")) return false
            val value = id.removePrefix("shortcut:")
            // The opaque, app-defined ID can itself contain a colon or slash. It is never parsed as a URI.
            val shortcut = value.substringAfter('/', "")
            return validPackage(value.substringBefore('/')) && shortcut.length <= 2048 &&
                shortcut.isNotBlank() && safeText(shortcut)
        }

        private fun safeText(value: String) = value.none {
            it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069'
        } && Charsets.UTF_8.newEncoder().canEncode(value)

        private fun checkSize(size: Int) {
            if (size > MAX_BYTES) throw BackupProblem("Размер копии больше 256 КБ")
        }

        fun read(input: InputStream): LauncherBackup {
            // Providers need not know the document length. Never read the entire stream unbounded.
            val buffer = ByteArray(MAX_BYTES + 1)
            var size = 0
            while (true) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                if (count == 0) throw IOException()
                size += count
                checkSize(size)
            }
            try {
                val text = buffer.decodeToString(0, size, throwOnInvalidSequence = true)
                checkEscapes(text)
                return JsonReader(StringReader(text)).use { it.document().also { data -> data.validate() } }
            } catch (e: BackupProblem) {
                throw e
            } catch (_: Exception) {
                throw BackupProblem("Некорректная копия KLauncher. Настройки не изменены")
            }
        }

        // Android JsonReader accepts unknown escapes even in strict mode.
        private fun checkEscapes(text: String) {
            var at = text.indexOf('\\')
            while (at >= 0) {
                val escape = text[at + 1]
                require(escape in "\"\\/bfnrtu")
                if (escape == 'u') require((at + 2..at + 5).all { text[it] in "0123456789abcdefABCDEF" })
                at = text.indexOf('\\', at + 2)
            }
        }

        // Consume a fixed-depth schema, rejecting duplicates and coercions rather than using opt*.
        private fun JsonReader.fields(consume: (String) -> Unit) {
            beginObject()
            val seen = mutableSetOf<String>()
            while (hasNext()) {
                val name = nextName()
                require(seen.add(name))
                consume(name)
            }
            endObject()
        }

        private fun JsonReader.string(): String {
            require(peek() == JsonToken.STRING)
            return nextString()
        }

        private fun JsonReader.strings(limit: Int): Map<String, String> = buildMap {
            fields { name -> require(size < limit); put(name, string()) }
        }

        private fun JsonReader.document(): LauncherBackup {
            var format: String? = null
            var version: String? = null
            var tint: Tint? = null
            var bindings: Map<Char, String>? = null
            var holds: Map<String, String>? = null
            var rules: List<QuickRule>? = null
            fields { key ->
                when (key) {
                    "format" -> format = string()
                    "version" -> { require(peek() == JsonToken.NUMBER); version = nextString() }
                    "tint" -> tint = Tint.valueOf(string())
                    "bindings" -> bindings = strings(26).mapKeys { it.key.single() }
                    "holds" -> holds = strings(52)
                    "rules" -> rules = buildList {
                        beginArray()
                        while (hasNext()) {
                            require(size < MAX_RULES)
                            val obj = strings(4)
                            add(QuickRule(obj.getValue("prefix"), obj.getValue("title"),
                                obj.getValue("target"), obj.getValue("url")))
                        }
                        endArray()
                    }
                    else -> throw IllegalArgumentException()
                }
            }
            require(peek() == JsonToken.END_DOCUMENT && format == FORMAT && version != null)
            when (version) {
                "1" -> require(holds == null)
                "2" -> require(!holds.isNullOrEmpty())
                else -> throw BackupProblem("Версия копии не поддерживается")
            }
            return LauncherBackup(requireNotNull(bindings), requireNotNull(rules), requireNotNull(tint), holds.orEmpty())
        }
    }
}

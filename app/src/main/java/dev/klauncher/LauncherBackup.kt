package dev.klauncher

import android.annotation.SuppressLint
import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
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
) {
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
    }

    fun encode(): ByteArray {
        try {
            validate()
        } catch (_: IllegalArgumentException) {
            throw BackupProblem("Проверь назначения и команды · лимит 256 команд")
        }
        val json = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("bindings", bindingsJson(bindings)).put("rules", rulesJson(rules)).put("tint", tint.name)
        return json.toString().encodeToByteArray(throwOnInvalidSequence = true).also { checkSize(it.size) }
    }

    /** One disk transaction for all three settings. Other dashboard keys (e.g. calendars) stay local. */
    @SuppressLint("UseKtx") // KTX edit(commit = true) discards the Boolean needed for rollback.
    fun restore(context: Context) {
        validate()
        val prefs = context.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
        val next = mapOf("bindings" to bindingsJson(bindings).toString(),
            "rules" to rulesJson(rules).toString(), "tint" to tint.name)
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
        private const val VERSION = 1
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
            var rules: List<QuickRule>? = null
            fields { key ->
                when (key) {
                    "format" -> format = string()
                    "version" -> { require(peek() == JsonToken.NUMBER); version = nextString() }
                    "tint" -> tint = Tint.valueOf(string())
                    "bindings" -> bindings = strings(26).mapKeys { it.key.single() }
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
            if (version != VERSION.toString()) throw BackupProblem("Версия копии не поддерживается")
            return LauncherBackup(requireNotNull(bindings), requireNotNull(rules), requireNotNull(tint))
        }
    }
}

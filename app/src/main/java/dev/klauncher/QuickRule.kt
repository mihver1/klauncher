package dev.klauncher

import android.content.Context
import androidx.core.content.edit
import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** Non-template targets refer to the current launch catalog, never a serialized Intent. */
internal data class QuickRule(
    val prefix: String = "",
    val title: String = "",
    val target: String = WEB,
    val url: String = "",
) {
    val takesText get() = target == SHARE || target == DIAL || (target == WEB && TOKEN in url)
    val hint get() = when {
        target == DIAL -> "номер"
        target == SHARE -> "текст"
        takesText -> "запрос"
        else -> ""
    }
    val usage get() = if (takesText) "$prefix <$hint>" else prefix

    // The query may affect the path or query string, but never the scheme, host or port.
    val host: String? get() {
        if (target != WEB || !url.startsWith("https://") || url.length > 2048) return null
        if (url.count { it == '{' } > 8) return null // Bound the size of expanded Android intents.
        val uri = runCatching { URI(url.replace(TOKEN, "query")) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null || uri.port > 65535 || !url.startsWith("https://${uri.rawAuthority}")) return null
        return uri.host?.takeIf { it.isNotEmpty() }
    }

    fun normalized() = copy(
        prefix = prefix.trim().lowercase(), title = title.trim(),
        url = if (target == WEB) url.trim() else "",
    )

    fun error(): String? = when {
        !prefixPattern.matches(prefix) -> "Префикс: 1–24 знака без пробелов. Например, gh, работа или !"
        target == WEB && host == null -> "Нужна ссылка https:// с адресом сайта. Поставь {q} после адреса."
        title.isBlank() || title.length > 60 || title.any { it.isISOControl() } -> "Введи название от 1 до 60 знаков"
        target.isBlank() -> "Выбери действие"
        else -> null
    }

    fun link(text: String): String? {
        if (host == null || (takesText && text.isBlank())) return null
        val encoded = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        return url.replace(TOKEN, encoded)
    }

    companion object {
        const val WEB = "web"
        const val SHARE = "share"
        const val DIAL = "dial"
        const val TOKEN = "{q}"
        private val prefixPattern = Regex("""[\p{L}\p{Nd}_!@#%+/:=.-]{1,24}""")
        val defaults = listOf(
            QuickRule("g", "Google", url = "https://www.google.com/search?q={q}"),
            QuickRule("gh", "GitHub", url = "https://github.com/search?q={q}"),
            QuickRule("yt", "YouTube", url = "https://www.youtube.com/results?search_query={q}"),
            QuickRule("map", "Карты", url = "https://www.google.com/maps/search/?api=1&query={q}"),
            QuickRule("send", "Поделиться текстом", SHARE),
        )
    }
}

internal data class Invocation(val rule: QuickRule, val text: String = "") {
    val ready get() = !rule.takesText || text.isNotBlank()
}

/** Only an exact prefix can consume words. Never forward a fuzzy match to another app. */
internal fun List<QuickRule>.matchCommand(input: String): Invocation? {
    val trimmed = input.trimStart()
    val token = trimmed.takeWhile { !it.isWhitespace() }.lowercase()
    val rule = firstOrNull { it.prefix == token } ?: return null
    val argument = trimmed.dropWhile { !it.isWhitespace() }.trim()
    if (!rule.takesText && argument.isNotEmpty()) return null
    return Invocation(rule, argument)
}

internal fun rulesJson(rules: List<QuickRule>) = JSONArray().apply {
    for (r in rules) put(JSONObject().put("prefix", r.prefix).put("title", r.title)
        .put("target", r.target).put("url", r.url))
}

internal class CommandStore(context: Context) {
    private val prefs = context.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("search_commands", Context.MODE_PRIVATE)

    fun load(): List<QuickRule> {
        val raw = prefs.getString("rules", null) ?: legacy.getString("rules", null) ?: return QuickRule.defaults
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            QuickRule(obj.optString("prefix"), obj.optString("title"), obj.optString("target"),
                obj.optString("url")).normalized().takeIf { it.error() == null }
        }.distinctBy { it.prefix }
    }

    fun save(rules: List<QuickRule>) {
        // A saved empty list is different from first use. Search arguments are never persisted.
        prefs.edit { putString("rules", rulesJson(rules).toString()) }
    }
}

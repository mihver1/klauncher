package dev.klauncher.catalog

internal const val WORK_PREFIX = "work:"
internal const val WORK_BADGE = "Работа · "

data class LaunchApp(
    val id: String,
    val label: String,
    val packageName: String,
    val originalLabel: String = label,
    val aliases: List<String> = emptyList(),
    val favorite: Boolean = false,
) {
    val isWork = id.startsWith(WORK_PREFIX)

    // The badge must stay visible, but not displace an exact app-name match.
    private val title = if (isWork) label.removePrefix(WORK_BADGE) else label
    internal val names = if (originalLabel == title && aliases.isEmpty()) listOf(SearchKeys(title))
        else (listOf(title, originalLabel) + aliases).distinct().map(::SearchKeys)
}

// Precompute each spelling independently: a word must not span two unrelated aliases.
internal class SearchKeys(label: String) {
    val name = SearchName(label.lowercase().replace('ё', 'е'))
    internal val latin = name.text.romanized().let { if (it == name.text) name else SearchName(it) }
}

object AppSearch {
    internal val byName = compareByDescending<LaunchApp> { it.favorite }
        .thenBy { it.names.first().name.text }.thenBy { it.isWork }.thenBy { it.id }

    fun find(apps: List<LaunchApp>, query: String): List<LaunchApp> {
        val lower = query.trim().lowercase()
        if (lower.isEmpty()) return apps

        // Swap first: punctuation on a QWERTY keyboard can be a Russian letter.
        val direct = lower.replace('ё', 'е').replace(separators, "")
        val swapped = buildString {
            for (c in lower) append(otherLayout[c] ?: c)
        }.replace('ё', 'е').replace(separators, "")
        val latin = direct.romanized()

        return apps.mapNotNull { app ->
            val rank = app.names.minOf { keys ->
                minOf(keys.name.rank(direct, 0), keys.name.rank(swapped, 1), keys.latin.rank(latin, 2))
            }
            if (rank == Int.MAX_VALUE) null else app to rank
        }.sortedWith(compareBy<Pair<LaunchApp, Int>> { it.second }.thenBy(byName) { it.first })
            .map { it.first }
    }

    private const val EN = "`qwertyuiop[]asdfghjkl;'zxcvbnm,."
    private const val RU = "ёйцукенгшщзхъфывапролджэячсмитьбю"
    private val otherLayout = (EN + RU).zip(RU + EN).toMap()
}

private val separators = Regex("[^\\p{L}\\p{Nd}]+")

internal class SearchName(val text: String) {
    private val words = text.split(separators).filter { it.isNotEmpty() }
    private val compact = words.joinToString("")
    private val initials = words.joinToString("") { it.take(1) }

    // Match quality first, then literal spelling before layout and transliteration.
    fun rank(term: String, penalty: Int): Int = when {
        term.isEmpty() -> Int.MAX_VALUE
        compact == term -> penalty
        compact.startsWith(term) -> 10 + penalty
        words.any { it.startsWith(term) } -> 20 + penalty
        initials.startsWith(term) -> 30 + penalty
        term in compact -> 40 + penalty
        term.length >= 3 && skipsLetters(term) -> 50 + penalty
        else -> Int.MAX_VALUE
    }

    private fun skipsLetters(term: String): Boolean {
        var next = 0
        for (ch in compact) {
            if (ch == term[next]) next++
            if (next == term.length) return true
        }
        return false
    }
}

// Indexed by Russian letters а..я (ё is folded into е).
private val roman = listOf(
    "a", "b", "v", "g", "d", "e", "zh", "z", "i", "y", "k", "l", "m", "n", "o", "p",
    "r", "s", "t", "u", "f", "kh", "ts", "ch", "sh", "shch", "", "y", "", "e", "yu", "ya",
)

private fun String.romanized(): String = buildString {
    for (c in this@romanized.replace("кс", "x")) {
        if (c in 'а'..'я') append(roman[c - 'а']) else append(c)
    }
}

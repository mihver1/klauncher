package dev.klauncher.update

private val hidden = Regex(
    """(?s)<!--.*?(?:-->|\z)|<(details|script|style)\b.*?(?:</\1>|\z)|```.*?(?:```|\z)""", RegexOption.IGNORE_CASE,
)
private val link = Regex("""!?\[([^\[\]]*)\]\([^)]*\)""")
private val tag = Regex("""<[^<>]*>""")
private val url = Regex("""(?:https?://|ftp://|mailto:|www\.)\S+""", RegexOption.IGNORE_CASE)
private val spaces = Regex("""[\p{C}\p{Z}]+""") // Includes bidi overrides and other control characters.
private val bullet = Regex("""^[-*+] +(?:\[[ xX]\] +)?""")
private val decoration = Regex("[*_`~]")
private val heading = Regex(
    """(?:Что нового(?: в v?[0-9.]+)?|Изменения|What['’]s (?:new|changed)|Release notes|(?:KLauncher )?v?[0-9.]+)[:?]?""",
    RegexOption.IGNORE_CASE,
)
private val footer = Regex(
    """^(?:Установка|Как установить|Какой APK выбрать|Скачать|Контрольные суммы?|SHA-?256|Checksums?|Downloads?|Installation|Full changelog)(?:$|[: ·])""",
    RegexOption.IGNORE_CASE,
)
private val artifact = Regex("""\.apk\b|[0-9a-f]{48}""", RegexOption.IGNORE_CASE)

/** Extract a short plain-text preview, never HTML, links or instructions for the installer. */
internal fun releaseNotes(body: String?): String = body.orEmpty().take(16_384).replace(hidden, "\n")
    .lineSequence().filter { it.isNotBlank() }
    .map { line ->
        line.replace(link) { if (it.value.startsWith('!')) "" else it.groupValues[1] }
            .replace(tag, "").replace(url, "").replace(spaces, " ").trimStart(' ', '>', '#')
            .replace(bullet, "• ").replace(decoration, "").trim()
    }
    .takeWhile { !footer.containsMatchIn(it) }
    .filter { it.any(Char::isLetterOrDigit) && !heading.matches(it) && !artifact.containsMatchIn(it) }
    .take(24).joinToString("\n").boundedNotes()

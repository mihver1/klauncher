package dev.klauncher

import dev.klauncher.hub.HubRecord
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal enum class LocalSource(val label: String) {
    EVENT("Событие"), NOTE("Заметка"), REMINDER("Напоминание"), HISTORY("История Hub"), FILE("Файл"),
    TASK("Задача"),
}

/** Stable keys are only used in the live list. These rows never enter the launch catalog or backups. */
internal sealed class LocalHit(val source: LocalSource, id: String, val label: String) {
    val key = "local:$source:$id"

    class Task(val id: java.util.UUID, title: String, val status: String) : LocalHit(LocalSource.TASK, id.toString(), title)

    class Event(val meeting: Meeting) : LocalHit(LocalSource.EVENT,
        "${meeting.calendarId}:${meeting.id}:${meeting.start}", meeting.title)
    class Note(val item: SavedText, terms: List<String>) : LocalHit(LocalSource.NOTE, item.id,
        excerpt(item.text, terms))
    class Reminder(val item: ToolAlarm) : LocalHit(LocalSource.REMINDER, item.id, item.title)
    class History(val record: HubRecord, terms: List<String>) : LocalHit(LocalSource.HISTORY, record.id,
        excerpt(listOf(record.title, record.body).filter(String::isNotBlank).joinToString(" · "), terms)
            .ifBlank { record.app })
    class Document(val file: FoundFile) : LocalHit(LocalSource.FILE, file.uri.toString(), file.name)
}

private val whitespace = Regex("\\s+")
private val date = DateTimeFormatter.ofPattern("d MMM", ru)
private fun String.folded() = lowercase().replace('ё', 'е')

internal fun matchesUniversal(value: String, terms: List<String>): Boolean {
    val key = value.folded()
    return terms.isNotEmpty() && terms.all { it in key }
}

private fun excerpt(value: String, terms: List<String>): String {
    val line = value.trim().replace(whitespace, " ")
    val key = line.folded()
    val first = terms.map { key.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
    if (first < 20) return line.take(120)
    var start = (first - 8).coerceAtMost(line.lastIndex)
    if (line[start].isLowSurrogate()) start++
    return "…" + line.drop(start).take(120)
}

internal fun LocalHit.subtitle(now: ZonedDateTime): String {
    fun stamp(millis: Long) = Instant.ofEpochMilli(millis).atZone(now.zone)
    return when (this) {
        is LocalHit.Event -> if (meeting.allDay) {
            val day = Instant.ofEpochMilli(meeting.start).atZone(ZoneOffset.UTC)
            "${date.format(day)} · весь день"
        } else alarmDate(stamp(meeting.start), now)
        is LocalHit.Note -> (if (item.pinned) "★  " else "") + date.format(stamp(item.modified))
        is LocalHit.Reminder -> alarmDate(stamp(item.atMillis), now)
        is LocalHit.History -> "${record.app} · ${date.format(stamp(record.time))}"
        is LocalHit.Document -> file.parentLabel
        is LocalHit.Task -> status
    }
}

internal data class LocalQuery(val terms: List<String>, val filesOnly: Boolean) {
    val ready get() = terms.sumOf { it.count(Char::isLetterOrDigit) } >= 2
}

private val fileCommands = setOf("файл", "файлы", "file", "files")
private val localExtensions = setOf(
    "pdf", "txt", "rtf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "csv",
    "epub", "fb2", "jpg", "jpeg", "png", "webp", "heic", "mp3", "mp4", "wav", "m4a", "mkv",
)

/** A bare report.pdf can resemble a domain. Explicit schemes, paths and email stay direct actions. */
internal fun localQuery(
    input: String, rules: List<QuickRule>, rows: List<Entry>, hasFolder: Boolean,
): LocalQuery? {
    val text = input.trimStart()
    if (text.isEmpty() || text.length > 128 || text.startsWith('?') || rows.any { it is Entry.TaskCommand }) return null
    val prefix = text.substringBefore(' ').lowercase()
    if (rules.any { it.prefix == prefix } || ToolKind.entries.any { prefix in it.prefixes }) return null
    val scoped = ' ' in text && prefix in fileCommands
    val filename = hasFolder && text.none { it in "/:@?#" } &&
        text.trimEnd().substringAfterLast('.', "").lowercase() in localExtensions
    val filesOnly = scoped || filename
    if (!filesOnly && rows.any { it is Entry.Tool || it is Entry.Answer || it is Entry.Quick || it is Entry.Direct }) {
        return null
    }
    val value = if (scoped) text.substringAfter(' ') else text
    val terms = value.trim().folded().split(whitespace).filter(String::isNotEmpty).distinct()
    val query = LocalQuery(terms, filesOnly)
    return query.takeIf { it.ready || filesOnly }
}

/** Keep the first launch target first; do not let a full contact list bury every other source. */
internal fun mergeSearchResults(catalog: List<Entry>, people: List<Entry.Person>, local: List<Entry.Local>): List<Entry> {
    if (local.isEmpty()) return if (people.isEmpty()) catalog else catalog.take(1) + people + catalog.drop(1)
    val groups = listOf(people) + LocalSource.entries.map { source -> local.filter { it.hit.source == source } }
    val rounds = groups.maxOf { it.size }
    return buildList {
        catalog.firstOrNull()?.let(::add)
        for (i in 0 until rounds) {
            for (group in groups) group.getOrNull(i)?.let(::add)
            catalog.getOrNull(i + 1)?.let(::add)
        }
        addAll(catalog.drop(1 + rounds))
    }
}

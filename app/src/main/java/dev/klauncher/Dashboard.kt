package dev.klauncher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import java.time.Instant
import java.time.format.DateTimeFormatter

private val dateFormat = DateTimeFormatter.ofPattern("EEEE, d MMMM", ru)

@Composable
internal fun ClockText(clock: String, modifier: Modifier = Modifier) {
    val accent = Accent
    Text(buildAnnotatedString {
        append(clock.substringBefore(':'))
        withStyle(SpanStyle(color = accent)) { append(":") }
        append(clock.substringAfter(':'))
    }, modifier, color = White, fontSize = 197.t, letterSpacing = (-8).t, lineHeight = 230.t, maxLines = 1)
}

@Composable
internal fun Dashboard(ui: Launcher) {
    val now = ui.now
    val accent = Accent
    val weather = ui.weather
    val current = weather.display
    val zone = now.zone.id
    val city = if (zone == "Europe/Moscow") "Москва" else zone.substringAfterLast('/').replace('_', ' ')
    val offset = now.offset.id.replace("Z", "+00").removeSuffix(":00").replace("+0", "+").replace("-0", "−")
    val agenda = ui.agenda
    val media = ui.hub.media
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 56.u)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ClockText(clockFormat.format(now), Modifier.weight(1f)
                .combinedClickable(onClick = ui::search, onLongClick = ui::showKeys))
            if (BuildConfig.WEATHER_ENABLED) WeatherBadge(ui, current)
            else Label("UTC$offset", 52, color = Ink, mono = true, spacing = -2f)
        }
        Row(Modifier.fillMaxWidth().clickable { ui.showPreferences() }.padding(bottom = 33.u),
            verticalAlignment = Alignment.CenterVertically) {
            Label(dateFormat.format(now).replaceFirstChar { it.titlecase(ru) }, 45,
                Modifier.weight(1f), color = Ink, spacing = -0.6f)
            val upgrade = ui.updates.release
            val sub = when {
                upgrade != null -> "↑ ${upgrade.version}"
                !BuildConfig.WEATHER_ENABLED -> city
                weather.city == null -> "UTC$offset"
                weather.stale && current != null -> "В ${clockFormat.format(Instant.ofEpochMilli(current.fetchedAt).atZone(now.zone))} · ${weather.city?.name}"
                else -> weather.city?.name.orEmpty()
            }
            Label(sub, 43, Modifier.widthIn(max = 352.u).clickable(enabled = upgrade != null || weather.city != null) {
                ui.showPreferences(if (upgrade != null) Section.UPDATES else Section.WEATHER)
            }, color = if (upgrade != null) Accent else Soft)
        }
        Rule()
        Column(Modifier.fillMaxWidth().heightIn(min = 374.u)) {
            Strip("СЕГОДНЯ", click = { ui.calendar() }, hold = { ui.showPreferences(Section.CALENDARS) })
            if (!agenda.allowed) {
                HomeLine("Подключить календарь", "Для просмотра") { ui.calendar() }
            } else if (ui.prefs.selected?.isEmpty() == true) {
                HomeLine("Выбрать календари", "Не выбраны") { ui.showPreferences(Section.CALENDARS) }
            } else if (agenda.meetings.isEmpty()) {
                HomeLine("Нет планов до конца дня", "Календарь") { ui.calendar() }
            }
            agenda.meetings.forEachIndexed { i, item ->
                val first = i == 0
                val begin = Instant.ofEpochMilli(item.start).atZone(now.zone)
                val minutes = (item.start - now.toInstant().toEpochMilli() + 59_999) / 60_000
                Row(Modifier.fillMaxWidth().clickable { ui.calendar(item) }.heightIn(min = 82.u),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(if (item.allDay) "День" else clockFormat.format(begin), 47, Modifier.width(202.u),
                        color = if (first) White else Soft, mono = true, spacing = -1.5f)
                    Label(item.title, 51, Modifier.weight(1f), if (first) White else Ink, medium = first)
                    if (first && !item.allDay && minutes < 60) {
                        Label(if (minutes <= 0) "сейчас" else "через $minutes мин", 39,
                            Modifier.padding(start = 14.u), Accent, medium = true)
                    }
                }
            }
        }
        Rule()
        Column(Modifier.fillMaxWidth().heightIn(min = 265.u).clickable(onClick = ui::showHub)) {
            val items = ui.hub.items
            val count = items.size
            Strip("HUB", if (count == 0) "" else "$count ${plural(count, "новое", "новых")}", ui::showHub)
            if (count == 0) {
                val title = when {
                    !ui.hubAllowed -> "Подключить уведомления"
                    !ui.hub.connected -> "Подключение…"
                    else -> "Новых уведомлений нет"
                }
                HomeLine(title, "Space") { ui.showHub() }
            } else {
                val grouped = items.groupBy { it.packageName }.values.sortedByDescending { it.size }
                val groups = grouped.take(if (grouped.size > 4) 3 else 4).map { it.first().app to it.size } +
                    if (grouped.size > 4) listOf("Ещё" to grouped.drop(3).sumOf { it.size }) else emptyList()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(25.u)) {
                    groups.forEach { (label, total) ->
                        Column(Modifier.weight(1f)) {
                            Label(total.toString(), 75)
                            Label(label, 41, color = Ink)
                        }
                    }
                }
            }
        }
        Rule()
        Row(Modifier.fillMaxWidth().heightIn(min = 120.u), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            if (media != null) {
                Canvas(Modifier.width(65.u).height(54.u)) {
                    listOf(.3f, .65f, .98f, .5f, .8f, .31f).forEachIndexed { i, h ->
                        val x = (i + .5f) * size.width / 6
                        drawLine(accent, Offset(x, center.y * (1 - h)), Offset(x, center.y * (1 + h)),
                            strokeWidth = size.width / 12, cap = StrokeCap.Round)
                    }
                }
                Spacer(Modifier.width(32.u))
                Label(media.title, 45, Modifier.weight(1f), medium = true)
                Label(media.artist, 42, Modifier.widthIn(max = 390.u), color = Soft)
            } else {
                Hint("↵", "Поиск", ui::search)
                Hint("Alt", "Клавиши", ui::showKeys)
                Hint("⇧␣", "Настройки") { ui.showPreferences() }
            }
        }
    }
}

@Composable
private fun Strip(title: String, info: String = "", click: () -> Unit, hold: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = click, onLongClick = hold).heightIn(min = 106.u),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Label(title, 33, color = Accent, medium = true, mono = true, spacing = 2f)
        Label(info, 37, color = Soft)
    }
}

@Composable
private fun HomeLine(title: String, note: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 104.u),
        verticalAlignment = Alignment.CenterVertically) {
        Label(title, 47, Modifier.weight(1f), color = Ink)
        Label(note, 37, color = Soft)
    }
}

internal fun plural(count: Int, one: String, other: String) =
    if (count % 10 == 1 && count % 100 != 11) one else other

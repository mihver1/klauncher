package dev.klauncher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import dev.klauncher.hub.MediaLine
import dev.klauncher.hub.source
import dev.klauncher.hub.sourceLabel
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
    val blocks = ui.layout.blocks.filter(ui.layout::enabled)
    val docked = blocks.firstOrNull() == HomeBlock.WEATHER
    val media = if (HomeBlock.MEDIA in blocks && !ui.hubTools.privateMode) ui.hub.media else null
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 56.u)) {
        HomeClock(ui, docked)
        blocks.forEach { block ->
            key(block) {
                when (block) {
                    HomeBlock.WEATHER -> if (!docked) HomeWeather(ui)
                    HomeBlock.STATUS -> HomeDevice(ui)
                    HomeBlock.CALENDAR -> HomeCalendar(ui)
                    HomeBlock.TOOLS -> HomeSignals(ui)
                    HomeBlock.ALARM -> HomeAlarm(ui)
                    HomeBlock.NOTE -> HomeNote(ui)
                    HomeBlock.HUB -> HomeHub(ui)
                    HomeBlock.MEDIA -> if (media != null) HomeMedia(media)
                    HomeBlock.TASKS -> HomeTasks(ui)
                }
            }
        }
        if (media == null) {
            Rule()
            Row(Modifier.fillMaxWidth().heightIn(min = 120.u), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Hint("↵", "Поиск", ui::search)
                Hint("Alt", "Клавиши", ui::showKeys)
                Hint("⇧␣", "Настройки") { ui.showPreferences() }
            }
        }
    }
}

@Composable
private fun HomeClock(ui: Launcher, docked: Boolean) {
    val now = ui.now
    val weather = if (docked) ui.weather else null
    val current = weather?.display
    val zone = now.zone.id
    val city = if (zone == "Europe/Moscow") "Москва" else zone.substringAfterLast('/').replace('_', ' ')
    val offset = now.offset.id.replace("Z", "+00").removeSuffix(":00").replace("+0", "+").replace("-0", "−")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ClockText(clockFormat.format(now), Modifier.weight(1f)
            .combinedClickable(onClick = ui::search, onLongClick = ui::showKeys))
        if (docked) WeatherBadge(ui, current)
        else Label("UTC$offset", 52, color = Ink, mono = true, spacing = -2f)
    }
    Row(Modifier.fillMaxWidth().clickable { ui.showPreferences() }.padding(bottom = 22.u),
        verticalAlignment = Alignment.CenterVertically) {
        Label(dateFormat.format(now).replaceFirstChar { it.titlecase(ru) }, 45,
            Modifier.weight(1f), color = Ink, spacing = -0.6f)
        val upgrade = ui.updates.release
        val sub = when {
            upgrade != null -> "↑ ${upgrade.version}"
            weather == null -> city
            weather.city == null -> "UTC$offset"
            weather.stale && current != null -> "В ${clockFormat.format(Instant.ofEpochMilli(current.fetchedAt).atZone(now.zone))} · ${weather.city?.name}"
            else -> weather.city?.name.orEmpty()
        }
        val profile = ui.profiles.active
        Label((if (ui.profiles.automatic) "↻ " else "") + profile.title, 38,
            Modifier.clickable(onClick = ui::showProfiles).padding(horizontal = 20.u), color = Accent, medium = true)
        Label(sub, 43, Modifier.widthIn(max = if (profile == LauncherProfile.CAR) 200.u else 272.u)
            .clickable(enabled = upgrade != null || weather?.city != null) {
            ui.showPreferences(if (upgrade != null) Section.UPDATES else Section.WEATHER)
        }, color = if (upgrade != null) Accent else Soft)
    }
}

@Composable
private fun HomeWeather(ui: Launcher) {
    val weather = ui.weather
    val data = weather.display
    val stale = if (weather.stale && data != null) {
        "В ${clockFormat.format(Instant.ofEpochMilli(data.fetchedAt).atZone(ui.now.zone))} · "
    } else ""
    Rule()
    Row(Modifier.fillMaxWidth().clickable { ui.showPreferences(Section.WEATHER) }.heightIn(min = 92.u),
        verticalAlignment = Alignment.CenterVertically) {
        WeatherGlyph(data, Modifier.size(57.u))
        Label(stale + (weather.city?.name ?: "Погода"), 45, Modifier.weight(1f).padding(horizontal = 24.u), Ink)
        Label(data?.degrees ?: if (weather.refreshing) "…" else "—°", 52, color = if (weather.stale) Soft else White)
    }
}

internal fun Meeting.homeProgress(now: Long): Float? {
    if (allDay || now < start || now >= end) return null
    return ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f)
}

@Composable
private fun HomeCalendar(ui: Launcher) {
    val agenda = ui.agenda
    val now = ui.now
    val millis = now.toInstant().toEpochMilli()
    Rule()
    Column(Modifier.fillMaxWidth().heightIn(min = 260.u)) {
        Strip("СЕГОДНЯ", click = { ui.calendar() }, hold = { ui.showPreferences(Section.CALENDARS) })
        if (!agenda.allowed) {
            HomeLine("Подключить календарь", "Для просмотра") { ui.calendar() }
        } else if (ui.prefs.selected?.isEmpty() == true) {
            HomeLine("Выбрать календари", "Не выбраны") { ui.showPreferences(Section.CALENDARS) }
        } else if (agenda.meetings.isEmpty()) {
            HomeLine("Нет планов до конца дня", "Календарь") { ui.calendar() }
        }
        agenda.meetings.forEachIndexed { index, item ->
            val first = index == 0
            val begin = Instant.ofEpochMilli(item.start).atZone(now.zone)
            val minutes = (item.start - millis + 59_999) / 60_000
            val progress = item.homeProgress(millis)
            Row(Modifier.fillMaxWidth().clickable { ui.calendar(item) }.heightIn(min = 76.u),
                verticalAlignment = Alignment.CenterVertically) {
                Label(if (item.allDay) "День" else clockFormat.format(begin), 47, Modifier.width(202.u),
                    color = if (first) White else Soft, mono = true, spacing = -1.5f)
                Label(item.title, 51, Modifier.weight(1f), if (first) White else Ink, medium = first)
                if (progress != null || (first && !item.allDay && minutes in 1L..59L)) {
                    Label(if (progress != null) "сейчас" else "через $minutes мин", 39,
                        Modifier.padding(start = 14.u), Accent, medium = true)
                }
            }
            if (progress != null) {
                Box(Modifier.fillMaxWidth().height(5.u).progressSemantics(progress).background(Line)) {
                    Spacer(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Accent))
                }
            }
        }
    }
}

@Composable
internal fun HomeDetail(label: String, title: String, value: String = "", click: () -> Unit) {
    Rule()
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 83.u),
        verticalAlignment = Alignment.CenterVertically) {
        Label(label, 33, color = Accent, medium = true, mono = true, spacing = 1f)
        Label(title, 44, Modifier.weight(1f).padding(start = 24.u), Ink)
        if (value.isNotEmpty()) Label(value, 39, Modifier.padding(start = 16.u), White, medium = true)
    }
}

@Composable
private fun HomeNote(ui: Launcher) {
    val note = ui.layout.preview
    if (note == null) {
        HomeDetail("ЗАМЕТКА", "Выбрать закреплённую") { ui.showLayout(); ui.layout.key('P') }
    } else {
        HomeDetail("ЗАМЕТКА", note.text.lineSequence().first().trim().ifEmpty { "Открыть заметку" }) {
            ui.openTool(ToolKind.NOTE, saved = note)
        }
    }
}

@Composable
private fun HomeHub(ui: Launcher) {
    Rule()
    Column(Modifier.fillMaxWidth().heightIn(min = 224.u).clickable(onClick = ui::showHub)) {
        val items = ui.hubTools.homeItems
        val count = items.size
        val inbox = ui.profiles.inbox
        val title = if (inbox == ProfileInbox.ALL) "HUB" else "HUB · ${inbox.label}"
        Strip(title, if (count == 0) "" else "$count ${plural(count, "новое", "новых")}", ui::showHub)
        if (count == 0) {
            val title = when {
                !ui.hubAllowed -> "Подключить уведомления"
                !ui.hub.connected -> "Подключение…"
                else -> "Новых уведомлений нет"
            }
            HomeLine(title, "Space") { ui.showHub() }
        } else {
            val grouped = items.groupBy { it.source }.values.sortedByDescending { it.size }
            val groups = grouped.take(if (grouped.size > 4) 3 else 4).map { it.first().sourceLabel to it.size } +
                if (grouped.size > 4) listOf("Ещё" to grouped.drop(3).sumOf { it.size }) else emptyList()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(25.u)) {
                groups.forEach { (label, total) ->
                    Column(Modifier.weight(1f)) {
                        Label(total.toString(), 68)
                        Label(label, 40, color = Ink)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeMedia(media: MediaLine) {
    val accent = Accent
    Rule()
    Row(Modifier.fillMaxWidth().heightIn(min = 107.u), verticalAlignment = Alignment.CenterVertically) {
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
    }
}

@Composable
private fun HomeTasks(ui: Launcher) {
    val store = ui.tasks.store
    val now = ui.now
    val today = store.today(now.toLocalDate())
    val focus = store.focus
    if (today.isEmpty() && focus == null) return

    val masked = ui.hubTools.privateMode
    Rule()
    Strip("ЗАДАЧИ", "Сегодня · ${today.size}", { ui.showTasks(TaskTab.TODAY) })
    if (focus != null) {
        val title = if (masked) null else store.items.find { it.id == focus.taskId }?.title
        val status = if (focus.pausedAt == null) "Фокус" else "Фокус · пауза"
        val time = "${focus.elapsedMillis(now.toInstant()) / 60_000} мин"
        HomeLine(title ?: status, if (title == null) time else "$status · $time", compact = true) {
            ui.showTasks(TaskTab.FOCUS)
        }
    }
    if (masked) return
    val limit = if (focus == null) 2 else 1
    today.asSequence().filterNot { it.id == focus?.taskId }.take(limit).forEach { task ->
        HomeLine(task.title, compact = true) { ui.showTasks(TaskTab.TODAY, task.id) }
    }
}

@Composable
private fun Strip(title: String, info: String = "", click: () -> Unit, hold: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = click, onLongClick = hold).heightIn(min = 84.u),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Label(title, 33, color = Accent, medium = true, mono = true, spacing = 2f)
        Label(info, 37, color = Soft)
    }
}

@Composable
private fun HomeLine(title: String, note: String = "", compact: Boolean = false, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = if (compact) 83.u else 104.u),
        verticalAlignment = Alignment.CenterVertically) {
        Label(title, 47, Modifier.weight(1f), color = Ink)
        if (note.isNotEmpty()) Label(note, 37, color = Soft)
    }
}

internal fun plural(count: Int, one: String, other: String) =
    if (count % 10 == 1 && count % 100 != 11) one else other

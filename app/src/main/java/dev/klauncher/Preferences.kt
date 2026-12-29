package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class Tint(val title: String, val color: Color) {
    CORAL("Коралл", Color(0xFFFF6252)), AMBER("Янтарь", Color(0xFFFFB546)),
    LIME("Лайм", Color(0xFFBAE866)), MINT("Мята", Color(0xFF5DE6BE)),
    SKY("Лёд", Color(0xFF68C8FF)), LILAC("Сирень", Color(0xFFBAA0FF)),
    ROSE("Роза", Color(0xFFFF89B9)), MONO("Моно", White),
}

internal enum class Section(val title: String) {
    ROOT("Настройки"), ACCENT("Цвет акцента"), CALENDARS("Календари"), CALDAV("CalDAV"),
    COMMANDS("Команды поиска"), SOURCES("Источники поиска"),
    UPDATES("Обновления"),
    WEATHER("Погода"), CITY("Выбор города"),
}

internal class Choice(
    val label: String, val detail: String = "", val note: String = "",
    val checked: Boolean? = null, val swatch: Color? = null, val activate: () -> Unit,
)

/** Keyboard and touch consume the same list, including asynchronous results. */
internal class Preferences(private val activity: MainActivity, private val ui: Launcher) {
    private val store = activity.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
    private val weather get() = ui.weather
    private var sourceQuery: Job? = null
    private var fromRoot = false
    private var rootIndex = 0
    var section by mutableStateOf(Section.ROOT); private set
    var cursor by mutableIntStateOf(0); private set
    var tint by mutableStateOf(Tint.entries.find { it.name == store.getString("tint", null) } ?: Tint.CORAL)
        private set
    var selected by mutableStateOf(store.getStringSet("calendars", null)?.mapNotNull(String::toLongOrNull)?.toSet())
        private set
    var sources by mutableStateOf<List<CalendarSource>?>(null); private set
    val editing get() = section == Section.CITY && weather.matches.isEmpty()

    fun open(target: Section) {
        fromRoot = target == Section.ROOT
        rootIndex = 0
        cursor = 0
        navigate(target)
    }

    private fun navigate(target: Section) {
        if (section == Section.ROOT) rootIndex = cursor
        section = if (target == Section.WEATHER && weather.city == null) Section.CITY else target
        cursor = when (section) {
            Section.ROOT -> rootIndex
            Section.ACCENT -> tint.ordinal
            else -> 0
        }
        if (section == Section.CALENDARS) refreshSources()
        if (section == Section.UPDATES) ui.updates.tick()
    }

    fun close() {
        sourceQuery?.cancel()
        ui.commands.close()
        ui.updates.leave()
        sources = null
        weather.edit("")
    }

    fun back() {
        when {
            ui.commands.draft != null -> ui.commands.back()
            section == Section.CITY && weather.matches.isNotEmpty() -> {
                weather.edit(weather.query)
                cursor = 0
            }
            section == Section.CITY && weather.city != null -> {
                weather.edit("")
                navigate(Section.WEATHER)
            }
            section == Section.CALDAV -> navigate(Section.CALENDARS)
            section != Section.ROOT && fromRoot -> {
                close()
                navigate(Section.ROOT)
            }
            else -> ui.home()
        }
    }

    fun refreshSources() {
        if (ui.page != Page.PREFERENCES || section != Section.CALENDARS) return
        sourceQuery?.cancel()
        if (!activity.calendarGranted()) {
            sources = null
            cursor = 0
            return
        }
        sourceQuery = activity.lifecycleScope.launch {
            sources = activity.calendarSources()
            cursor = cursor.coerceAtMost(options().lastIndex.coerceAtLeast(0))
        }
    }

    private fun setCalendars(ids: Set<Long>?) {
        selected = ids
        store.edit { putStringSet("calendars", ids?.map { it.toString() }?.toSet()) }
        ui.refreshDay(ui.now)
    }

    private fun toggle(id: Long) {
        val current = selected ?: sources.orEmpty().map { it.id }.toSet()
        setCalendars(if (id in current) current - id else current + id)
    }

    fun chooseTint(value: Tint) {
        tint = value
        cursor = value.ordinal
        store.edit { putString("tint", value.name) }
    }

    fun saveCommand() {
        ui.commands.save()?.let { cursor = it }
    }

    fun deleteCommand() {
        ui.commands.delete()
        cursor = cursor.coerceAtMost(ui.commands.rules.size)
    }

    fun move(delta: Int) {
        if (ui.commands.draft != null) { ui.commands.move(delta); return }
        if (section == Section.ACCENT) {
            chooseTint(Tint.entries[(tint.ordinal + delta).mod(Tint.entries.size)])
        } else {
            cursor = (cursor + delta).mod(options().size.coerceAtLeast(1))
        }
    }

    fun enter() {
        when {
            ui.commands.picking -> ui.commands.pick()
            ui.commands.draft != null -> saveCommand()
            editing -> weather.search()
            section == Section.ACCENT -> back()
            else -> options().getOrNull(cursor)?.activate?.invoke()
        }
    }

    fun activate(index: Int, choice: Choice) {
        cursor = index
        choice.activate()
    }

    fun focusUpdateStatus() {
        if (section == Section.UPDATES) cursor = 0
    }

    fun options(): List<Choice> = buildList {
        when (section) {
            Section.ROOT -> {
                add(Choice(Section.ACCENT.title, note = tint.title, swatch = tint.color) { navigate(Section.ACCENT) })
                if (BuildConfig.WEATHER_ENABLED) {
                    add(Choice("Погода", note = weather.city?.name ?: "Выбрать город") { navigate(Section.WEATHER) })
                }
                add(Choice("Календари", note = when {
                    !ui.agenda.allowed -> "Нет доступа"
                    selected == null -> "Все видимые"
                    else -> "Выбрано: ${selected?.size}"
                }) { navigate(Section.CALENDARS) })
                add(Choice(Section.COMMANDS.title, note = "${ui.commands.rules.size}") { navigate(Section.COMMANDS) })
                add(Choice(Section.SOURCES.title, note = "sources") { navigate(Section.SOURCES) })
                add(Choice(Command.PROFILES.title, note = ui.profiles.active.title, activate = ui::showProfiles))
                add(Choice(Command.MACROS.title, note = "${ui.macros.items.size}") { ui.showMacros() })
                add(Choice(Command.TASKS.title, note = "todo") { ui.showTasks() })
                add(Choice("Назначения клавиш", note = "Alt", activate = ui::showKeys))
                add(Choice(Command.LAYOUT.title, note = "Порядок и видимость", activate = ui::showLayout))
                add(Choice(Command.LIBRARY.title, note = "Папки и имена") { ui.showLibrary() })
                val version = ui.updates.release?.let { "↑ ${it.version}" } ?: BuildConfig.VERSION_NAME
                add(Choice(Section.UPDATES.title, note = version) { navigate(Section.UPDATES) })
                add(Choice(Command.BACKUP.title, note = "JSON", activate = ui::showBackup))
                add(Choice("Разрешения", note = "Android", activate = ui::launcherDetails))
            }
            Section.UPDATES -> addAll(updateOptions(ui))
            Section.SOURCES -> addAll(ui.sources.options())
            Section.COMMANDS -> {
                add(Choice("Добавить команду", note = "+") { ui.commands.edit() })
                ui.commands.rules.forEach { rule ->
                    add(Choice(rule.title, ui.commands.description(rule), note = rule.usage) { ui.commands.edit(rule) })
                }
            }
            Section.ACCENT -> Unit
            Section.CALENDARS -> {
                if (ui.agenda.allowed) {
                    add(Choice("Все видимые", "Включая новые календари", checked = selected == null) { setCalendars(null) })
                } else {
                    add(Choice("Дать доступ к календарю", "Для просмотра событий", activate = activity::askCalendar))
                }
                add(Choice("Подключить CalDAV", note = "DAVx⁵") { navigate(Section.CALDAV) })
                if (ui.agenda.allowed) sources.orEmpty().forEach { source ->
                    val kind = when (source.type) {
                        "at.bitfire.davdroid" -> "DAVx⁵"
                        "com.google" -> "Google"
                        else -> ""
                    }
                    val detail = listOf(kind, source.account).filter { it.isNotBlank() }.joinToString(" · ")
                    add(Choice(source.name, detail, checked = selected?.contains(source.id) ?: true) { toggle(source.id) })
                }
            }
            Section.CALDAV -> {
                add(Choice("Открыть DAVx⁵", "Приложение или сайт проекта", activate = ui::openDav))
                add(Choice("Синхронизация Android", activate = ui::syncSettings))
            }
            Section.WEATHER -> {
                add(Choice(if (weather.refreshing) "Обновляю…" else "Обновить") { weather.refresh(force = true) })
                add(Choice("Сменить город") { navigate(Section.CITY) })
                add(Choice("Отключить погоду", "Удалить город и данные с телефона") {
                    weather.select(null)
                    back()
                })
            }
            Section.CITY -> if (!editing) {
                weather.matches.forEach { place ->
                    val detail = listOf(place.region, place.country).filter { it.isNotBlank() && it != place.name }
                        .distinct().joinToString(" · ")
                    add(Choice(place.name, detail) {
                        weather.select(place)
                        navigate(Section.WEATHER)
                    })
                }
                add(Choice("Изменить запрос", activate = ::back))
            }
        }
    }
}

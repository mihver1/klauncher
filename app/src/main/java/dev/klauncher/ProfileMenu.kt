package dev.klauncher

import androidx.compose.runtime.*
import java.time.DayOfWeek
import java.util.Locale

internal enum class ProfilePane { LIST, OPTIONS, HUB, TIME, WIFI, AUDIO }

internal class ProfileMenu(private val ui: Launcher, private val profiles: Profiles) {
    private val store get() = profiles.store
    var pane by mutableStateOf(ProfilePane.LIST); private set
    var owner by mutableStateOf(LauncherProfile.HOME); private set
    var cursor by mutableIntStateOf(0); private set
    private var optionIndex = 0
    val rule get() = store.rules.getValue(owner)
    var days by mutableStateOf(emptySet<DayOfWeek>()); private set
    private var start by mutableIntStateOf(0)
    private var end by mutableIntStateOf(0)
    var draft by mutableStateOf<String?>(null); private set
    var error by mutableStateOf(""); private set
    val editing get() = draft != null
    private val weekdays = DayOfWeek.values().take(5).toSet()
    private val weekends = DayOfWeek.values().drop(5).toSet()
    private val everyDay = weekdays + weekends
    private val hours get() = "%02d:%02d-%02d:%02d".format(Locale.ROOT, start / 60, start % 60, end / 60, end % 60)

    fun open() {
        owner = store.active
        show(ProfilePane.LIST, owner.ordinal)
    }

    fun close() {
        draft = null
        pane = ProfilePane.LIST
        cursor = 0
        error = ""
    }

    fun resetPicker() {
        // A device may vanish while its row is selected. Do not let Enter choose another device.
        if (pane == ProfilePane.WIFI || pane == ProfilePane.AUDIO) cursor = 0
    }

    private fun show(next: ProfilePane, index: Int = 0) {
        if (pane == ProfilePane.OPTIONS) optionIndex = cursor
        pane = next
        cursor = index
        draft = null
        error = ""
        profiles.tick()
    }

    fun back() {
        when {
            editing -> { draft = null; error = "" }
            pane == ProfilePane.LIST -> ui.home()
            pane == ProfilePane.OPTIONS -> show(ProfilePane.LIST, owner.ordinal)
            else -> show(ProfilePane.OPTIONS, optionIndex)
        }
    }

    fun configure(profile: LauncherProfile) {
        if (ui.page != Page.PROFILES || pane != ProfilePane.LIST) return
        owner = profile
        show(ProfilePane.OPTIONS)
    }

    private fun schedule() {
        val value = rule.schedule ?: when (owner) {
            LauncherProfile.WORK -> ProfileSchedule(weekdays, 540, 1080)
            LauncherProfile.WEEKEND -> ProfileSchedule(weekends, 0, 0)
            else -> ProfileSchedule(everyDay, 0, 0)
        }
        days = value.days
        start = value.start
        end = value.end
        show(ProfilePane.TIME)
    }

    fun number(digit: Int): Boolean {
        if (digit !in 1..7 || editing) return false
        when (pane) {
            ProfilePane.LIST -> profiles.manual(LauncherProfile.entries.getOrNull(digit - 1) ?: return false)
            ProfilePane.TIME -> {
                val day = DayOfWeek.of(digit)
                days = if (day in days) days - day else days + day
                error = ""
            }
            else -> return false
        }
        return true
    }

    fun change(value: String) {
        if (!editing) return
        draft = value.take(32)
        error = ""
    }

    private fun acceptHours() {
        val text = draft?.trim() ?: return
        val match = Regex("([0-9]{1,2}):?([0-9]{2}) *[-–— ] *([0-9]{1,2}):?([0-9]{2})").matchEntire(text)
        val n = match?.groupValues?.drop(1)?.map(String::toInt)
        if (n == null || n[0] > 23 || n[2] > 23 || n[1] > 59 || n[3] > 59) {
            error = "Нужно два времени, например 09:00-18:00"
            return
        }
        start = n[0] * 60 + n[1]
        end = n[2] * 60 + n[3]
        draft = null
        error = ""
        cursor = 2
    }

    private fun save(next: ProfileRule) {
        store.save(owner, next)
        back()
        ui.message(if (store.configured && !store.automatic) "Сохранено · A в списке профилей включит автовыбор" else "Сохранено")
    }

    private fun saveTime() {
        if (days.isEmpty()) { error = "Выбери хотя бы один день"; return }
        save(rule.copy(schedule = ProfileSchedule(days, start, end)))
    }

    private fun auto() {
        if (store.automatic) profiles.manual(store.active) else profiles.enable()
    }

    fun move(delta: Int): Boolean {
        if (editing) return false
        cursor = (cursor + delta).mod(options().size)
        return true
    }

    fun key(letter: Char): Boolean {
        when {
            editing -> return false
            letter == 'J' -> return move(1)
            letter == 'K' -> return move(-1)
            letter == ' ' -> enter()
            pane == ProfilePane.LIST && letter == 'A' -> auto()
            pane == ProfilePane.LIST && letter == 'R' -> configure(LauncherProfile.entries.getOrNull(cursor) ?: store.active)
            pane == ProfilePane.TIME && letter == 'S' -> saveTime()
            else -> return false
        }
        return true
    }

    fun enter() {
        if (ui.page != Page.PROFILES) return
        if (editing) acceptHours() else options().getOrNull(cursor)?.activate?.invoke()
    }

    fun choose(section: ProfilePane, index: Int, item: Choice) {
        if (ui.page != Page.PROFILES || pane != section || editing) return
        cursor = index
        item.activate()
    }

    private fun summary(profile: LauncherProfile): String {
        val item = store.rules.getValue(profile)
        return buildList {
            if (item.audio != null) add("Bluetooth")
            if (item.wifi != null) add("Wi-Fi")
            item.schedule?.let { add(it.label()) }
            if (isEmpty()) add("Hub · ${store.filters.getValue(profile).label}")
        }.joinToString("  ·  ")
    }

    fun options(): List<Choice> = buildList {
        when (pane) {
            ProfilePane.LIST -> {
                for (profile in LauncherProfile.entries) add(Choice(profile.title, summary(profile),
                    checked = profile == store.active) { profiles.manual(profile) })
                add(Choice("Автовыбор", if (store.configured) "Ручной выбор отключает автоматику" else "Сначала настрой правило через R",
                    if (store.automatic) "Вкл" else "Выкл", activate = ::auto))
            }
            ProfilePane.OPTIONS -> {
                add(Choice("Расписание", rule.schedule?.label() ?: "Выбрать дни и часы", activate = ::schedule))
                if (BuildConfig.WEATHER_ENABLED) add(Choice("Wi-Fi", if (rule.wifi == null) "По текущей сети" else "Сеть задана") {
                    show(ProfilePane.WIFI)
                })
                add(Choice("Bluetooth", if (rule.audio == null) "По подключённому аудиоустройству" else "Устройство задано") {
                    show(ProfilePane.AUDIO)
                })
                add(Choice("Фильтр Hub", "При открытии и на главном экране", store.filters.getValue(owner).label) {
                    show(ProfilePane.HUB, store.filters.getValue(owner).ordinal)
                })
                val detail = if (owner != store.active || store.automatic) "Включить профиль вручную и настроить" else "Для этого профиля"
                add(Choice("Назначения клавиш", detail) { profiles.manual(owner); ui.showKeys() })
                add(Choice("Блоки экрана", detail) { profiles.manual(owner); ui.showLayout() })
            }
            ProfilePane.HUB -> for (item in ProfileInbox.entries) add(Choice(item.label,
                checked = item == store.filters.getValue(owner)) { store.filter(owner, item); back() })
            ProfilePane.TIME -> {
                val span = when {
                    start == end -> "Весь выбранный день"
                    start > end -> "Через полночь · до следующего дня"
                    else -> "Время телефона"
                }
                add(Choice(hours, span, "Изменить") { draft = hours; error = "" })
                add(Choice("Набор дней", "По кругу: будни, выходные, вся неделя") {
                    days = when (days) { weekdays -> weekends; weekends -> everyDay; else -> weekdays }
                    error = ""
                })
                add(Choice("Сохранить расписание", note = "S", activate = ::saveTime))
                if (rule.schedule != null) add(Choice("Убрать расписание") { save(rule.copy(schedule = null)) })
            }
            ProfilePane.AUDIO, ProfilePane.WIFI -> addConnections()
        }
    }

    private fun MutableList<Choice>.addConnections() {
        val wireless = pane == ProfilePane.WIFI
        val allowed = if (wireless) profiles.wifiAllowed else profiles.audioAllowed
        val saved = if (wireless) rule.wifi else rule.audio
        val devices = if (wireless) profiles.wifi?.let { mapOf(it to it) }.orEmpty() else profiles.devices
        add(Choice(if (allowed) "Обновить" else "Дать доступ", when {
            !allowed && wireless -> "Точная геопозиция нужна Android для имени сети"
            !allowed -> "Нужен доступ к устройствам поблизости"
            devices.isNotEmpty() -> "Выбери подключение ниже"
            wireless -> "Проверь Wi-Fi и геолокацию Android"
            else -> "Подключи гарнитуру или аудиосистему"
        }, activate = profiles::requestAccess))
        if (!allowed) add(Choice("Разрешения в Android", activate = ui::launcherDetails))
        if (saved != null) add(Choice(if (wireless) "Забыть сеть" else "Забыть устройство") {
            save(if (wireless) rule.copy(wifi = null) else rule.copy(audio = null))
        })
        for ((id, name) in devices) {
            val token = store.token(if (wireless) "wifi" else "audio", id)
            val label = name.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.take(80)
            add(Choice(label.ifBlank { "Без имени" }, if (saved == token) "Выбрано" else "Использовать для «${owner.title}»",
                checked = saved == token) {
                profiles.tick()
                if (if (wireless) id == profiles.wifi else id in profiles.devices) {
                    save(if (wireless) rule.copy(wifi = token) else rule.copy(audio = token))
                } else ui.message("Подключение изменилось")
            })
        }
    }
}

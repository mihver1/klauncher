package dev.klauncher

import androidx.compose.runtime.*

internal data class PowerChoice(val title: String, val hint: String, val target: HoldAction)

internal class PowerPanel(private val ui: Launcher, private val index: () -> SearchIndex) {
    var section by mutableStateOf<HoldKind?>(null); private set
    var cursor by mutableIntStateOf(0); private set
    var draft by mutableStateOf(""); private set
    var problem by mutableStateOf(""); private set
    val editing get() = section == HoldKind.TIMER || section == HoldKind.SITE
    val choices by derivedStateOf {
        when (section) {
            HoldKind.SHORTCUT -> index().standard("", SearchTab.ACTIONS).filterIsInstance<Entry.Shortcut>().map {
                PowerChoice(it.title, it.parent.label, HoldAction(HoldKind.SHORTCUT, it.index.id))
            }
            HoldKind.COMMAND -> ui.commands.rules.map {
                PowerChoice(it.title, it.usage, HoldAction(HoldKind.COMMAND, it.prefix))
            }
            HoldKind.SETTINGS -> HoldAction.settings.map {
                PowerChoice(it.title, "Android", HoldAction(HoldKind.SETTINGS, it.name))
            }
            HoldKind.MACRO -> ui.macros.items.map {
                PowerChoice(it.name, ui.macros.summary(it), HoldAction(HoldKind.MACRO, it.id))
            } + PowerChoice("Создать макрос", "Собрать и назначить", HoldAction(HoldKind.MACRO))
            HoldKind.PROFILE -> profileTargets.map { (id, title) ->
                val hint = when (id) {
                    "NEXT" -> "По кругу"
                    "PICK" -> "Меню"
                    "AUTO" -> "По правилам"
                    else -> "Напрямую"
                }
                PowerChoice(title, hint, HoldAction(HoldKind.PROFILE, id))
            }
            else -> emptyList()
        }
    }

    fun label(action: HoldAction?): String? {
        if (action == null) return null
        val value = action.value
        return when (action.kind) {
            HoldKind.APP -> (index().target(value) as? Entry.App)?.title
            HoldKind.SHORTCUT -> (index().target(value) as? Entry.Shortcut)?.let { "${it.parent.label} · ${it.title}" }
            HoldKind.COMMAND -> ui.commands.rules.find { it.prefix == value }?.let { "$value · ${it.title}" }
            HoldKind.SITE -> value.removePrefix("https://")
            HoldKind.TIMER -> "Таймер · $value"
            HoldKind.SETTINGS -> HoldAction.settings.find { it.name == value }?.title
            HoldKind.PROFILE -> profileTargets[value]?.let { "Профили · $it" }
            HoldKind.MACRO -> ui.macros.items.find { it.id == value }?.let { "Макрос · ${it.name}" }
            else -> action.kind.title
        } ?: "Недоступно"
    }

    fun close() {
        section = null
        cursor = 0
        draft = ""
        problem = ""
    }

    fun back(): Boolean {
        val kind = section ?: return false
        close()
        cursor = kind.ordinal
        return true
    }

    fun move(delta: Int): Boolean {
        if (editing) return false
        val count = if (section == null) HoldKind.entries.size else choices.size
        cursor = (cursor + delta).mod(count.coerceAtLeast(1))
        return true
    }

    fun key(letter: Char): Boolean {
        if (editing) return false
        when (letter) {
            'J' -> return move(1)
            'K' -> return move(-1)
            ' ' -> enter()
            else -> if (section == null) choose(HoldKind.entries.find { it.letter == letter } ?: return false)
                else return false
        }
        return true
    }

    fun choose(kind: HoldKind) {
        if (ui.page != Page.POWER || section != null) return
        when (kind) {
            HoldKind.APP -> ui.chooseKey(ui.slot.letter)
            HoldKind.DIAL, HoldKind.SMS -> ui.pickContact(kind)
            HoldKind.NOTE, HoldKind.EVENT -> ui.bind(HoldAction(kind))
            else -> {
                cursor = 0
                section = kind
                if (editing) draft = ui.holds[ui.slot]?.takeIf { it.kind == kind }?.value.orEmpty()
            }
        }
    }

    fun change(text: String) {
        if (!editing || ui.page != Page.POWER) return
        draft = text.take(2049)
        problem = if (draft.length > 2048) "Слишком длинное значение" else ""
    }

    fun pick(choice: PowerChoice) {
        if (ui.page != Page.POWER || choice !in choices) return
        when {
            choice.target.kind != HoldKind.MACRO -> ui.bind(choice.target)
            choice.target.value.isEmpty() -> ui.showMacros(ui.slot)
            else -> ui.macros.bindFromPicker(choice.target.value, ui.slot)
        }
    }

    fun enter() {
        if (ui.page != Page.POWER) return
        val input = draft.trim()
        when (section) {
            null -> choose(HoldKind.entries[cursor])
            HoldKind.TIMER -> {
                if (draft.length > 512 || parseTimeCommand(input, true, ui.dayClock()) == null) {
                    problem = "Укажи длительность, например 25м или 1h30m Фокус"
                } else ui.bind(HoldAction(HoldKind.TIMER, input))
            }
            HoldKind.SITE -> {
                val url = smartTarget(input)?.takeIf { it.kind == TargetKind.WEB }?.value
                if (draft.length > 2048 || url == null || url.length > 2048 || !url.startsWith("https://")) {
                    problem = "Введи домен или полный адрес https:// без логина и пароля"
                } else ui.bind(HoldAction(HoldKind.SITE, url))
            }
            else -> choices.getOrNull(cursor)?.let(::pick)
        }
    }

    fun run(action: HoldAction) {
        val value = action.value
        fun unavailable() = ui.message("Действие недоступно. Измени назначение через Alt")
        when (action.kind) {
            HoldKind.APP -> (index().target(value) as? Entry.App)?.let(ui::select) ?: unavailable()
            HoldKind.SHORTCUT -> (index().target(value) as? Entry.Shortcut)?.let(ui::select) ?: unavailable()
            HoldKind.DIAL, HoldKind.SMS -> ui.contacts.fromHold(action)
            HoldKind.PROFILE -> ui.profiles.run(value)
            HoldKind.MACRO -> ui.macros.run(value)
            HoldKind.COMMAND -> {
                val rule = ui.commands.rules.find { it.prefix == value } ?: return unavailable()
                ui.runCommand(Invocation(rule))
            }
            HoldKind.NOTE -> { ui.openTool(ToolKind.NOTE); ui.shelf.key('N') }
            HoldKind.EVENT -> ui.newEvent()
            HoldKind.TIMER -> {
                val time = parseTimeCommand(value, true, ui.dayClock()) ?: return unavailable()
                ui.openTool(ToolKind.TIMER)
                ui.alarms.prepare("${ToolKind.TIMER.prefix} $value", time)
            }
            HoldKind.SETTINGS -> {
                val command = HoldAction.settings.find { it.name == value } ?: return unavailable()
                ui.select(Entry.Action(command))
            }
            HoldKind.SITE -> {
                val site = smartTarget(value) ?: return unavailable()
                if (!value.startsWith("https://") || site.kind != TargetKind.WEB || site.value != value) return unavailable()
                ui.select(Entry.Direct(site))
            }
        }
    }
}

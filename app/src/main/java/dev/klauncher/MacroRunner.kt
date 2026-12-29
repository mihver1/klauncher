package dev.klauncher

import android.content.Intent
import androidx.core.net.toUri
import dev.klauncher.catalog.LaunchApp
import dev.klauncher.tasks.LocalTask
import dev.klauncher.tasks.taskTitleError
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private typealias PreparedStep = () -> String?

/** One synchronous invocation. Nothing survives navigation, permission dialogs or activity recreation. */
internal class MacroRunner(private val activity: MainActivity, private val ui: Launcher) {
    private val alarms = ToolAlarms(activity)

    fun execute(macro: Macro, app: (String) -> LaunchApp?): String? {
        var completed = 0
        var checking = 0
        fun failure(message: String) = "Шаг ${checking + 1} · $message · Выполнено: $completed/${macro.steps.size}"
        try {
            macro.error()?.let { return it }
            val start = ui.dayClock()
            val plan = mutableListOf<PreparedStep>()
            var notes = 0
            var tasks = 0
            var signals = 0
            // Resolve everything before the first change. In particular, changing profile calls home()
            // and can replace the very assignment that started us. Never consult it again.
            for ((i, step) in macro.steps.withIndex()) {
                checking = i
                val value = step.value
                when (step.kind) {
                    MacroKind.PROFILE -> {
                        val owner = LauncherProfile.valueOf(value)
                        plan.add { ui.profiles.manual(owner, announce = false); null }
                    }
                    MacroKind.MASK -> {
                        plan.add { if (!ui.hubTools.privateMode) ui.hubTools.togglePrivacy(); null }
                    }
                    MacroKind.NOTE -> {
                        notes++
                        if (ui.shelf.matches(ToolKind.NOTE, "").size + notes > SHELF_CAPACITY) {
                            return failure("Нет места в заметках")
                        }
                        val text = expand(value, start)
                        if (text.length > SAVED_TEXT_LIMIT) return failure("Слишком длинная заметка")
                        plan.add { ui.shelf.saveNote(text) }
                    }
                    MacroKind.TASK -> {
                        val title = expand(value, start)
                        taskTitleError(title)?.let { return failure(it) }
                        val store = ui.tasks.store
                        tasks++
                        if (!store.hasRoom(tasks)) return failure("Нет места для новых задач")
                        plan.add { store.save(LocalTask(title = title)) }
                    }
                    MacroKind.TIMER, MacroKind.REMINDER -> {
                        val timer = step.kind == MacroKind.TIMER
                        val parsed = parseTimeCommand(value, timer, start) ?: return failure("Проверь местное время")
                        if (!alarms.canNotify()) return failure("Разреши уведомления в «Таймерах»")
                        if (!alarms.exact()) return failure("Разреши точные сигналы в «Таймерах»")
                        signals++
                        if (!alarms.hasRoom(signals)) return failure("Достигнут лимит сигналов")
                        val instant = parsed.at.toInstant().toEpochMilli()
                        if (instant <= System.currentTimeMillis()) return failure("Время уже прошло")
                        plan.add {
                            val saved = alarms.schedule(parsed.title, instant, timer,
                                relative = parsed.durationSeconds != null, requireExact = true)
                            if (saved == null) "Сигнал не установлен" else null
                        }
                    }
                    MacroKind.APP -> {
                        if (!ui.ready) return failure("Список приложений ещё загружается")
                        val target = app(value) ?: return failure("Приложение скрыто или недоступно")
                        if (!ui.canLaunch(target)) return failure("Приложение недоступно")
                        plan.add { if (ui.launch(target)) null else "Приложение не открылось" }
                    }
                    MacroKind.SITE -> {
                        val link = Intent(Intent.ACTION_VIEW, value.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
                        plan.add { if (ui.openExternal(link)) null else "Не удалось открыть сайт" }
                    }
                    MacroKind.OPEN -> {
                        val screen = macroScreens.single { it.name == value }
                        if ((screen == Command.CALENDAR || screen == Command.NEW_EVENT) && !activity.calendarGranted()) {
                            return failure("Разреши чтение календаря")
                        }
                        if (screen == Command.NEW_EVENT && !activity.calendarWriteGranted()) {
                            return failure("Разреши запись в календарь")
                        }
                        plan.add { ui.select(Entry.Action(screen)); null }
                    }
                }
            }
            ui.home()
            for ((i, perform) in plan.withIndex()) {
                checking = i
                perform()?.let { return failure(it) }
                completed++
            }
            return null
        } catch (_: RuntimeException) {
            // E.g. a profile or permission disappeared since preflight. Never retry earlier steps.
            return failure("Действие недоступно")
        }
    }

    private fun expand(text: String, at: ZonedDateTime) = text
        .replace("{date}", at.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")))
        .replace("{time}", at.format(DateTimeFormatter.ofPattern("HH:mm")))
}

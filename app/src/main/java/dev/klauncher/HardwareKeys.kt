package dev.klauncher

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.KeyEvent.*

internal class HardwareKeys(private val ui: Launcher, private val editorConnected: () -> Boolean) {
    private val handler = Handler(Looper.getMainLooper())
    // Use the modifier from key-down even if Shift is released before the hold threshold.
    private var shiftedHold = false
    private var holdProfile = ui.profiles.active
    private val gate = PressGate(ui::type, {
        // Never execute an assignment from a different profile if a rule fired during the hold.
        if (holdProfile == ui.profiles.active) ui.hold(it, shiftedHold)
    }) { if (it) ui.showHub() else ui.home() }
    private val timer = Runnable { gate.timeout() }
    private var enterPending = false
    private var talking = false
    private val enterTimer = Runnable {
        if (enterPending && ui.page == Page.HOME) {
            enterPending = false
            talking = true
            ui.showVoice(hold = true)
        }
    }
    private val handled = mutableSetOf<Int>()
    private var altTapped = false

    fun cancel() {
        handler.removeCallbacks(timer)
        handler.removeCallbacks(enterTimer)
        enterPending = false
        talking = false
        gate.cancel()
        altTapped = false
        handled.clear()
    }

    private fun physical(code: Int) = when (code) {
        KEYCODE_SPACE -> ' '
        in KEYCODE_A..KEYCODE_Z -> 'A' + (code - KEYCODE_A)
        else -> null
    }

    fun dispatch(event: KeyEvent): Boolean {
        val code = event.keyCode
        val key = physical(code)
        val alt = code == KEYCODE_ALT_LEFT || code == KEYCODE_ALT_RIGHT
        if (event.action == ACTION_UP) {
            if (!handled.remove(code)) return false
            if (code == KEYCODE_ENTER && (enterPending || talking)) {
                handler.removeCallbacks(enterTimer)
                if (talking) ui.voice.release(event.isCanceled)
                else if (!event.isCanceled && ui.page == Page.HOME) {
                    // A delayed UI thread must never turn a late key-up into a hot microphone.
                    if (event.eventTime - event.downTime >= PressGate.HOLD_MS) ui.showVoice() else ui.search()
                }
                enterPending = false
                talking = false
                return true
            }
            if (alt) {
                if (altTapped && !event.isCanceled) ui.actions()
                altTapped = false
            }
            if (key != null) gate.up(key, event.eventTime, event.isCanceled)
            return true
        }
        if (event.action != ACTION_DOWN) return false
        if (!alt) altTapped = false
        if (event.repeatCount != 0) {
            if (code !in handled) return false
            // A held Del must not also erase the assignment just uncovered by removing a switch.
            if (code == KEYCODE_DPAD_UP || code == KEYCODE_DPAD_DOWN || (code == KEYCODE_DEL && ui.page == Page.SEARCH)) {
                route(event, key)
            }
            return true
        }
        if (code == KEYCODE_BACK || code == KEYCODE_HOME) {
            cancel()
            return false
        }
        if (code == KEYCODE_SYM || code == KEYCODE_LANGUAGE_SWITCH || code == KEYCODE_SWITCH_CHARSET ||
            event.isSymPressed || event.isCtrlPressed || event.isMetaPressed || (isModifierKey(code) &&
                code != KEYCODE_ALT_LEFT && code != KEYCODE_ALT_RIGHT)) return false
        if (alt && event.isShiftPressed) return false
        handler.removeCallbacks(timer)
        gate.interrupt()
        if (enterPending) {
            handler.removeCallbacks(enterTimer)
            enterPending = false
            if (ui.page == Page.HOME) ui.search()
        }
        if (!route(event, key)) return false
        handled.add(code)
        return true
    }

    private fun route(event: KeyEvent, key: Char?): Boolean {
        val code = event.keyCode
        if (code == KEYCODE_ESCAPE) { ui.back(); return true }
        if (ui.page == Page.HUB) ui.hubTools.dispatch(event)?.let { return it }
        val enter = code == KEYCODE_ENTER || code == KEYCODE_NUMPAD_ENTER || code == KEYCODE_DPAD_CENTER
        if (ui.page == Page.PROFILES) {
            val menu = ui.profiles.menu
            if (enter) { menu.enter(); return true }
            if (menu.editing) return false
            if (code in KEYCODE_1..KEYCODE_7) return menu.number(code - KEYCODE_0)
        }
        if (ui.page == Page.HOME && code == KEYCODE_ENTER && !event.isShiftPressed && !event.isAltPressed &&
            event.flags and FLAG_SOFT_KEYBOARD == 0) {
            enterPending = true
            handler.postAtTime(enterTimer, event.eventTime + PressGate.HOLD_MS)
            return true
        }
        if (ui.page == Page.TASKS && ui.tasks.editing) {
            // Multiline notes keep plain Enter. Never intercept letters or cursor keys in an editor.
            if (!enter || (ui.tasks.multiline && !event.isShiftPressed)) return false
            ui.enter()
            return true
        }
        if ((ui.page == Page.LIBRARY && ui.library.editing) || (ui.page == Page.POWER && ui.power.editing) ||
            (ui.page == Page.MACROS && ui.macros.editing)) {
            if (!enter) return false
            ui.enter()
            return true
        }
        // Keep arrow-free browsing in the bindings list. Tab then J/K still selects those Shift slots.
        if (ui.page == Page.BINDINGS && event.isShiftPressed && (key == 'J' || key == 'K')) {
            return ui.move(if (key == 'J') 1 else -1)
        }
        if ((ui.page == Page.BINDINGS || ui.page == Page.PICK_KEY) && key != null && key in 'A'..'Z') {
            ui.chooseKey(key, ui.shifted || event.isShiftPressed)
            return true
        }
        val commands = ui.commands
        if (ui.page == Page.PREFERENCES && commands.draft != null) {
            if (commands.deleting) return false
            if (commands.picking) {
                return when {
                    enter -> { commands.pick(); true }
                    code == KEYCODE_DPAD_UP || (event.isShiftPressed && key == 'K') -> commands.move(-1)
                    code == KEYCODE_DPAD_DOWN || (event.isShiftPressed && key == 'J') -> commands.move(1)
                    else -> false
                }
            }
            if (code == KEYCODE_ALT_LEFT || code == KEYCODE_ALT_RIGHT) { altTapped = true; return true }
            if (!enter || !event.isShiftPressed) return false
            ui.prefs.saveCommand()
            return true
        }
        if (ui.page == Page.CALENDAR && ui.planner.draft != null) {
            // Do not turn letters, Alt, Tab, backspace or plain Enter into launcher commands.
            if (!enter || !event.isShiftPressed) return false
            ui.planner.save()
            return true
        }
        if (ui.page == Page.SHELF && ui.shelf.editing) {
            if (!enter || (ui.shelf.query == null && !event.isShiftPressed)) return false
            ui.shelf.enter()
            return true
        }
        if (ui.page == Page.PREFERENCES && ui.prefs.editing) {
            if (!enter) return false // Editing names, including spaces and shifted letters, belongs to the IME.
            ui.enter()
            return true
        }
        // On a thumb keyboard there may be no physical arrow keys. Do not
        // take shifted letters away from the IME while composing a reply.
        if (event.isShiftPressed && ui.replyTarget == null) {
            if (ui.page == Page.HOME && key == ' ') { ui.showPreferences(); return true }
            if (code == KEYCODE_ENTER) { ui.actions(); return true }
            if (ui.page != Page.HOME) {
                if (key == 'F' && (ui.page == Page.SEARCH || ui.page == Page.HUB)) {
                    ui.tab(1)
                    return true
                }
                if (key == 'J') return ui.move(1)
                if (key == 'K') return ui.move(-1)
            }
        }
        if (enter) {
            ui.enter()
            return true
        }
        // Let the editable field and the user’s IME handle the complete reply layout.
        if (ui.replyTarget != null) return false
        // Until Compose connects, keep the exact key characters (including fast rolls)
        // so the IME can take over that prefix. Once connected, never append raw letters
        // a second time or steal cursor, selection, paste and delete from the field.
        if (ui.page == Page.SEARCH && ui.editingQuery && editorConnected() &&
            code != KEYCODE_TAB && code != KEYCODE_DPAD_UP && code != KEYCODE_DPAD_DOWN &&
            code != KEYCODE_ALT_LEFT && code != KEYCODE_ALT_RIGHT && code != KEYCODE_MENU) return false
        val ch = event.unicodeChar.takeIf { it in 32..65535 }?.toChar() ?: key?.lowercaseChar()
        if (ui.page == Page.HOME && key != null && !event.isAltPressed) {
            shiftedHold = event.isShiftPressed
            holdProfile = ui.profiles.active
            gate.down(key, ch ?: key, event.eventTime)
            if (key != ' ') handler.postAtTime(timer, event.eventTime + PressGate.HOLD_MS)
            return true
        }
        when (code) {
            KEYCODE_DPAD_UP -> return ui.move(-1)
            KEYCODE_DPAD_DOWN -> return ui.move(1)
            KEYCODE_DPAD_LEFT -> ui.tab(-1)
            KEYCODE_DPAD_RIGHT -> ui.tab(1)
            KEYCODE_TAB -> ui.tab(if (event.isShiftPressed) -1 else 1)
            KEYCODE_MENU -> ui.actions()
            KEYCODE_ALT_LEFT, KEYCODE_ALT_RIGHT -> altTapped = true
            KEYCODE_DEL -> ui.delete()
            else -> when (ui.page) {
                Page.HOME, Page.SEARCH -> if (ch != null) ui.type(ch) else return false
                Page.CALENDAR -> when (key) {
                    'J' -> ui.move(1)
                    'K' -> ui.move(-1)
                    'H' -> ui.tab(-1)
                    'L' -> ui.tab(1)
                    'T' -> ui.planner.today()
                    'D' -> ui.planner.showDay()
                    'E' -> ui.planner.edit()
                    'N' -> ui.planner.create()
                    'R' -> ui.planner.refresh()
                    else -> return false
                }
                Page.PREFERENCES -> when (key) {
                    'N' -> if (ui.prefs.section == Section.COMMANDS) ui.commands.edit() else return false
                    'J' -> ui.move(1)
                    'K' -> ui.move(-1)
                    ' ' -> ui.enter()
                    else -> return false
                }
                Page.HUB -> when (key) {
                    ' ' -> ui.home()
                    'I' -> if (!ui.hubAllowed) ui.launcherDetails() else return false
                    'J' -> ui.move(1)
                    'K' -> ui.move(-1)
                    'F' -> ui.tab(1)
                    'R' -> ui.startReply()
                    'D' -> ui.dismiss()
                    'S' -> ui.dismiss(snooze = true)
                    else -> return false
                }
                Page.ACTIONS -> ui.runAction(AppAction.entries.find { it.letter == key } ?: return false)
                Page.PERSON -> ui.contacts.run(PersonAction.entries.find { it.letter == key } ?: return false)
                Page.SHELF, Page.ALARMS, Page.BACKUP -> when (key) {
                    null -> return false
                    'J' -> return ui.move(1)
                    'K' -> return ui.move(-1)
                    else -> return when (ui.page) {
                        Page.SHELF -> ui.shelf.key(key)
                        Page.ALARMS -> ui.alarms.key(key)
                        else -> ui.backup.key(key)
                    }
                }
                Page.LAYOUT -> return key != null && ui.layout.key(key)
                Page.VOICE -> when (key) {
                    'J' -> return ui.move(1)
                    'K' -> return ui.move(-1)
                    ' ' -> ui.enter()
                    else -> return false
                }
                Page.LIBRARY -> return key != null && ui.library.key(key)
                Page.POWER -> return key != null && ui.power.key(key)
                Page.PROFILES -> return key != null && ui.profiles.menu.key(key)
                Page.MACROS -> return key != null && ui.macros.key(key, event.isShiftPressed)
                Page.TASKS -> return key != null && ui.tasks.key(key)
                Page.BINDINGS, Page.PICK_KEY -> return false
            }
        }
        return true
    }
}

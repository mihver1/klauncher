package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*

internal data class CommandTarget(val id: String, val title: String, val type: String)

internal class SearchCommands(context: Context, private val holds: HoldStore, private val index: () -> SearchIndex) {
    private val store = CommandStore(context)
    var rules by mutableStateOf(store.load()); private set
    private var original by mutableStateOf<QuickRule?>(null)
    val existing get() = original != null
    var draft by mutableStateOf<QuickRule?>(null); private set
    var error by mutableStateOf(""); private set
    var deleting by mutableStateOf(false); private set
    var picking by mutableStateOf(false); private set
    var filter by mutableStateOf(""); private set
    var selected by mutableIntStateOf(0); private set

    private val special = listOf(
        CommandTarget(QuickRule.WEB, "Ссылка или поиск", "HTTPS"),
        CommandTarget(QuickRule.SHARE, "Поделиться текстом", "Android"),
        CommandTarget(QuickRule.DIAL, "Набрать номер", "Без звонка"),
    )

    val choices by derivedStateOf {
        special.filter { it.title.contains(filter.trim(), true) || it.id.contains(filter.trim(), true) } +
            index().standard(filter, SearchTab.ALL).map { entry ->
                val kind = when (entry) {
                    is Entry.App -> "Приложение"
                    is Entry.Shortcut -> entry.parent.label
                    else -> "Команда"
                }
                CommandTarget(entry.index.id, entry.title, kind)
            }
    }

    fun targetLabel(rule: QuickRule): String = special.find { it.id == rule.target }?.title
        ?: index().target(rule.target)?.title ?: "Недоступно"

    fun description(rule: QuickRule): String = when (rule.target) {
        QuickRule.WEB -> rule.host ?: "Ссылка HTTPS"
        QuickRule.SHARE -> "Выбор приложения"
        QuickRule.DIAL -> "Открыть номеронабиратель"
        else -> when (val entry = index().target(rule.target)) {
            is Entry.App -> "Приложение · ${entry.title}"
            is Entry.Shortcut -> "${entry.parent.label} · ${entry.title}"
            else -> entry?.title ?: "Действие недоступно"
        }
    }

    fun edit(rule: QuickRule? = null) {
        original = rule
        draft = rule ?: QuickRule()
        error = ""
    }

    fun close() {
        draft = null
        original = null
        error = ""
        deleting = false
        picking = false
        filter = ""
    }

    fun update(value: QuickRule) {
        draft = value
        error = ""
    }

    fun chooseTarget() {
        if (draft == null || deleting) return
        search("")
        picking = true
    }

    fun search(value: String) {
        filter = value
        selected = 0
    }

    fun move(delta: Int): Boolean {
        if (!picking) return false
        selected = (selected + delta).mod(choices.size.coerceAtLeast(1))
        return true
    }

    fun pick(target: CommandTarget? = choices.getOrNull(selected)) {
        val rule = draft ?: return
        if (target == null) return
        val autoTitle = rule.title.isBlank() || rule.title == targetLabel(rule)
        val title = if (target.id == QuickRule.WEB) "" else target.title.take(60)
        update(rule.copy(target = target.id, title = if (autoTitle) title else rule.title))
        picking = false
    }

    fun back() {
        when {
            deleting -> deleting = false
            picking -> picking = false
            else -> close()
        }
    }

    fun askDelete() { if (existing) deleting = true }

    fun delete() {
        if (!deleting) return
        replace(rules - (original ?: return))
    }

    /** Return the selected list row, including the add button, only on success. */
    fun save(): Int? {
        if (picking || deleting) return null
        val value = draft?.normalized() ?: return null
        val rule = if (value.title.isBlank()) value.copy(title = value.host.orEmpty()) else value
        val at = rules.indexOf(original)
        error = rule.error() ?: when {
            rules.any { it.prefix == rule.prefix && it != original } -> "Префикс «${rule.prefix}» уже занят"
            special.none { it.id == rule.target } && index().target(rule.target) == null -> "Выбери доступное действие"
            else -> ""
        }
        if (error.isNotEmpty()) return null
        val next = rules.toMutableList()
        if (at < 0) next.add(0, rule) else next[at] = rule
        replace(next, rule.prefix)
        return at.coerceAtLeast(0) + 1
    }

    private fun replace(next: List<QuickRule>, prefix: String? = null) {
        val before = original?.prefix
        if (before != null && before != prefix) holds.updateCommand(before, prefix, next) else store.save(next)
        rules = next
        close()
    }
}

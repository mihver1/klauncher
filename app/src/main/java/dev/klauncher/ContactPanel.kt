package dev.klauncher

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class PersonAction(val letter: Char, val title: String) {
    DIAL('D', "Набрать номер"), MESSAGE('M', "Написать SMS"), VIEW('O', "Открыть контакт"), COPY('C', "Копировать номер"),
}

/** Only the current, visible query can supply contact rows. No phone book or search history on disk. */
internal class ContactPanel(private val activity: MainActivity, private val ui: Launcher) {
    private var job: Job? = null
    var allowed by mutableStateOf(activity.contactsGranted()); private set
    var needsSettings by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var rows by mutableStateOf(emptyList<Entry.Person>()); private set
    var selected by mutableStateOf<PersonHit?>(null); private set
    var cursor by mutableIntStateOf(0); private set

    fun request() {
        if (needsSettings) ui.launcherDetails() else activity.askContacts()
    }

    fun permissionResult(granted: Boolean) {
        needsSettings = !granted && !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
        refresh()
    }

    fun refresh() {
        allowed = activity.contactsGranted()
        if (allowed) needsSettings = false
        if (ui.page == Page.PERSON && !allowed) ui.back()
        if (ui.page == Page.SEARCH || !allowed) search()
    }

    fun clear() {
        job?.cancel()
        job = null
        loading = false
        rows = emptyList()
        selected = null
    }

    fun search() {
        clear()
        if (!allowed || ui.page != Page.SEARCH || ui.queryTooLong) return
        if (ui.assigning != null && ui.contactAction == null) return
        when (ui.searchTab) {
            SearchTab.PEOPLE -> Unit
            SearchTab.ALL -> {
                if (!ui.sources.contacts || ui.universal.filesOnly) return
                if (ui.spoken) return // Only an explicit contact search may query the provider with speech.
                // Do not hand a prefix argument, calculation, email or URL to the contacts provider.
                if (ui.results.any { it is Entry.Quick || it is Entry.Answer || it is Entry.Tool ||
                        it is Entry.TaskCommand ||
                        (it is Entry.Direct && it.target.kind != TargetKind.PHONE) }) return
            }
            else -> return
        }
        val text = ui.query.trim()
        if (text.length !in 2..80 || text.none { it.isLetterOrDigit() }) return
        if (text.any { !it.isLetterOrDigit() && it !in " +-.()’'" }) return
        loading = true
        job = activity.lifecycleScope.launch {
            delay(150)
            val matches = activity.findContacts(text)
            if (activity.contactsGranted()) {
                val focus = ui.searchFocus
                rows = matches.distinctBy { it.id }.map(Entry::Person)
                ui.reselect(focus)
            } else {
                allowed = false
            }
            loading = false
        }
    }

    fun open(hit: PersonHit): Boolean {
        if (!activity.contactsGranted()) { refresh(); return false }
        if (rows.none { it.hit == hit }) return false
        selected = hit
        cursor = 0
        return true
    }

    fun close() { selected = null }

    fun move(delta: Int) { cursor = (cursor + delta).mod(PersonAction.entries.size) }

    fun run(action: PersonAction = PersonAction.entries[cursor]) {
        val person = selected ?: return
        if (!activity.contactsGranted()) { refresh(); return }
        if (action == PersonAction.COPY) return ui.copyText(person.number)
        if (action == PersonAction.VIEW) ui.openExternal(Intent(Intent.ACTION_VIEW, person.uri))
        else compose(person.number, action == PersonAction.MESSAGE)
    }

    fun fromHold(action: HoldAction) {
        if (!activity.contactsGranted()) return ui.message("Дай доступ к контактам через вкладку «Контакты»")
        clear()
        job = activity.lifecycleScope.launch {
            val phone = activity.boundPhone(action.value)
            if (ui.page != Page.HOME) return@launch
            if (phone == null || !activity.contactsGranted()) ui.message("Контакт недоступен. Проверь назначение через Alt")
            else compose(phone, action.kind == HoldKind.SMS)
        }
    }

    private fun compose(raw: String, sms: Boolean) {
        val number = raw.filterNot { it.isWhitespace() || it in "().-" }
        if (!Regex("[+]?[0-9]{1,32}").matches(number)) return ui.message("Проверь номер в карточке контакта")
        ui.openExternal(if (sms) Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
            else Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    }
}

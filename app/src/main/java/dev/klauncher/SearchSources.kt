package dev.klauncher

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import dev.klauncher.hub.HubRetention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Inclusion in All is separate from Android permissions and the Hub retention policy. */
internal class SearchSources(private val activity: MainActivity, private val ui: Launcher) {
    private val store = activity.getSharedPreferences("search_sources", Context.MODE_PRIVATE)
    val files = FileSearch(activity)
    private var excluded by mutableStateOf(store.getStringSet("excluded", setOf("history")).orEmpty().toSet())
    val notes get() = "notes" !in excluded
    val tasks get() = "tasks" !in excluded
    val reminders get() = "reminders" !in excluded
    val calendar get() = "calendar" !in excluded
    val contacts get() = "contacts" !in excluded
    val history get() = "history" !in excluded && ui.hub.connected && !ui.hubTools.privateMode &&
        ui.hubTools.retention != HubRetention.OFF

    private var selecting = false
    private var connecting by mutableStateOf(false)
    var folder by mutableStateOf(files.folder); private set
    var fileStatus by mutableStateOf("")

    private fun toggle(key: String) {
        excluded = if (key in excluded) excluded - key else excluded + key
        store.edit { putStringSet("excluded", excluded) }
    }

    fun options(): List<Choice> = buildList {
        add(Choice("Контакты", if (ui.contacts.allowed) "Имена и номера во вкладке «Все»"
            else "Доступ — во вкладке «Контакты»", checked = contacts) { toggle("contacts") })
        add(Choice("События", when {
            !ui.agenda.allowed -> "Доступ — в настройках календарей"
            ui.prefs.selected?.isEmpty() == true -> "Не выбрано ни одного календаря"
            else -> "30 дней назад и 90 дней вперёд"
        }, checked = calendar) { toggle("calendar") })
        add(Choice("Заметки", "Без избранного буфера обмена", checked = notes) { toggle("notes") })
        add(Choice("Напоминания", "Только активные, без таймеров", checked = reminders) { toggle("reminders") })
        val historyDetail = when {
            !ui.hub.connected -> "Сначала подключи Hub"
            ui.hubTools.retention == HubRetention.OFF -> "Сначала включи историю: Hub → H"
            ui.hubTools.privateMode -> "Текст скрыт: Hub → P"
            else -> "Текст личных уведомлений в поиске"
        }
        add(Choice("История Hub", historyDetail, checked = "history" !in excluded) {
            if ("history" in excluded && (!ui.hub.connected || ui.hubTools.privateMode ||
                    ui.hubTools.retention == HubRetention.OFF)) ui.message(historyDetail)
            else toggle("history")
        })
        add(Choice(if (folder == null) "Выбрать папку" else "Сменить папку",
            when {
                connecting -> "Проверяю доступ…"
                fileStatus.isNotEmpty() -> fileStatus
                folder != null -> "Имена файлов · ${files.label}"
                else -> "Поиск по именам в локальной папке"
            }) {
            if (!connecting && !selecting) {
                selecting = true
                try { activity.pickSearchFolder() } catch (_: RuntimeException) {
                    selecting = false
                    ui.message("Не удалось открыть приложение «Файлы»")
                }
            }
        })
        if (folder != null) add(Choice("Отключить папку", "Отозвать доступ, не удаляя файлы") {
            if (!connecting && !selecting) {
                files.disconnect()
                folder = null
                fileStatus = ""
                ui.prefs.move(-1)
            }
        })
        add(Choice("Задачи", "Название и текст, включая завершённые", checked = tasks) { toggle("tasks") })
    }

    fun picked(uri: Uri?) {
        if (!selecting) return
        selecting = false
        if (uri == null || ui.page != Page.PREFERENCES || ui.prefs.section != Section.SOURCES) return
        connecting = true
        activity.lifecycleScope.launch {
            val accepted = withContext(Dispatchers.IO) { files.connect(uri) }
            connecting = false
            folder = files.folder
            if (accepted) fileStatus = ""
            else ui.message("Выбери локальную подпапку в памяти телефона или на карте SD")
        }
    }
}

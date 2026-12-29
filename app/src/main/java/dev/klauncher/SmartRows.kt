package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

@Composable
internal fun EmptyResults(ui: Launcher, requestAccess: Boolean) {
    when {
        ui.queryTooLong -> EmptyPanel("Текст не вставлен", "Максимум 512 знаков. Для длинной заметки открой «Заметки» и нажми N.")
        requestAccess -> {
            val settings = ui.contacts.needsSettings
            val help = if (settings) "В настройках Android открой «Разрешения» → «Контакты»."
                else "Чтобы искать по имени и номеру, разреши чтение контактов. Поиск работает на телефоне, без отправки адресной книги в сеть."
            EmptyPanel("Поиск контактов", help)
            KeyboardRow(true, Modifier.clickable(onClick = ui.contacts::request)) {
                Label(if (settings) "Открыть настройки Android" else "Разрешить чтение", 49, medium = true)
            }
        }
        ui.searchTab == SearchTab.PEOPLE && ui.query.trim().length < 2 ->
            EmptyPanel("Кого найти?", "Введи имя или номер телефона. Для выбора действий нажми Enter.")
        ui.universal.filesOnly && ui.sources.folder == null ->
            EmptyPanel("Выбери папку", "Открой «Источники поиска». Нужен доступ только к одной локальной папке.",
                Modifier.clickable { ui.showPreferences(Section.SOURCES) })
        ui.universal.loading -> EmptyPanel("Поиск…", "Проверяю совпадения на телефоне")
        ui.universal.filesOnly -> EmptyPanel("Поиск файлов · ${ui.sources.files.label}",
            "Совпадений нет. Введи хотя бы две буквы или цифры из имени, например file отчёт.")
        ui.contacts.loading -> EmptyPanel("Поиск…", "Ищу в контактах телефона")
        ui.searchTab == SearchTab.PEOPLE -> EmptyPanel("Нет совпадений", "Уточни имя или номер телефона.")
        ui.ready -> EmptyPanel("Ничего не найдено", "Удали букву или попробуй другое название.")
        else -> EmptyPanel("Загрузка…", "Собираю список приложений")
    }
}

@Composable
internal fun SmartRow(ui: Launcher, row: Entry, selected: Boolean, height: Dp) {
    if (row is Entry.Answer) {
        val number = row.answer.value
        val size = when { number.length <= 11 -> 100; number.length <= 17 -> 75; else -> 52 }
        KeyboardRow(selected, Modifier.clickable { ui.select(row) }, 226.u) {
            Label("=", 72, Modifier.padding(end = 36.u), color = Accent, mono = true)
            Label(number, size, Modifier.weight(1f, fill = false), medium = true, spacing = -1.5f, lines = 3)
            if (row.answer.unit.isNotBlank()) {
                Label(row.answer.unit, 56, Modifier.padding(start = 24.u), color = Accent)
            }
        }
        return
    }
    val direct = row as? Entry.Direct
    val detail = direct?.target?.value ?: (row as Entry.Person).hit.number
    KeyboardRow(selected, Modifier.combinedClickable(
        onClick = { ui.select(row) },
        onLongClick = { if (direct != null) ui.copyText(detail) else ui.select(row) },
    ), height) {
        Column(Modifier.weight(1f)) {
            Label(row.title, 51, medium = selected)
            Label(detail, 39, Modifier.padding(top = 5.u), color = Ink, lines = if (direct == null) 1 else 3)
        }
        Label(if (direct == null) "Контакт" else "↗", 38, Modifier.padding(start = 24.u),
            color = if (selected) Accent else Soft)
    }
}

@Composable
internal fun PersonScreen(ui: Launcher) {
    val panel = ui.contacts
    val hit = panel.selected ?: return
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().clickable(onClick = ui::back).padding(horizontal = 56.u, vertical = 39.u)) {
            Label(hit.name, 77, medium = true, spacing = -1.5f, lines = 2)
            Label(hit.number, 47, Modifier.padding(top = 12.u), color = Ink)
        }
        Rule()
        val list = rememberLazyListState()
        FollowSelection(list, panel.cursor)
        ResultList(list, slots = 5) { height ->
            itemsIndexed(PersonAction.entries) { index, action ->
                val selected = index == panel.cursor
                KeyboardRow(selected, Modifier.clickable { panel.run(action) }, height) {
                    Label(action.letter.toString(), 45, Modifier.width(106.u), mono = true,
                        color = if (selected) Accent else Soft)
                    Label(action.title, 51, medium = selected)
                }
            }
        }
        Tools { Hint("Esc", "Назад", ui::back); Hint("↵", "Выбрать", ui::enter) }
    }
}

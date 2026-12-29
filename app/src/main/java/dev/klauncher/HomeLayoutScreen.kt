package dev.klauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@Composable
internal fun HomeLayoutScreen(ui: Launcher) {
    val layout = ui.layout
    Column(Modifier.fillMaxSize()) {
        Heading(if (layout.picking) "Заметка" else Command.LAYOUT.title,
            if (layout.picking) "Esc · Назад" else ui.profiles.active.title, ui::back)
        Rule()
        if (layout.picking) NotePicker(ui) else BlockList(layout)
    }
}

@Composable
private fun ColumnScope.BlockList(layout: HomeLayout) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 20.u),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Label("J/K · Выбор", 36, color = Soft)
        Label("↵ · Вкл / выкл", 36, color = Soft)
        Label("P · Заметка", 36, Modifier.clickable { layout.key('P') }.padding(vertical = 6.u), Accent)
    }
    Rule()
    val list = rememberLazyListState()
    val blocks = layout.blocks
    FollowSelection(list, layout.cursor, blocks)
    ResultList(list, slots = 5) { height ->
        itemsIndexed(blocks, key = { _, block -> block.name }) { index, block ->
            val active = index == layout.cursor
            val checked = layout.enabled(block)
            KeyboardRow(active, Modifier, height) {
                Row(Modifier.weight(1f).toggleable(checked, role = Role.Switch) { layout.choose(index) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(54.u).border(3.u, if (checked) Accent else Soft, CircleShape),
                        contentAlignment = Alignment.Center) {
                        if (checked) Spacer(Modifier.size(30.u).background(Accent, CircleShape))
                    }
                    Column(Modifier.weight(1f).padding(start = 24.u, end = 10.u)) {
                        Label(block.title, 48, color = if (checked || active) White else Soft, medium = active)
                        Label(block.detail, 37, Modifier.padding(top = 4.u), Soft)
                    }
                }
                MoveBlock("↑", "Выше · ${block.title}", index > 0) { layout.reorder(index, -1) }
                MoveBlock("↓", "Ниже · ${block.title}", index < blocks.lastIndex) {
                    layout.reorder(index, 1)
                }
            }
        }
    }
    Tools {
        Hint("U", "Выше") { layout.key('U') }
        Hint("D", "Ниже") { layout.key('D') }
        Hint("R", "Сбросить") { layout.key('R') }
    }
}

@Composable
private fun MoveBlock(arrow: String, description: String, enabled: Boolean, move: () -> Unit) {
    Box(Modifier.size(104.u).clickable(enabled = enabled, role = Role.Button, onClick = move)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Label(arrow, 53, color = if (enabled) Ink else Line)
    }
}

@Composable
private fun ColumnScope.NotePicker(ui: Launcher) {
    val layout = ui.layout
    val notes = layout.choices
    Label("На главном экране будет видна первая строка выбранной заметки.", 41,
        Modifier.padding(horizontal = 56.u, vertical = 24.u), Ink, lines = 3)
    Rule()
    val list = rememberLazyListState()
    FollowSelection(list, layout.cursor)
    ResultList(list, slots = 4) { height ->
        if (notes.isEmpty()) item {
            EmptyPanel("Нет закреплённых заметок", "Открой «Заметки», выбери запись и нажми P, чтобы закрепить её.",
                Modifier.clickable { ui.openTool(ToolKind.NOTE) })
        }
        itemsIndexed(notes, key = { _, note -> note.id }) { index, note ->
            val active = index == layout.cursor
            KeyboardRow(active, Modifier.clickable { layout.choose(index) }, height) {
                Label(note.text, 47, Modifier.weight(1f), medium = active, lines = 2)
                if (layout.noteId == note.id) Label("✓", 49, Modifier.padding(start = 20.u), Accent)
            }
        }
    }
    Tools {
        Hint("P", "К блокам") { layout.key('P') }
        if (notes.isNotEmpty()) Hint("↵", "Показать", layout::enter)
    }
}

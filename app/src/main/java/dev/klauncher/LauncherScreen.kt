package dev.klauncher

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Background = Color(0xFF050606)
internal val White = Color(0xFFF5F4EF)
internal val Ink = Color(0xFFD4D5D2)
internal val Soft = Color(0xFFACB0AF)
internal val Line = Color(0xFF353939)
internal val Accent: Color @Composable get() = MaterialTheme.colorScheme.primary
private val Focus = Color(0xFF1B1D1D)

// The approved layout has a 1080 × 1200 grid, including system chrome. Use real
// system insets and preserve font scaling instead of assuming a particular device DPI.
private val LocalScale = staticCompositionLocalOf { 0.36f }
internal val Int.u: Dp @Composable get() = (this * LocalScale.current).dp
internal val Int.t @Composable get() = (this * LocalScale.current).sp

@Composable
internal fun LauncherScreen(ui: Launcher) {
    // Evaluate after navigation has settled, not during intermediate home() resets between editors.
    LaunchedEffect(ui.page) { ui.profiles.tick() }
    val accent = ui.prefs.tint.color
    val colors = remember(accent) { darkColorScheme(primary = accent, background = Background, onBackground = White) }
    MaterialTheme(colorScheme = colors) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Background).safeDrawingPadding()) {
            val factor = minOf(maxWidth.value / 1080, maxHeight.value / 1096).coerceIn(.30f, .50f)
            CompositionLocalProvider(LocalScale provides factor) {
                Crossfade(ui.page, Modifier.fillMaxSize(), animationSpec = tween(85), label = "Page") { page ->
                    when (page) {
                        Page.HOME -> key(ui.profiles.active) { Dashboard(ui) }
                        Page.PROFILES -> ProfileScreen(ui)
                        Page.MACROS -> MacroScreen(ui)
                        Page.TASKS -> TaskScreen(ui)
                        Page.SEARCH -> SearchScreen(ui)
                        Page.VOICE -> VoiceScreen(ui)
                        Page.HUB -> HubScreen(ui)
                        Page.ACTIONS -> ActionScreen(ui)
                        Page.PERSON -> PersonScreen(ui)
                        Page.SHELF -> ShelfScreen(ui)
                        Page.ALARMS -> AlarmScreen(ui)
                        Page.BACKUP -> BackupScreen(ui)
                        Page.LAYOUT -> HomeLayoutScreen(ui)
                        Page.LIBRARY -> LibraryScreen(ui)
                        Page.POWER -> PowerScreen(ui)
                        Page.BINDINGS, Page.PICK_KEY -> KeyScreen(ui, page == Page.PICK_KEY)
                        Page.PREFERENCES -> PreferencesScreen(ui)
                        Page.CALENDAR -> CalendarScreen(ui)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Label(
    text: String, size: Int, modifier: Modifier = Modifier, color: Color = White,
    medium: Boolean = false, mono: Boolean = false, spacing: Float = 0f, lines: Int = 1,
) {
    Text(
        text, modifier, color, fontSize = size.t,
        fontWeight = if (medium) FontWeight.Medium else FontWeight.Normal,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif,
        letterSpacing = (spacing * LocalScale.current).sp, maxLines = lines,
        overflow = TextOverflow.Ellipsis, lineHeight = (size * 1.17f * LocalScale.current).sp,
    )
}

@Composable
internal fun Rule() = Spacer(Modifier.fillMaxWidth().height(2.u).background(Line))

@Composable
internal fun Heading(title: String, note: String = "", onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 56.u).heightIn(min = 152.u),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(title, 88, Modifier.weight(1f), medium = true, spacing = -2f)
        if (note.isNotEmpty()) Label(note, 38, color = Soft)
    }
}

@Composable
internal fun Tabs(titles: List<String>, current: Int, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 56.u), horizontalArrangement = Arrangement.spacedBy(55.u)) {
        titles.forEachIndexed { i, title ->
            val active = i == current
            Column(Modifier.width(IntrinsicSize.Max).clickable { choose(i) }) {
                Label(title, 42, Modifier.padding(vertical = 24.u), if (active) White else Soft, medium = active)
                Spacer(Modifier.fillMaxWidth().height(5.u).background(if (active) Accent else Background))
            }
        }
    }
    Rule()
}

// Fit whole rows between the tabs and key hints on the almost-square display.
@Composable
internal fun ColumnScope.ResultList(list: LazyListState, slots: Int, rows: LazyListScope.(Dp) -> Unit) {
    BoxWithConstraints(Modifier.weight(1f)) {
        val rowHeight = maxHeight / slots
        LazyColumn(Modifier.fillMaxSize(), list) { rows(rowHeight) }
    }
}

@Composable
internal fun KeyboardRow(selected: Boolean, modifier: Modifier, height: Dp = 149.u, content: @Composable RowScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(if (selected) Focus else Background)) {
        if (selected) Spacer(Modifier.width(9.u).fillMaxHeight().background(Accent))
        Row(
            modifier.fillMaxWidth().heightIn(min = height).padding(horizontal = 56.u, vertical = 17.u),
            verticalAlignment = Alignment.CenterVertically, content = content,
        )
        if (!selected) Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 56.u)) { Rule() }
    }
}

@Composable
internal fun Tools(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 56.u)) {
        Rule()
        Row(Modifier.fillMaxWidth().heightIn(min = 124.u), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
internal fun Hint(key: String, title: String, onClick: () -> Unit) {
    Row(Modifier.clickable(onClick = onClick).padding(vertical = 28.u), verticalAlignment = Alignment.CenterVertically) {
        Label(key, 34, Modifier.border(2.u, Accent.copy(alpha = .68f), RoundedCornerShape(8.u))
            .padding(horizontal = 14.u, vertical = 5.u), color = Accent, mono = true)
        Spacer(Modifier.width(16.u))
        Label(title, 39, color = Ink)
    }
}

@Composable
internal fun EmptyPanel(title: String, body: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(56.u)) {
        Label(title, 52, medium = true, lines = 2)
        Spacer(Modifier.height(24.u))
        Label(body, 43, color = Soft, lines = 4)
    }
}

/** Only reposition a list when the keyboard selection actually leaves the viewport. */
@Composable
internal fun FollowSelection(list: LazyListState, index: Int, reset: Any? = null) {
    LaunchedEffect(list, index, reset) {
        if (index < 0) return@LaunchedEffect
        val info = list.layoutInfo
        val selected = info.visibleItemsInfo.firstOrNull { it.index == index }
        if (selected == null || selected.offset < info.viewportStartOffset ||
            selected.offset + selected.size > info.viewportEndOffset) list.scrollToItem(index)
    }
}

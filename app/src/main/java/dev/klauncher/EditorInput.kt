package dev.klauncher

import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalView

/** A HOME input connection alone is not a request to start typing (notably on TitanKeys). */
@Composable
internal fun Modifier.launcherEditor(): Modifier {
    val view = LocalView.current
    var focused by remember { mutableStateOf(false) }
    if (focused) LaunchedEffect(view) {
        // Let Compose start this editor first. Ask once per focus, never on each keystroke
        // or when the user hides the IME. Flags 0 means explicit, not SHOW_FORCED.
        withFrameNanos { }
        if (focused && view.hasWindowFocus() && view.onCheckIsTextEditor()) {
            view.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(view, 0)
        }
    }
    return onFocusChanged { focused = it.isFocused }
}

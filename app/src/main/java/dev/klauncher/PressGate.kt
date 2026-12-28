package dev.klauncher

/** A physical key starts a shortcut, but its localized character starts search. */
internal class PressGate(
    private val type: (Char) -> Unit,
    private val hold: (Char) -> Unit,
    private val showHub: (Boolean) -> Unit,
) {
    companion object { const val HOLD_MS = 300L }

    private data class Press(val key: Char, val character: Char, val time: Long)
    private var pending: Press? = null

    fun down(key: Char, character: Char, time: Long) {
        interrupt()
        pending = Press(key, character, time)
        if (key == ' ') showHub(true)
    }

    // Roll-over: finish the first letter before routing the next key to search.
    // A second key during Peek commits the Hub, including while replying.
    fun interrupt() {
        val press = pending ?: return
        pending = null
        if (press.key != ' ') type(press.character)
    }

    fun timeout() {
        val press = pending ?: return
        if (press.key == ' ') return
        pending = null
        hold(press.key)
    }

    fun up(key: Char, time: Long, cancelled: Boolean = false) {
        val press = pending?.takeIf { it.key == key } ?: return
        pending = null
        val long = time - press.time >= HOLD_MS
        when {
            key == ' ' -> if (long || cancelled) showHub(false)
            cancelled -> Unit
            long -> hold(key) // key-up can reach the UI thread before a delayed timer
            else -> type(press.character)
        }
    }

    fun cancel() {
        if (pending?.key == ' ') showHub(false)
        pending = null
    }
}

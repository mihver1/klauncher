package dev.klauncher

import android.content.Context

// Never register a network callback or request ACCESS_NETWORK_STATE in Offline.
internal fun Context.observeConnection(update: (String) -> Unit): () -> Unit {
    update(UNKNOWN_NETWORK)
    return {}
}

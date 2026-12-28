package dev.klauncher.hub

import java.security.MessageDigest
import java.util.Base64

internal data class HubSource(val packageName: String, val profile: Int) {
    val id get() = "$profile:$packageName"
}

internal val HubItem.source get() = HubSource(packageName, profile)
internal val HubItem.sourceLabel get() = if (profile == 0) app else "$app · $profile"
internal val HubItem.previewTitle get() = conversationTitle.ifBlank { title }
internal val HubItem.previewBody get() = if (previewTitle == title) body else "$title · $body"

// Neither a notification tag nor a shortcut ID is safe to persist as text: both can contain names.
private fun String.digest(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(toByteArray()))

internal val HubItem.versionId get() = "${source.id}:$time:$key".digest()

internal data class HubThread(val source: HubSource, val id: String) {
    val favoriteId get() = "${source.id}:$id".digest()
}

/** Prefer an app-assigned identity. A package-wide message group alone need not be one chat. */
internal val HubItem.thread: HubThread?
    get() {
        val chat = conversationTitle.ifBlank { if (isPerson && title != app) title else "" }
        val groupName = group.orEmpty()
        val id = when {
            !conversationId.isNullOrBlank() -> "id:$conversationId"
            chat.isNotBlank() -> "name:${groupName.length}:$groupName$chat"
            groupName.isNotBlank() -> "group:$groupName"
            else -> return null
        }
        return HubThread(source, id)
    }

internal data class HubMarks(
    val apps: Set<String> = emptySet(),
    val threads: Set<String> = emptySet(),
    val important: Set<String> = emptySet(),
) {
    fun favorite(item: HubItem) = item.source.id in apps ||
        (threads.isNotEmpty() && item.thread?.let { it.favoriteId in threads } == true)

    fun important(item: HubItem) = important.isNotEmpty() && item.versionId in important
}

internal enum class HubScope { ALL, FAVORITES, IMPORTANT }

internal data class HubFilter(
    val query: String = "", val source: HubSource? = null, val scope: HubScope = HubScope.ALL,
)

internal data class HubGroup(val members: List<HubItem>, val favorite: Boolean, val important: Boolean) {
    val first get() = members.first()
}

private val spaces = Regex("\\s+")
private fun String.normalized() = lowercase().replace('ё', 'е')

internal fun String.hubTerms() = trim().normalized().split(spaces).filter(String::isNotEmpty).distinct()

internal fun List<String>.matchesHub(app: String, title: String, body: String, masked: Boolean): Boolean {
    if (isEmpty()) return true
    val text = (if (masked) app else "$app $title $body").normalized()
    return all { it in text }
}

/** Filter *before* collapsing, so even a match in an older child is individually actionable. */
internal fun hubGroups(
    items: List<HubItem>, filter: HubFilter, marks: HubMarks, masked: Boolean, expanded: HubThread?,
): List<HubGroup> {
    val terms = filter.query.hubTerms()
    val matches = items.filter { item ->
        (filter.source == null || filter.source == item.source) &&
            (expanded == null || expanded == item.thread) &&
            (filter.scope != HubScope.FAVORITES || marks.favorite(item)) &&
            (filter.scope != HubScope.IMPORTANT || marks.important(item)) &&
            terms.matchesHub(item.app, "${item.conversationTitle} ${item.title}", item.body, masked)
    }.sortedByDescending { it.time }
    // Only explicit threads collapse. Never group unrelated notices with null identities.
    val groups = if (expanded != null) matches.map { listOf(it) } else
        matches.groupBy { it.thread ?: HubThread(it.source, "single:${it.key}") }.values
    return groups.map { members ->
        HubGroup(members, marks.favorite(members.first()), members.any(marks::important))
    }.sortedWith(compareByDescending<HubGroup> { it.important }.thenByDescending { it.favorite })
}

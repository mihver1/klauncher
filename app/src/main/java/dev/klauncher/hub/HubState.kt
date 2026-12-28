package dev.klauncher.hub

data class HubState(
    val connected: Boolean = false,
    val items: List<HubItem> = emptyList(),
    val media: MediaLine? = null,
)

data class MediaLine(val title: String, val artist: String)

data class HubItem(
    val key: String,
    val packageName: String,
    val app: String,
    val title: String,
    val body: String,
    val time: Long,
    val canReply: Boolean,
    val canDismiss: Boolean,
    val isPerson: Boolean,
    val profile: Int = 0,
    val conversationId: String? = null,
    val conversationTitle: String = "",
    val group: String? = null,
)

internal data class Notice(
    val item: HubItem,
    val groupKey: String,
    val summary: Boolean,
    val permanent: Boolean,
    val media: Boolean,
)

internal fun hubSnapshot(notices: List<Notice>): HubState {
    fun Notice.groupId() = item.source to groupKey
    val newest = notices.sortedWith(compareByDescending<Notice> { it.item.time }.thenBy { it.item.key })
        .distinctBy { it.item.source to it.item.key }
    val groupsWithChildren = newest.filterNot { it.summary }.mapTo(hashSetOf()) { it.groupId() }
    var media: MediaLine? = null
    val items = buildList {
        for (notice in newest) {
            if (notice.summary && notice.groupId() in groupsWithChildren) continue
            val item = notice.item
            if (notice.media) {
                if (media == null) media = MediaLine(item.title, item.body)
            } else if (!notice.permanent || item.isPerson) {
                add(item)
            }
        }
    }
    return HubState(connected = true, items = items, media = media)
}

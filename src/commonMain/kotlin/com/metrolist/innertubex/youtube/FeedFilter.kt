package com.metrolist.innertubex.youtube

/** The kinds of video left out of a feed. */
public data class FeedFilter(
    val membersOnly: Boolean = false,
    val live: Boolean = false,
    val pastLive: Boolean = false,
) {
    fun shows(video: VideoItem): Boolean = !((membersOnly && video.membersOnly) || (live && video.isLive) || (pastLive && video.wasLive))

    /** Drops hidden videos, and the rows and headers left with nothing in them. */
    fun apply(items: List<FeedItem>): List<FeedItem> {
        if (this == NONE) return items
        return items
            .mapNotNull { item ->
                when (item) {
                    is VideoItem -> item.takeIf(::shows)
                    is Shelf -> apply(item.items).takeIf { it.isNotEmpty() }?.let { item.copy(items = it) }
                    is PostItem -> item.copy(video = item.video?.takeIf(::shows))
                    else -> item
                }
            }.withoutEmptyHeaders()
    }

    companion object {
        val NONE = FeedFilter()
    }
}

internal fun List<FeedItem>.withoutEmptyHeaders(): List<FeedItem> =
    filterIndexed { index, item -> item !is FeedHeader || getOrNull(index + 1).let { it != null && it !is FeedHeader } }

package com.metrolist.innertubex.youtube

public sealed interface FeedItem {
    val key: String
}

public data class FeedHeader(
    val title: String,
) : FeedItem {
    override val key get() = "header:$title"
}

public data class VideoItem(
    val id: String,
    val title: String,
    val channelName: String?,
    val channelId: String?,
    val channelAvatar: String?,
    val thumbnail: String,
    /** Views and age exactly as YouTube localized them. */
    val details: String?,
    val durationText: String?,
    val durationSeconds: Int?,
    /** 0..1 when the account already watched part of it. */
    val watchedFraction: Float? = null,
    val isLive: Boolean = false,
    /** A stream that is over. */
    val wasLive: Boolean = false,
    /** Only plays for people who pay for a membership of the channel. */
    val membersOnly: Boolean = false,
    /** Set when the video sits in a playlist, so playback continues through it. */
    val playlistId: String? = null,
) : FeedItem {
    override val key get() = "video:$id"
}

public data class ChannelItem(
    val id: String,
    val name: String,
    val avatar: String?,
    val details: String?,
    /** Known only for channels listed with a bell, which takes an account. */
    val notifications: NotificationLevel? = null,
) : FeedItem {
    override val key get() = "channel:$id"
}

public data class PlaylistItem(
    val id: String,
    val title: String,
    val details: String?,
    val countText: String?,
    val thumbnail: String?,
    val firstVideoId: String?,
) : FeedItem {
    override val key get() = "playlist:$id"

    /** Generated mixes have no browsable page and only exist as a play queue. */
    val isMix get() = id.startsWith("RD")
}

/** A titled row on a channel's home tab. [playlistId] is where its title leads, unless that is the Videos tab. */
public data class Shelf(
    val title: String,
    val items: List<FeedItem>,
    val playlistId: String?,
    val leadsToVideos: Boolean,
) : FeedItem {
    override val key get() = "shelf:$title"
}

/** A community post. */
public data class PostItem(
    val id: String,
    val author: String,
    val authorAvatar: String?,
    val publishedText: String?,
    val body: RichText,
    val images: List<String>,
    val video: VideoItem?,
    val pollChoices: List<String>,
    val likesText: String?,
) : FeedItem {
    override val key get() = "post:$id"
}

/** How much a subscribed channel notifies. The numbers are YouTube's own. */
public enum class NotificationLevel(
    internal val request: Int,
    internal val state: Int,
) {
    ALL(2, 2),
    PERSONALIZED(1, 3),
    NONE(3, 0),
}

/** An entry in the subscription list. */
public data class SubscribedChannel(
    val id: String,
    val name: String,
    val avatar: String?,
    val hasNew: Boolean,
    val isLive: Boolean,
)

public data class Notification(
    val id: String,
    val text: String,
    val sentText: String?,
    val avatar: String?,
    val thumbnail: String?,
    val read: Boolean,
    val target: LinkTarget?,
)

public data class NotificationsPage(
    val notifications: List<Notification>,
    val continuation: String?,
)

/** A switch from the account's notification settings, worded by YouTube. */
public data class AccountSetting(
    val id: String,
    val title: String,
    val hint: String?,
    val enabled: Boolean,
    val clientId: String?,
)

public data class FeedChip(
    val title: String,
    val token: String?,
    val selected: Boolean,
)

public data class FeedPage(
    val items: List<FeedItem>,
    val continuation: String?,
    val chips: List<FeedChip> = emptyList(),
)

public enum class LikeStatus { LIKE, DISLIKE, NONE }

public sealed interface LinkTarget {
    public data class Seek(
        val seconds: Int,
    ) : LinkTarget

    public data class Video(
        val id: String,
        val seconds: Int?,
    ) : LinkTarget

    public data class Channel(
        val id: String,
    ) : LinkTarget

    public data class Playlist(
        val id: String,
    ) : LinkTarget

    public data class Search(
        val query: String,
    ) : LinkTarget

    public data class Web(
        val url: String,
    ) : LinkTarget
}

public data class TextLink(
    val start: Int,
    val end: Int,
    val target: LinkTarget,
)

public data class RichText(
    val text: String,
    val links: List<TextLink> = emptyList(),
)

public data class Chapter(
    val title: String,
    val startMs: Long,
)

public data class PlaylistQueue(
    val id: String,
    val title: String,
    val items: List<VideoItem>,
    val currentIndex: Int,
)

public data class WatchPage(
    val videoId: String,
    val title: String,
    val viewsText: String?,
    val dateText: String?,
    val description: RichText?,
    val channelName: String?,
    val channelId: String?,
    val channelAvatar: String?,
    val subscribersText: String?,
    val subscribed: Boolean,
    val notifications: NotificationLevel?,
    val likeStatus: LikeStatus,
    val likesText: String?,
    val commentsCountText: String?,
    val commentsToken: String?,
    val commentSorts: List<CommentSort>,
    val related: FeedPage,
    val autoplayVideoId: String?,
    val chapters: List<Chapter>,
    val queue: PlaylistQueue?,
)

public data class Comment(
    val id: String,
    val author: String,
    val authorId: String?,
    val authorAvatar: String?,
    val isCreator: Boolean,
    val isVerified: Boolean,
    val isPinned: Boolean,
    val isHearted: Boolean,
    val body: RichText,
    val publishedText: String?,
    val likesText: String?,
    val likeStatus: LikeStatus,
    val repliesText: String?,
    val repliesToken: String?,
    /** Opaque action tokens. Present only for signed-in sessions. */
    val likeAction: String?,
    val unlikeAction: String?,
    val dislikeAction: String?,
    val undislikeAction: String?,
    val replyParams: String?,
)

public data class CommentSort(
    val title: String,
    val token: String,
    val selected: Boolean,
)

public data class CommentsPage(
    val comments: List<Comment>,
    val continuation: String?,
    val countText: String?,
)

public data class ChannelPage(
    val id: String,
    val name: String,
    val avatar: String?,
    val banner: String?,
    val handle: String?,
    val details: String?,
    val isVerified: Boolean,
    val description: String?,
    val canJoin: Boolean,
    val tabs: List<ChannelTab>,
    val subscribed: Boolean,
    val notifications: NotificationLevel?,
    val feed: FeedPage,
)

public data class PlaylistPage(
    val id: String,
    val title: String,
    val details: String?,
    val feed: FeedPage,
)

public data class Account(
    val name: String,
    val handle: String?,
    val avatar: String?,
)

public data class CaptionTrack(
    val name: String,
    val languageCode: String,
    val isAutomatic: Boolean,
    val url: String,
) {
    val key get() = if (isAutomatic) "a.$languageCode" else languageCode
}

public data class CaptionCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/** One zoom level of scrub previews: sprite sheets of [columns] x [rows] frames. */
public data class Storyboard(
    val urlTemplate: String,
    val frameWidth: Int,
    val frameHeight: Int,
    val frameCount: Int,
    val columns: Int,
    val rows: Int,
    val intervalMs: Long,
) {
    /** [sheetRows] is smaller than [rows] on the last sheet, whose image is cut short. */
    public data class Frame(
        val url: String,
        val column: Int,
        val row: Int,
        val sheetRows: Int,
    )

    fun frameAt(positionMs: Long): Frame {
        val index = (positionMs / intervalMs).toInt().coerceIn(0, frameCount - 1)
        val perSheet = columns * rows
        val inSheet = index % perSheet
        val sheet = index / perSheet
        val sheetRows = ((frameCount - sheet * perSheet + columns - 1) / columns).coerceAtMost(rows)
        return Frame(urlTemplate.replace("\$M", sheet.toString()), inSheet % columns, inSheet / columns, sheetRows)
    }
}

public data class PlayerExtras(
    val captions: List<CaptionTrack>,
    val storyboard: Storyboard?,
    /** What YouTube warns about before it plays the video, or null when it plays without a warning. */
    val contentWarning: String? = null,
)

package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

internal object WatchParser {
    fun parse(
        videoId: String,
        root: JsonElement,
    ): WatchPage {
        val watch = root.at("contents", "twoColumnWatchNextResults")
        val contents = watch.at("results", "results", "contents")
        val primary = contents.find("videoPrimaryInfoRenderer")
        val secondary = contents.find("videoSecondaryInfoRenderer")
        val owner = secondary.at("owner", "videoOwnerRenderer")
        val subscribe = secondary.at("subscribeButton", "subscribeButtonRenderer")
        val likes = primary.find("segmentedLikeDislikeButtonViewModel")
        val panel =
            root
                .array("engagementPanels")
                .map { it.at("engagementPanelSectionListRenderer") }
                .firstOrNull { it.string("panelIdentifier") == "engagement-panel-comments-section" }
        val inlineComments =
            contents
                .array()
                .map { it.at("itemSectionRenderer") }
                .firstOrNull { it.string("sectionIdentifier") == "comment-item-section" }
        return WatchPage(
            videoId = videoId,
            title = primary.text("title").orEmpty(),
            viewsText = primary.text("viewCount", "videoViewCountRenderer", "viewCount"),
            dateText = primary.text("relativeDateText") ?: primary.text("dateText"),
            description = RichTextParser.attributed(secondary.at("attributedDescription"), videoId),
            channelName = owner.text("title") ?: owner.text("attributedTitle"),
            channelId = owner.at("navigationEndpoint").string("browseEndpoint", "browseId") ?: subscribe.string("channelId"),
            channelAvatar = owner.largestImage("thumbnail", "thumbnails") ?: owner.find("avatarViewModel").largestImage("image", "sources"),
            subscribersText = owner.text("subscriberCountText"),
            subscribed = subscriptionState(root, subscribe.string("subscribedEntityKey")) ?: (subscribe.bool("subscribed") == true),
            notifications = NotificationParser.level(subscribe),
            likeStatus = likeStatus(root, likes),
            likesText =
                likes.text("likeCountEntity", "likeCountIfIndifferent")
                    ?: likes.at("likeButtonViewModel").find("defaultButtonViewModel").string("buttonViewModel", "title"),
            commentsCountText = panel.text("header", "engagementPanelTitleHeaderRenderer", "contextualInfo"),
            commentsToken = FeedParser.continuationToken(panel.at("content")) ?: FeedParser.continuationToken(inlineComments),
            commentSorts = CommentParser.sorts(panel),
            related = FeedParser.parse(watch.at("secondaryResults")),
            autoplayVideoId =
                watch.array("autoplay", "autoplay", "sets").firstNotNullOfOrNull {
                    (it.at("nextButtonVideo") ?: it.at("autoplayVideo")).string("watchEndpoint", "videoId")
                },
            chapters = chapters(root),
            queue = queue(watch.at("playlist", "playlist")),
        )
    }

    private fun likeStatus(
        root: JsonElement,
        likes: JsonElement?,
    ): LikeStatus {
        val key = likes.string("likeStatusEntityKey") ?: likes.find("likeStatusEntityKey").string()
        val updated =
            mutations(root).firstNotNullOfOrNull { mutation ->
                mutation.at("payload", "likeStatusEntity").takeIf { it.string("key") == key }.string("likeStatus")
            }
        return parseLikeStatus(updated ?: likes.find("likeStatusEntity").string("likeStatus"))
    }

    private fun parseLikeStatus(value: String?): LikeStatus =
        when (value) {
            "LIKE" -> LikeStatus.LIKE
            "DISLIKE" -> LikeStatus.DISLIKE
            else -> LikeStatus.NONE
        }

    fun mutations(root: JsonElement?): List<JsonElement> = root.array("frameworkUpdates", "entityBatchUpdate", "mutations")

    /** Signed-in pages deliver the real state as an entity and leave the button on its signed-out default. */
    fun subscriptionState(
        root: JsonElement?,
        key: String?,
    ): Boolean? {
        val states = mutations(root).mapNotNull { it.at("payload", "subscriptionStateEntity") }
        return (states.firstOrNull { it.string("key") == key } ?: states.singleOrNull()).bool("subscribed")
    }

    private fun chapters(root: JsonElement): List<Chapter> {
        val markers = root.at("playerOverlays").find("multiMarkersPlayerBarRenderer").array("markersMap")
        val source =
            markers.firstOrNull { it.string("key") == "DESCRIPTION_CHAPTERS" }
                ?: markers.firstOrNull { it.string("key") == "AUTO_CHAPTERS" }
        return source.array("value", "chapters").mapNotNull {
            val chapter = it.at("chapterRenderer")
            Chapter(
                chapter.text("title") ?: return@mapNotNull null,
                chapter.string("timeRangeStartMillis")?.toLongOrNull() ?: return@mapNotNull null,
            )
        }
    }

    private fun queue(playlist: JsonElement?): PlaylistQueue? {
        val id = playlist.string("playlistId") ?: return null
        val items = playlist.array("contents").mapNotNull { it.at("playlistPanelVideoRenderer")?.let(FeedParser::video) }
        if (items.isEmpty()) return null
        val current =
            playlist.array("contents").mapNotNull { it.at("playlistPanelVideoRenderer") }.indexOfFirst {
                it.bool("selected") ==
                    true
            }
        return PlaylistQueue(id, playlist.text("title").orEmpty(), items.map { it.copy(playlistId = id) }, current.coerceAtLeast(0))
    }
}

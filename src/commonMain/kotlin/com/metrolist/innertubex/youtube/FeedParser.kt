package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

/**
 * Collects feed items from any browse, search or related response in document order. YouTube reshuffles the
 * wrappers around items far more often than the items themselves, so wrappers are ignored on purpose.
 *
 * Shorts are never collected: their renderers are skipped, and so are videos that open the Shorts player.
 */
internal object FeedParser {
    private val SKIPPED =
        setOf(
            "topbar",
            "frameworkUpdates",
            "engagementPanels",
            "header",
            "menu",
            "playerOverlays",
            "responseContext",
            "reelShelfRenderer",
            "shortsLockupViewModel",
            "reelItemRenderer",
            "gridShelfViewModel",
            "adSlotRenderer",
            "promotedVideoRenderer",
            "searchPyvRenderer",
        )

    fun parse(root: JsonElement?): FeedPage {
        val items = LinkedHashMap<String, FeedItem>()
        var continuation: String? = null

        fun add(item: FeedItem?) {
            if (item != null && item.key !in items) items[item.key] = item
        }
        root.walk { key, value ->
            when (key) {
                in SKIPPED -> {
                    false
                }

                "richShelfRenderer" -> {
                    value.find("shortsLockupViewModel") == null
                }

                "itemSectionRenderer" -> {
                    value.text("header", "itemSectionHeaderRenderer", "title")?.let { add(FeedHeader(it)) }
                    true
                }

                "lockupViewModel" -> {
                    false.also { add(lockup(value)) }
                }

                "videoRenderer", "gridVideoRenderer", "compactVideoRenderer",
                "playlistVideoRenderer", "playlistPanelVideoRenderer",
                -> {
                    false.also { add(video(value)) }
                }

                "channelRenderer", "gridChannelRenderer" -> {
                    false.also { add(channel(value)) }
                }

                "backstagePostRenderer", "postRenderer" -> {
                    false.also { add(PostParser.post(value)) }
                }

                "playlistRenderer", "gridPlaylistRenderer", "compactPlaylistRenderer", "compactRadioRenderer", "radioRenderer" -> {
                    false.also { add(playlist(value)) }
                }

                "continuationItemRenderer" -> {
                    false.also { continuationToken(value)?.let { continuation = it } }
                }

                else -> {
                    true
                }
            }
        }
        // A header with nothing under it means every item below it was a Short.
        return FeedPage(items.values.toList().withoutEmptyHeaders(), continuation, chips(root))
    }

    /** Keeps the rows of a channel's home tab apart, which [parse] would flatten into one list. */
    fun shelves(root: JsonElement?): FeedPage {
        val shelves = mutableListOf<FeedItem>()
        root.walk { key, value ->
            when (key) {
                in SKIPPED -> {
                    false
                }

                "channelVideoPlayerRenderer" -> {
                    false.also { featured(value)?.let(shelves::add) }
                }

                "shelfRenderer" -> {
                    false.also {
                        val title = value.text("title")
                        val items = parse(value.at("content")).items
                        val target = value.at("endpoint")
                        if (title != null && items.isNotEmpty()) {
                            shelves +=
                                Shelf(
                                    title = title,
                                    items = items,
                                    playlistId =
                                        target.string("browseEndpoint", "browseId")?.takeIf { it.startsWith("VL") }?.removePrefix("VL")
                                            ?: target
                                                .string(
                                                    "commandMetadata",
                                                    "webCommandMetadata",
                                                    "url",
                                                )?.substringAfter("playlist?list=", "")
                                                ?.ifEmpty { null },
                                    leadsToVideos = "/videos" in target.string("commandMetadata", "webCommandMetadata", "url").orEmpty(),
                                )
                        }
                    }
                }

                else -> {
                    true
                }
            }
        }
        return FeedPage(shelves.distinctBy { it.key }, null)
    }

    /** The video a channel plays to people who open its page. */
    private fun featured(node: JsonElement): VideoItem? {
        val id = node.string("videoId") ?: return null
        return VideoItem(
            id = id,
            title = node.text("title") ?: return null,
            channelName = null,
            channelId = null,
            channelAvatar = null,
            thumbnail = "https://i.ytimg.com/vi/$id/hq720.jpg",
            details = listOfNotNull(node.text("viewCountText"), node.text("publishedTimeText")).joinToString(SEPARATOR).ifEmpty { null },
            durationText = null,
            durationSeconds = null,
        )
    }

    fun continuationToken(renderer: JsonElement?): String? = renderer.find("continuationCommand").string("token")

    fun chips(root: JsonElement?): List<FeedChip> {
        val chips = mutableListOf<FeedChip>()
        root.walk { key, value ->
            when (key) {
                "chipCloudChipRenderer" -> {
                    false.also {
                        val title = value.text("text")
                        val token = value.at("navigationEndpoint").find("continuationCommand").string("token")
                        val selected = value.bool("isSelected") == true
                        if (title != null && (token != null || selected)) chips += FeedChip(title, token, selected)
                    }
                }

                "chipViewModel" -> {
                    false.also {
                        val title = value.string("text")
                        val token = value.at("tapCommand").find("continuationCommand").string("token")
                        val selected = value.bool("selected") == true
                        if (title != null && (token != null || selected)) chips += FeedChip(title, token, selected)
                    }
                }

                "topbar", "frameworkUpdates", "engagementPanels", "lockupViewModel", "videoRenderer" -> {
                    false
                }

                else -> {
                    true
                }
            }
        }
        return chips.distinctBy { it.title }
    }

    fun lockup(node: JsonElement): FeedItem? {
        val id = node.string("contentId") ?: return null
        val metadata = node.at("metadata", "lockupMetadataViewModel")
        val title = metadata.text("title") ?: return null
        val type = node.string("contentType").orEmpty()
        val rows =
            metadata
                .array("metadata", "contentMetadataViewModel", "metadataRows")
                .map {
                    it.array("metadataParts")
                }.filter { it.isNotEmpty() }
        val parts = rows.flatten()
        val watch = node.at("rendererContext", "commandContext", "onTap", "innertubeCommand", "watchEndpoint")
        return when {
            type.endsWith("_VIDEO") -> {
                lockupVideo(node, id, title, metadata, rows, watch)
            }

            type.endsWith("_PLAYLIST") || type.endsWith("_ALBUM") || type.endsWith("_PODCAST") || type.endsWith("_MIX") -> {
                PlaylistItem(
                    id = id,
                    title = title,
                    // Later parts preview the first videos or repeat a "View full playlist" button.
                    details =
                        parts
                            .filterNot {
                                it
                                    .find("browseEndpoint")
                                    .string("browseId")
                                    .orEmpty()
                                    .startsWith("VL")
                            }.mapNotNull { it.text("text") }
                            .take(2)
                            .joinToString(SEPARATOR)
                            .ifEmpty { null },
                    countText = node.at("contentImage").find("thumbnailBadgeViewModel").string("text"),
                    thumbnail = node.at("contentImage").find("thumbnailViewModel").largestImage("image", "sources"),
                    firstVideoId = watch.string("videoId"),
                )
            }

            type.endsWith("_CHANNEL") -> {
                ChannelItem(
                    id,
                    title,
                    metadata.find("avatarViewModel").largestImage("image", "sources"),
                    parts
                        .mapNotNull {
                            it.text("text")
                        }.joinToString(SEPARATOR)
                        .ifEmpty { null },
                )
            }

            else -> {
                null
            }
        }
    }

    private fun lockupVideo(
        node: JsonElement,
        id: String,
        title: String,
        metadata: JsonElement?,
        rows: List<List<JsonElement>>,
        watch: JsonElement?,
    ): VideoItem {
        val parts = rows.flatten()
        val badges =
            buildList {
                node.at("contentImage").walk { key, value ->
                    if (key == "thumbnailBadgeViewModel") add(value)
                    true
                }
            }
        val isLive = badges.any { it.string("badgeStyle").orEmpty().endsWith("_LIVE") }
        val clock = badges.firstNotNullOfOrNull { badge -> badge.string("text")?.takeIf { parseClock(it) != null } }
        val avatar = metadata.at("image")
        // The name is not always a link, but it always has a row of its own above the views.
        val channelPart = parts.firstOrNull { it.channelId() != null } ?: rows.takeIf { it.size > 1 }?.first()?.first()
        val details =
            parts
                .filter { it !== channelPart }
                .mapNotNull { it.text("text") }
                .joinToString(SEPARATOR)
                .ifEmpty { null }
        return VideoItem(
            id = id,
            title = title,
            channelName = channelPart?.text("text"),
            channelId = channelPart.channelId() ?: avatar.channelId(),
            channelAvatar = avatar.find("avatarViewModel").largestImage("image", "sources"),
            thumbnail = node.at("contentImage").find("thumbnailViewModel").largestImage("image", "sources") ?: defaultThumbnail(id),
            details = details,
            durationText = clock ?: badges.firstOrNull()?.string("text"),
            durationSeconds = parseClock(clock),
            watchedFraction =
                node
                    .at(
                        "contentImage",
                    ).find("thumbnailOverlayProgressBarViewModel")
                    .string("startPercent")
                    ?.toFloatOrNull()
                    ?.div(100f),
            isLive = isLive,
            wasLive = !isLive && saysStreamed(details),
            membersOnly = metadata.at("metadata").findAll("badgeViewModel").any { it.isForMembers("badgeStyle") },
            playlistId = watch.string("playlistId"),
        )
    }

    fun video(node: JsonElement): VideoItem? {
        val id = node.string("videoId") ?: return null
        if (node.at("navigationEndpoint", "reelWatchEndpoint") != null) return null
        val title = node.text("title") ?: return null
        val byline = node.at("longBylineText") ?: node.at("shortBylineText") ?: node.at("ownerText")
        val overlays = node.at("thumbnailOverlays")
        val status = overlays.find("thumbnailOverlayTimeStatusRenderer")
        val badges = node.at("badges").findAll("metadataBadgeRenderer")
        val liveBadge = badges.firstOrNull { it.string("style") == "BADGE_STYLE_TYPE_LIVE_NOW" }
        val isLive = liveBadge != null || status.string("style") == "LIVE"
        val length = node.text("lengthText") ?: status.text("text") ?: liveBadge.string("label")
        val details =
            listOfNotNull(node.text("shortViewCountText") ?: node.text("viewCountText"), node.text("publishedTimeText"))
                .joinToString(SEPARATOR)
                .ifEmpty { node.text("videoInfo") }
        return VideoItem(
            id = id,
            title = title,
            channelName = byline.text(),
            channelId = byline.channelId(),
            channelAvatar = node.at("channelThumbnailSupportedRenderers").find("thumbnails").largestImage(),
            thumbnail = node.largestImage("thumbnail", "thumbnails") ?: defaultThumbnail(id),
            details = details,
            durationText = length,
            durationSeconds = parseClock(length),
            watchedFraction =
                overlays
                    .find(
                        "thumbnailOverlayResumePlaybackRenderer",
                    ).string("percentDurationWatched")
                    ?.toFloatOrNull()
                    ?.div(100f),
            isLive = isLive,
            wasLive = !isLive && saysStreamed(details),
            membersOnly = badges.any { it.isForMembers("style") },
            playlistId = node.string("navigationEndpoint", "watchEndpoint", "playlistId"),
        )
    }

    private fun channel(node: JsonElement): ChannelItem? {
        val id = node.string("channelId") ?: return null
        return ChannelItem(
            id = id,
            name = node.text("title") ?: return null,
            avatar = node.largestImage("thumbnail", "thumbnails"),
            // On search results the handle sits in the subscriber field and the subscriber count in the video field.
            details = listOfNotNull(node.text("subscriberCountText"), node.text("videoCountText")).joinToString(SEPARATOR).ifEmpty { null },
            notifications = NotificationParser.level(node),
        )
    }

    private fun playlist(node: JsonElement): PlaylistItem? {
        val id = node.string("playlistId") ?: return null
        return PlaylistItem(
            id = id,
            title = node.text("title") ?: return null,
            details = node.text("longBylineText") ?: node.text("shortBylineText"),
            countText = node.text("videoCountText") ?: node.text("videoCountShortText") ?: node.string("videoCount"),
            thumbnail = node.find("thumbnails").let { it.at(0, "thumbnails") ?: it }.largestImage(),
            firstVideoId = node.string("navigationEndpoint", "watchEndpoint", "videoId"),
        )
    }

    private fun defaultThumbnail(videoId: String) = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    /** The style names differ between layouts, as in BADGE_MEMBERS_ONLY and BADGE_STYLE_TYPE_MEMBERS_ONLY. */
    private fun JsonElement.isForMembers(styleKey: String): Boolean = "_MEMBERS_" in string(styleKey).orEmpty()

    private fun JsonElement?.channelId(): String? = find("browseEndpoint").string("browseId")?.takeIf { it.startsWith("UC") }

    const val SEPARATOR = " \u00b7 "
}

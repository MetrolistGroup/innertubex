package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

internal object ChannelParser {
    fun channel(
        id: String,
        tab: ChannelTab,
        root: JsonElement,
    ): ChannelPage {
        val header = root.at("header").find("pageHeaderViewModel")
        val rows =
            header
                .array("metadata", "contentMetadataViewModel", "metadataRows")
                .map { row -> row.array("metadataParts").mapNotNull { it.text("text") } }
        val handle = rows.flatten().firstOrNull { it.trimStart('\u200e', '\u2068').startsWith("@") }
        val metadata = root.at("metadata", "channelMetadataRenderer")
        val tabs =
            root.array("contents", "twoColumnBrowseResultsRenderer", "tabs").mapNotNull { entry ->
                ChannelTab.of(entry.string("tabRenderer", "endpoint", "browseEndpoint", "params"))
            }
        return ChannelPage(
            id = id,
            name = header.text("title", "dynamicTextViewModel", "text") ?: metadata.string("title").orEmpty(),
            avatar =
                header
                    .at(
                        "image",
                    ).find("avatarViewModel")
                    .largestImage("image", "sources") ?: metadata.largestImage("avatar", "thumbnails"),
            banner = header.at("banner", "imageBannerViewModel").largestImage("image", "sources"),
            handle = handle,
            details =
                rows
                    .flatten()
                    .filter { it != handle }
                    .joinToString(FeedParser.SEPARATOR)
                    .ifEmpty { null },
            isVerified =
                header.at("title").findAll("imageName").any {
                    it.string().orEmpty().let { name ->
                        name.startsWith("CHECK_CIRCLE") ||
                            name.startsWith("AUDIO_BADGE")
                    }
                },
            description = header.text("description", "descriptionPreviewViewModel", "description")?.trim()?.ifEmpty { null },
            canJoin =
                header.at("actions").findAll("buttonViewModel").any {
                    it.string("targetId") == "sponsorships-button" ||
                        it.string("iconName") == "SPONSORSHIP_STAR"
                },
            tabs = tabs.ifEmpty { listOf(tab) },
            subscribed = WatchParser.subscriptionState(root, WatchParser.subscriptionKey(id)) == true,
            notifications = NotificationParser.level(root),
            // Items on a channel's own page omit the channel, since it is obvious there.
            feed = root.at("contents").let { if (tab == ChannelTab.HOME) FeedParser.shelves(it) else FeedParser.parse(it) }.ownedBy(id),
        )
    }

    fun FeedPage.ownedBy(channelId: String): FeedPage = copy(items = items.map { it.ownedBy(channelId) })

    private fun FeedItem.ownedBy(channelId: String): FeedItem =
        when (this) {
            is VideoItem -> if (this.channelId == null) copy(channelId = channelId) else this
            is Shelf -> copy(items = items.map { it.ownedBy(channelId) })
            else -> this
        }

    fun playlist(
        id: String,
        root: JsonElement,
    ): PlaylistPage {
        val header = root.at("header").find("pageHeaderViewModel")
        val legacy = root.at("header", "playlistHeaderRenderer")
        val sidebar = root.at("sidebar").find("playlistSidebarPrimaryInfoRenderer")
        val rows =
            header.array("metadata", "contentMetadataViewModel", "metadataRows").flatMap { row ->
                row.array("metadataParts").mapNotNull { it.text("text") }
            }
        val details = rows.ifEmpty { sidebar.array("stats").mapNotNull { it.text() } }
        return PlaylistPage(
            id = id,
            title =
                header.text("title", "dynamicTextViewModel", "text")
                    ?: legacy.text("title")
                    ?: sidebar.text("title")
                    ?: root.string("metadata", "playlistMetadataRenderer", "title").orEmpty(),
            details = details.joinToString(FeedParser.SEPARATOR).ifEmpty { null },
            feed = FeedParser.parse(root.at("contents")).inPlaylist(id),
        )
    }

    fun FeedPage.inPlaylist(id: String): FeedPage = copy(items = items.map { if (it is VideoItem) it.copy(playlistId = id) else it })

    fun account(root: JsonElement): Account? {
        val header = root.find("activeAccountHeaderRenderer") ?: return null
        return Account(
            name = header.text("accountName") ?: return null,
            handle = header.text("channelHandle"),
            avatar = header.largestImage("accountPhoto", "thumbnails"),
        )
    }
}
